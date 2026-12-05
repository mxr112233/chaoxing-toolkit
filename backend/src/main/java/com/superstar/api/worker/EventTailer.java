package com.superstar.api.worker;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.superstar.api.job.JobEvent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

/**
 * 跟着 events.jsonl 读——worker 每写一行，这里就解析出一条事件。
 *
 * 为什么是"跟文件"而不是"读管道"（D3 里有完整来龙去脉）：
 * 上游把进度条用 `\r` 狂刷到 stdout，管道会被这些字符淹掉；而 worker 把干净的事件
 * 单独写一个文件，我们只认这个文件。
 *
 * 实现上只有一个要点：**按字节推进读取位置，并且只消费到最后一个换行符为止**。
 * 多字节的 UTF-8 汉字可能刚好被切在两行之间，按字符读会读出半个字；按字节 + 只取完整行就不会。
 */
public final class EventTailer implements Runnable {

    private static final Logger log = LoggerFactory.getLogger(EventTailer.class);
    private static final long POLL_MILLIS = 200;

    private final Path eventsFile;
    private final String jobId;
    private final ObjectMapper mapper;
    private final Consumer<JobEvent> sink;
    private final AtomicBoolean stopped = new AtomicBoolean(false);

    /** 已经消费到的字节位置。只在线程内部改，所以不需要同步。 */
    private long offset = 0;

    public EventTailer(Path eventsFile, String jobId, ObjectMapper mapper, Consumer<JobEvent> sink) {
        this.eventsFile = eventsFile;
        this.jobId = jobId;
        this.mapper = mapper;
        this.sink = sink;
    }

    @Override
    public void run() {
        while (!stopped.get()) {
            drain();
            try {
                Thread.sleep(POLL_MILLIS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            }
        }
        // 收尾再读一次：进程退出的瞬间往往还有 job.finished 没被读到，漏了它就等于任务永远没结论
        drain();
    }

    /** 让循环停下来。会等最多一次轮询间隔，调用方随后再 drain 一次就齐了。 */
    public void stop() {
        stopped.set(true);
    }

    /** 读一次文件，有多少行完整数据就处理多少行。文件还不存在时什么也不做。 */
    public void drain() {
        if (!Files.isRegularFile(eventsFile)) {
            return;
        }
        try {
            long size = Files.size(eventsFile);
            if (size <= offset) {
                return;
            }
            byte[] chunk = readChunk(size);
            int lastNewline = lastNewlineIndex(chunk);
            if (lastNewline < 0) {
                return;     // 只有半行，等下一次
            }
            String text = new String(chunk, 0, lastNewline, StandardCharsets.UTF_8);
            offset += lastNewline + 1;
            for (String line : text.split("\n")) {
                if (!line.isBlank()) {
                    handle(line.trim());
                }
            }
        } catch (IOException e) {
            log.warn("读事件文件失败 {}：{}", eventsFile, e.getMessage());
        }
    }

    private byte[] readChunk(long size) throws IOException {
        int length = (int) Math.min(size - offset, 1 << 20);   // 一次最多读 1 MB，防止异常大的文件把内存吃满
        byte[] buffer = new byte[length];
        try (var channel = java.nio.channels.FileChannel.open(eventsFile, java.nio.file.StandardOpenOption.READ)) {
            channel.position(offset);
            int read = 0;
            while (read < length) {
                int n = channel.read(java.nio.ByteBuffer.wrap(buffer, read, length - read));
                if (n <= 0) {
                    break;
                }
                read += n;
            }
            return read == length ? buffer : java.util.Arrays.copyOf(buffer, read);
        }
    }

    private static int lastNewlineIndex(byte[] data) {
        for (int i = data.length - 1; i >= 0; i--) {
            if (data[i] == '\n') {
                return i;
            }
        }
        return -1;
    }

    /**
     * 一行 JSON 转事件。解析失败**不抛出**：上游日志里偶尔会混进奇怪的字符，
     * 为了一行坏数据把整个任务的事件流搞停不值得，记一条警告继续读。
     */
    @SuppressWarnings("unchecked")
    private void handle(String line) {
        try {
            Map<String, Object> fields = mapper.readValue(line, Map.class);
            String type = String.valueOf(fields.getOrDefault("type", "unknown"));
            long seq = ((Number) fields.getOrDefault("seq", 0)).longValue();
            double ts = fields.get("ts") instanceof Number number ? number.doubleValue() : 0d;
            Instant at = ts > 0 ? Instant.ofEpochMilli((long) (ts * 1000)) : Instant.now();
            sink.accept(new JobEvent(jobId, seq, at, type, line, fields));
        } catch (Exception e) {
            log.warn("任务 {} 有一行事件解析不了，已跳过：{}", jobId, e.getMessage());
        }
    }
}
