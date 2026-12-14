package com.superstar.api.account;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.superstar.api.common.ApiException;
import com.superstar.api.config.AppProperties;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

@Component
public class UpstreamAccountClient {
    private final AppProperties properties;
    private final ObjectMapper mapper;

    public UpstreamAccountClient(AppProperties properties, ObjectMapper mapper) {
        this.properties = properties;
        this.mapper = mapper;
    }

    public JsonNode invoke(String username, String password, String action) {
        Path serviceDir = properties.workerScriptPath().getParent();
        Path script = serviceDir.resolve("account_probe.py").normalize();
        Path upstream = properties.upstreamDirPath().orElse(serviceDir.getParent().resolve("vendor/upstream").normalize());
        if (!Files.isRegularFile(script) || !Files.isDirectory(upstream)) {
            throw ApiException.internal("UPSTREAM_MISSING", "找不到账号联调所需的 Python 适配器或上游程序", script + " | " + upstream);
        }
        Path work = null;
        try {
            work = Files.createTempDirectory("superstar-account-");
            List<String> command = new ArrayList<>(List.of(properties.pythonExecutable(), script.toString()));
            Path stderr = work.resolve("stderr.log");
            Path stdout = work.resolve("stdout.json");
            ProcessBuilder builder = new ProcessBuilder(command).directory(work.toFile())
                    .redirectOutput(stdout.toFile()).redirectError(stderr.toFile());
            builder.environment().put("SUPERSTAR_UPSTREAM_DIR", upstream.toString());
            builder.environment().put("PYTHONIOENCODING", "utf-8");
            builder.environment().put("PYTHONUTF8", "1");
            Process process = builder.start();
            byte[] input = mapper.writeValueAsBytes(Map.of("username", username, "password", password, "action", action));
            process.getOutputStream().write(input);
            process.getOutputStream().close();
            if (!process.waitFor(Duration.ofSeconds(45).toMillis(), TimeUnit.MILLISECONDS)) {
                process.destroyForcibly();
                throw ApiException.internal("UPSTREAM_TIMEOUT", "学习通请求超时，请稍后重试", null);
            }
            if (process.exitValue() != 0) {
                throw ApiException.internal("UPSTREAM_PROCESS_FAILED", "账号联调进程异常退出", "exit=" + process.exitValue());
            }
            return mapper.readTree(Files.readAllBytes(stdout));
        } catch (IOException e) {
            throw ApiException.internal("UPSTREAM_PROCESS_FAILED", "无法启动账号联调进程，请检查 Python 配置", e.getClass().getSimpleName());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw ApiException.internal("UPSTREAM_INTERRUPTED", "账号联调被中断", null);
        } finally {
            if (work != null) {
                try (var files = Files.walk(work)) {
                    files.sorted(java.util.Comparator.reverseOrder()).forEach(path -> {
                        try { Files.deleteIfExists(path); } catch (IOException ignored) { }
                    });
                } catch (IOException ignored) { }
            }
        }
    }
}
