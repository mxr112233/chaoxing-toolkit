package com.superstar.api.setting.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.superstar.api.common.ApiException;
import com.superstar.api.config.AppProperties;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * 设置项的读写。存的是"键 → 值（字符串）"，值里需要结构的就存一段 JSON 文本。
 *
 * 为什么不给每一项建字段：设置项会一直长（题库、通知、并发、日志……），
 * 每加一项就改表太笨；而它们的共同点只是"用户改过的东西要留住"。
 *
 * 生效时机：全局并发保存后立即生效，任务默认项在下次建任务时生效，日志保留天数在下次启动时生效。
 * 界面上要写清楚，不然用户改完发现没反应会以为坏了。
 */
@Service
public class SettingsService {

    /** 允许改的键 + 缺省值。不在表里的键一律拒收，省得前端拼错一个字母就静默无效。 */
    private static final Map<String, String> DEFAULTS = new LinkedHashMap<>();

    static {
        DEFAULTS.put("globalConcurrency", "4");
        DEFAULTS.put("perAccountConcurrency", "1");
        DEFAULTS.put("defaultChapterJobs", "4");
        DEFAULTS.put("defaultSpeed", "1.5");
        DEFAULTS.put("defaultNotopenAction", "retry");
        DEFAULTS.put("logRetentionDays", "30");
        DEFAULTS.put("tiku", "{}");
        DEFAULTS.put("notification", "{}");
    }

    // 设置表的读写（键值对，只有一张表）。
    private final JdbcTemplate jdbc;
    // JSON 工具。题库/通知两项存的是 JSON 文本，读写时要解析。
    private final ObjectMapper mapper;
    // 启动配置。数据目录是只读展示项，值从这里来。
    private final AppProperties properties;

    public SettingsService(JdbcTemplate jdbc, ObjectMapper mapper, AppProperties properties) {
        this.jdbc = jdbc;
        this.mapper = mapper;
        this.properties = properties;
    }

    /** 全部设置：缺省值和用户改过的值合并后返回，前端不用自己补默认值。 */
    public Map<String, String> all() {
        Map<String, String> merged = new LinkedHashMap<>(DEFAULTS);
        jdbc.query("SELECT key, value FROM setting", rs -> {
            merged.put(rs.getString("key"), rs.getString("value"));
        });
        // 旧版本可能保存过大于 1 的值，但当前同账号并发由数据库约束固定为 1。
        merged.put("perAccountConcurrency", "1");
        return merged;
    }

    /** 一次改多项。先全部校验再写库，避免"改了 3 项、第 4 项报错、前 3 项已经落库"这种半截状态。 */
    public Map<String, String> update(Map<String, String> values) {
        if (values == null || values.isEmpty()) {
            return all();
        }
        List<String> unknown = values.keySet().stream().filter(key -> !DEFAULTS.containsKey(key)).toList();
        if (!unknown.isEmpty()) {
            throw ApiException.badRequest("UNKNOWN_SETTING", "不认识这些设置项：" + String.join(", ", unknown));
        }
        values.forEach(this::validate);
        values.forEach((key, value) -> jdbc.update(
                "INSERT INTO setting (key, value) VALUES (?, ?) ON CONFLICT(key) DO UPDATE SET value = excluded.value",
                key, value));
        return all();
    }

    public String text(String key) {
        return all().getOrDefault(key, DEFAULTS.getOrDefault(key, ""));
    }

    public int number(String key, int fallback) {
        String raw = text(key);
        try {
            return Integer.parseInt(raw.trim());
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    /** 结构化设置项（题库、通知）读成 JSON 树；内容坏了就当没配，不阻塞建任务。 */
    public Optional<JsonNode> json(String key) {
        String raw = text(key);
        if (raw == null || raw.isBlank() || "{}".equals(raw.trim())) {
            return Optional.empty();
        }
        try {
            JsonNode node = mapper.readTree(raw);
            return node.isObject() && !node.isEmpty() ? Optional.of(node) : Optional.empty();
        } catch (Exception e) {
            return Optional.empty();
        }
    }

    /** 数据目录只读：它是启动参数决定的，改它必须重启进程，放在设置页只能看不能改。 */
    public String dataDir() {
        return properties.dataDirPath().toString();
    }

    private void validate(String key, String value) {
        if (value == null) {
            throw ApiException.badRequest("INVALID_SETTING", key + " 的值不能为空");
        }
        switch (key) {
            case "globalConcurrency" -> requireRange(key, value, 1, 8);
            case "perAccountConcurrency" -> requireRange(key, value, 1, 1);
            case "defaultChapterJobs" -> requireRange(key, value, 1, 8);
            case "logRetentionDays" -> requireRange(key, value, 1, 3650);
            case "defaultSpeed" -> {
                double speed;
                try {
                    speed = Double.parseDouble(value.trim());
                } catch (NumberFormatException e) {
                    throw ApiException.badRequest("INVALID_SETTING", key + " 必须是数字，当前 " + value);
                }
                if (speed <= 0 || speed > 2) {
                    throw ApiException.badRequest("INVALID_SETTING", key + " 只能是 1 到 2 之间，当前 " + value);
                }
            }
            case "defaultNotopenAction" -> {
                if (!value.equals("retry") && !value.equals("continue")) {
                    throw ApiException.badRequest("INVALID_SETTING", key + " 只能是 retry 或 continue，当前 " + value);
                }
            }
            case "tiku", "notification" -> {
                try {
                    mapper.readTree(value);
                } catch (Exception e) {
                    throw ApiException.badRequest("INVALID_SETTING", key + " 不是合法的 JSON：" + e.getMessage());
                }
            }
            default -> {
                // 其余键没有额外约束（目前没有）
            }
        }
    }

    private void requireRange(String key, String value, int min, int max) {
        int parsed;
        try {
            parsed = Integer.parseInt(value.trim());
        } catch (NumberFormatException e) {
            throw ApiException.badRequest("INVALID_SETTING", key + " 必须是整数，当前 " + value);
        }
        if (parsed < min || parsed > max) {
            throw ApiException.badRequest("INVALID_SETTING", key + " 必须在 " + min + "–" + max + " 之间，当前 " + value);
        }
    }
}
