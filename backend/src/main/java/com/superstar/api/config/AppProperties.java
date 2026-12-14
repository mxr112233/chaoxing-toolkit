package com.superstar.api.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

import java.nio.file.Path;

/**
 * 本项目的自有配置，全部挂在 `superstar.*` 下面。
 * 结论先写在这：**能改的东西都放这里，代码里不写死路径**。
 *
 * 为什么路径字段是 String 而不是 Path：Spring 把配置文本绑成对象时，
 * 字符串到 Path 的转换在不同版本里行为不一致，而 Path 的解析时机也无所谓，
 * 所以统一收字符串，需要 Path 的地方用下面几个方法现转。
 *
 * 谁来调它：几乎所有要碰文件的地方（数据库、任务目录、worker 脚本）。
 */
@ConfigurationProperties("superstar")
public record AppProperties(
        /**
         * 数据目录：SQLite 文件与任务工作目录都在它下面。相对路径按启动时的工作目录算。
         * **留空 = 用操作系统的用户数据目录**（见 {@link #defaultDataDir()}）。
         * 不要默认落在项目目录里：库里是明文密码（D35），用户"把整个文件夹打包发人"会连密码一起发出去。
         */
        @DefaultValue("") String dataDir,
        /** 跑 Python 的解释器。容器里通常就是 python3，Windows 上通常是 python。 */
        @DefaultValue("python") String pythonExecutable,
        /** service/worker.py 的路径。默认按"从 backend/ 目录启动"来猜，容器里用环境变量覆盖。 */
        @DefaultValue("../service/worker.py") String workerScript,
        /** 上游代码目录。留空表示交给 worker.py 自己算（它会用仓库里的 vendor/upstream）。 */
        @DefaultValue("") String upstreamDir,
        /** 全局同时跑几个任务进程。CPU 和平台风控都不喜欢这个数太大。 */
        @DefaultValue("4") int globalConcurrency,
        /** 同一个账号同时允许几个任务进程。默认 1：多开等于多登录一次，可能互踢会话。 */
        @DefaultValue("1") int perAccountConcurrency,
        /** 事件日志保留天数，启动时清理一次超期的。 */
        @DefaultValue("30") int logRetentionDays,
        /**
         * 页面全关了就退出进程。安装版启动器会带 --superstar.exit-on-idle=true；
         * 开发时直接 java -jar 不带这个参数，进程不会自己退。
         */
        @DefaultValue("false") boolean exitOnIdle,
        /** 页面全关之后等几秒再退，防止刷新页面被误判成关闭。 */
        @DefaultValue("5") int idleGraceSeconds,
        /** 可见页面的心跳超过多少秒没来就算这个页面没了（浏览器崩溃/断网时靠它兜底）。 */
        @DefaultValue("30") int sessionTtlSeconds,
        /**
         * 隐藏页面（后台标签页/最小化）的兜底超时。后台定时器会被浏览器节流到一分钟一次
         * 甚至冻结，不能按 sessionTtlSeconds 判死；只有这么久完全没心跳才当它没了。
         */
        @DefaultValue("86400") int hiddenSessionTtlSeconds,
        /** 启动后多少秒内不执行退出判断（浏览器启动慢、页面还没连上时别误杀）。 */
        @DefaultValue("180") int startupGraceSeconds
) {

    /**
     * 构造时就把明显不合法的值挡掉。
     * 这类配置错了不会当场报错、只会在跑任务时莫名其妙地失败，所以宁可在启动时炸。
     */
    public AppProperties {
        // 留空就把默认目录填进来。record 的紧凑构造器里可以直接给参数重新赋值。
        if (dataDir == null || dataDir.isBlank()) {
            dataDir = defaultDataDir().toString();
        }
        if (globalConcurrency < 1 || globalConcurrency > 8) {
            throw new IllegalArgumentException("superstar.global-concurrency 必须在 1..8 之间，当前 " + globalConcurrency);
        }
        if (perAccountConcurrency < 1 || perAccountConcurrency > 8) {
            throw new IllegalArgumentException("superstar.per-account-concurrency 必须在 1..8 之间，当前 " + perAccountConcurrency);
        }
        if (logRetentionDays < 1) {
            throw new IllegalArgumentException("superstar.log-retention-days 必须 >= 1，当前 " + logRetentionDays);
        }
        if (sessionTtlSeconds < 1 || hiddenSessionTtlSeconds < 1) {
            throw new IllegalArgumentException("superstar.session-ttl-seconds 与 hidden-session-ttl-seconds 必须 >= 1");
        }
    }

    /**
     * 默认数据目录：**用户自己的目录，不是项目目录**。
     *
     * 这么定的直接原因：账号密码现在是明文存库（D35）。放在项目目录里，
     * 用户"把整个文件夹打包发给朋友"或者"整个目录传网盘"时，密码会一起出门。
     * 放到操作系统约定给应用放数据的目录后，项目目录里默认什么都没有。
     *
     * Windows：%LOCALAPPDATA%\SuperStar（找不到就用 %USERPROFILE%\AppData\Local\SuperStar）
     * 其它系统：$XDG_DATA_HOME/superstar，再退到 ~/.local/share/superstar
     */
    public static Path defaultDataDir() {
        String localAppData = System.getenv("LOCALAPPDATA");
        if (localAppData != null && !localAppData.isBlank()) {
            return Path.of(localAppData, "SuperStar").toAbsolutePath().normalize();
        }
        String xdg = System.getenv("XDG_DATA_HOME");
        if (xdg != null && !xdg.isBlank()) {
            return Path.of(xdg, "superstar").toAbsolutePath().normalize();
        }
        String home = System.getProperty("user.home", ".");
        if (System.getProperty("os.name", "").toLowerCase().contains("win")) {
            return Path.of(home, "AppData", "Local", "SuperStar").toAbsolutePath().normalize();
        }
        return Path.of(home, ".local", "share", "superstar").toAbsolutePath().normalize();
    }

    /** 数据目录的绝对路径。不存在就建出来——第一次启动时它一定不存在。 */
    public Path dataDirPath() {
        return Path.of(dataDir).toAbsolutePath().normalize();
    }

    /** worker 脚本的绝对路径。只是算路径，不检查存不存在（不存在由起任务时报错，报错信息更具体）。 */
    public Path workerScriptPath() {
        return Path.of(workerScript).toAbsolutePath().normalize();
    }

    /** 上游目录，可以是空（表示"让 worker 自己决定"）。 */
    public java.util.Optional<Path> upstreamDirPath() {
        if (upstreamDir == null || upstreamDir.isBlank()) {
            return java.util.Optional.empty();
        }
        return java.util.Optional.of(Path.of(upstreamDir).toAbsolutePath().normalize());
    }

    /** 每个任务的工作目录：数据目录下 jobs/<jobId>，上游会把 cookies.txt 之类的东西写进去。 */
    public Path jobWorkDir(String jobId) {
        return dataDirPath().resolve("jobs").resolve(jobId);
    }
}
