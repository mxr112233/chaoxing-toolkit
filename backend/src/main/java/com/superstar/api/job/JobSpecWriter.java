package com.superstar.api.job;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.superstar.api.account.AccountCredentials;
import com.superstar.api.common.ApiException;
import com.superstar.api.config.AppProperties;
import com.superstar.api.setting.service.SettingsService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;

/**
 * 把库里的一行任务翻译成 worker 能读的 job-spec.json。
 *
 * **这是全项目唯一写明文密码的地方。** 它只写进任务私有目录、只在起进程前写一次，
 * 用完不删是为了出问题能复盘（目录在用户自己机器上，且已 gitignore）。
 *
 * 字段名与 service/worker.py 严格对应，改一边必须改另一边——
 * 这就是 PLAN §4 说的"前后端唯一硬契约"。
 */
@Component
public class JobSpecWriter {

    private static final Logger log = LoggerFactory.getLogger(JobSpecWriter.class);

    /** 上游 ini 的键名与我们的字段名不一致，翻译表只在这里出现一次。 */
    private static final String OPTION_CHAPTER_JOBS = "chapterJobs";
    private static final String OPTION_SPEED = "speed";
    private static final String OPTION_NOTOPEN = "notopenAction";

    // JSON 工具。job-spec.json 就是用它拼出来的。
    private final ObjectMapper mapper;
    // 设置项。题库与通知两块从这里取，原样塞进 spec。
    private final SettingsService settings;
    private final AppProperties properties;

    public JobSpecWriter(ObjectMapper mapper, SettingsService settings, AppProperties properties) {
        this.mapper = mapper;
        this.settings = settings;
        this.properties = properties;
    }

    /**
     * 写出 spec.json，返回它的路径。workDir 必须已经存在。
     * 参数只从 job 和 credentials 里取，不再查库——避免"写 spec 的过程中账号被删了"这种竞态。
     */
    public Path write(Job job, AccountCredentials credentials, Path workDir) {
        ObjectNode spec = mapper.createObjectNode();
        spec.put("jobId", job.id());
        spec.put("workDir", workDir.toAbsolutePath().toString());
        spec.put("homeworkEncPath", properties.dataDirPath().resolve("accounts")
                .resolve(Long.toString(job.accountId())).resolve(".homework_enc.json").toString());

        ObjectNode account = spec.putObject("account");
        account.put("username", credentials.username());
        account.put("password", credentials.password());

        JsonNode options = readOptions(job);
        ObjectNode optionNode = spec.putObject("options");
        optionNode.put("taskType", options.path("taskType").asText("COURSE"));
        optionNode.put("submitHomework", options.path("submitHomework").asBoolean(false));
        optionNode.set("homeworkLinks", options.path("homeworkLinks").isArray()
                ? options.path("homeworkLinks") : mapper.createArrayNode());
        optionNode.put("homeworkSeed", options.path("homeworkSeed").asText(""));
        writeCourseList(optionNode, job.courseList());
        optionNode.put("speed", options.path(OPTION_SPEED).asDouble(1.5));
        // 翻译点：我们叫 chapterJobs，上游 ini 叫 jobs
        optionNode.put("jobs", options.path(OPTION_CHAPTER_JOBS).asInt(4));
        optionNode.put("notopenAction", options.path(OPTION_NOTOPEN).asText("retry"));

        settings.json("tiku").ifPresent(node -> spec.set("tiku", node));
        settings.json("notification").ifPresent(node -> spec.set("notification", node));

        Path target = workDir.resolve("job-spec.json");
        try {
            // 先写临时文件再改名：worker 有可能在我们写一半时就被启动，读到半截 JSON 会直接崩
            Path temp = workDir.resolve("job-spec.json.tmp");
            mapper.writerWithDefaultPrettyPrinter().writeValue(temp.toFile(), spec);
            java.nio.file.Files.move(temp, target,
                    java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            log.info("任务 {} 的 spec 已写出（账号 {}）", job.id(), credentials.masked());
            return target;
        } catch (IOException e) {
            throw ApiException.internal("SPEC_WRITE_FAILED", "任务参数文件写不出来，检查数据目录权限", e.getMessage());
        }
    }

    private void writeCourseList(ObjectNode options, List<String> courses) {
        var array = options.putArray("courseList");
        courses.forEach(array::add);
    }

    /** options_json 存的是建任务那一刻的快照，这里只读不补默认值的语义由调用点保证。 */
    private JsonNode readOptions(Job job) {
        try {
            return mapper.readTree(job.optionsJson() == null ? "{}" : job.optionsJson());
        } catch (IOException e) {
            throw ApiException.internal("SPEC_OPTIONS_BROKEN", "任务参数存坏了，无法生成 spec", e.getMessage());
        }
    }
}
