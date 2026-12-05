package com.superstar.api.worker;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.superstar.api.job.JobEvent;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 事件跟随的回归。这里最容易出错的不是"读文件"，而是两个边界：
 * 1. 文件末尾只有半行（worker 正在写）时，不能把半行当成一条事件。
 * 2. 多字节汉字刚好被切在两次读取之间时，不能读出半个字。
 */
class EventTailerTest {

    private final ObjectMapper mapper = new ObjectMapper();

    @Test
    @DisplayName("逐行推进：第二次读只拿到新增的那一行")
    void readsOnlyNewLines(@TempDir Path dir) throws Exception {
        Path file = dir.resolve("events.jsonl");
        List<JobEvent> seen = new ArrayList<>();
        EventTailer tailer = new EventTailer(file, "j_test", mapper, seen::add);

        append(file, "{\"seq\":1,\"ts\":1,\"type\":\"log\",\"msg\":\"第一行\"}\n");
        tailer.drain();
        append(file, "{\"seq\":2,\"ts\":2,\"type\":\"log\",\"msg\":\"第二行\"}\n");
        tailer.drain();

        assertEquals(2, seen.size());
        assertEquals(1, seen.get(0).seq());
        assertEquals(2, seen.get(1).seq());
        assertEquals("log", seen.get(1).type());
    }

    @Test
    @DisplayName("没有换行的残行先不处理，补齐后再处理")
    void waitsForCompleteLine(@TempDir Path dir) throws Exception {
        Path file = dir.resolve("events.jsonl");
        List<JobEvent> seen = new ArrayList<>();
        EventTailer tailer = new EventTailer(file, "j_test", mapper, seen::add);

        Files.writeString(file, "{\"seq\":1,\"type\":\"log\"", StandardCharsets.UTF_8);
        tailer.drain();
        assertTrue(seen.isEmpty(), "半行不该被当成一条事件");

        Files.writeString(file, ",\"msg\":\"完整了\"}\n", StandardCharsets.UTF_8,
                StandardOpenOption.APPEND);
        tailer.drain();
        assertEquals(1, seen.size());
        assertEquals("log", seen.get(0).type());
    }

    @Test
    @DisplayName("多字节汉字跨两次读取也不会乱码")
    void handlesMultiByteBoundary(@TempDir Path dir) throws Exception {
        Path file = dir.resolve("events.jsonl");
        List<JobEvent> seen = new ArrayList<>();
        EventTailer tailer = new EventTailer(file, "j_test", mapper, seen::add);

        String line = "{\"seq\":1,\"type\":\"log\",\"msg\":\"中文内容\"}\n";
        byte[] raw = line.getBytes(StandardCharsets.UTF_8);
        // 故意切在 UTF-8 三字节汉字的中间
        int cut = line.indexOf("中") + 1;
        Files.write(file, java.util.Arrays.copyOf(raw, cut));
        tailer.drain();
        assertTrue(seen.isEmpty(), "汉字被切开时不能输出半条事件");

        Files.write(file, java.util.Arrays.copyOfRange(raw, cut, raw.length), StandardOpenOption.APPEND);
        tailer.drain();
        assertEquals(1, seen.size());
        assertEquals("中文内容", seen.get(0).fields().get("msg"));
    }

    @Test
    @DisplayName("坏行跳过，不影响后面的行")
    void skipsBrokenLine(@TempDir Path dir) throws Exception {
        Path file = dir.resolve("events.jsonl");
        List<JobEvent> seen = new ArrayList<>();
        EventTailer tailer = new EventTailer(file, "j_test", mapper, seen::add);

        append(file, "这不是 JSON\n");
        append(file, "{\"seq\":2,\"type\":\"log\"}\n");
        tailer.drain();

        assertEquals(1, seen.size());
        assertEquals(2, seen.get(0).seq());
    }

    private void append(Path file, String text) throws Exception {
        Files.writeString(file, text, StandardCharsets.UTF_8, StandardOpenOption.CREATE, StandardOpenOption.APPEND);
    }
}
