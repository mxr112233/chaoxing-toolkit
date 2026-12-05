package com.superstar.api.store;

import com.superstar.api.config.AppProperties;
import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * 在数据目录里放一份"这里存着明文密码"的说明文件。
 *
 * 为什么需要它：账号密码是明文存进 SQLite 的（D35）。技术上没问题——这是用户自己机器上、
 * 只有他自己能读的文件。真正的风险是**误操作**：把整个目录打包发出去了、传到网盘了、
 * 或者把目录当成"配置样例"分享给群里。文件管理器里第一眼看到这个文件名，就能拦住一部分人。
 *
 * 只在文件不存在时写，用户删了它下次启动还会再写回来（因为它是一道提醒，不是可选项）。
 */
@Component
public class DataDirectoryNotice {

    private static final Logger log = LoggerFactory.getLogger(DataDirectoryNotice.class);

    /** 层文件名。用中文和感叹号开头，是为了在文件列表里排在前面、看得懂。 */
    public static final String FILE_NAME = "!请先读我-这里存着账号密码.txt";

    private static final String CONTENT = """
            这个目录里存着你的学习通账号密码。

            怎么存的：明文。没有加密。
            为什么要告诉你：因为工具做得再小心，也救不了"把目录发出去"这种操作。

            可以做：
            - 自己备份这个目录（连 superstar.db 一起拷走即可）
            - 换电脑时整个目录搬到新机器的同一个位置

            别做：
            - 别把整个目录打包发人、传网盘、传群
            - 别把 superstar.db 单独发给别人（那就是一份密码本）
            - 别把本文件当成"可以删的示例"——删掉它不会加密任何东西

            想彻底清掉：关掉程序，删掉整个目录即可。这里没有云端副本。
            """;

    private final AppProperties properties;

    public DataDirectoryNotice(AppProperties properties) {
        this.properties = properties;
    }

    @PostConstruct
    void writeNotice() {
        Path dir = properties.dataDirPath();
        try {
            Files.createDirectories(dir);
            Path target = dir.resolve(FILE_NAME);
            if (Files.exists(target)) {
                return;
            }
            Files.writeString(target, CONTENT, StandardCharsets.UTF_8);
            log.info("数据目录：{}（已在目录里放置密码提醒文件）", dir);
        } catch (IOException e) {
            // 提醒文件写不出来不该拦住整个程序启动
            log.warn("数据目录 {} 的提醒文件没写成功：{}", dir, e.getMessage());
        }
    }
}
