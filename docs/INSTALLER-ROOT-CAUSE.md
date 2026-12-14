# 安装包问题根因记录（2026-12-13）

本文只记事实与证据，供下次打包时直接复用，不用再重新排查一遍。

## 现象

运行 `dist\SuperStar-Setup-1.0.0-x64.exe`（Inno Setup 6.7.3 生成，带 `-0.bin` / `-1.bin` 分片）时，安装一开始就弹窗：

```text
Setup was unable to create the directory "C:\Users\ADMINI~1.DES\AppData\Local\Temp\is-UF76JK7LC9.tmp".
Error 5: 拒绝访问。
```

## 复现与证据

1. 用默认 TEMP 跑安装包，Inno 日志原文（`.tmp\real.log` 同内容）：

```text
Setup version: Inno Setup version 6.7.3
User privileges: Administrative
RedirectionGuard status for current process: Enabled in enforcing mode
Setup was unable to create the directory "C:\Users\ADMINI~1.DES\AppData\Local\Temp\is-UOPDVQIGXZ.tmp".
Error 5: 拒绝访问。
```

2. 把 TEMP 指到 `E:\超星小工具\.tmp\itmp` 后，**同一个安装包立刻成功**：

```text
Created protected temporary directory: E:\超星小工具\.tmp\itmp\is-90LOL1728X.tmp
Starting the installation process.
```

3. 应用侧死在同一个操作上。Spring Boot 启动报：

```text
Unable to create tempDir. java.io.tmpdir is set to C:\Users\ADMINI~1.DES\AppData\Local\Temp\
Caused by: java.nio.file.AccessDeniedException: C:\Users\ADMINI~1.DES\AppData\Local\Temp\tomcat.18080.xxxx
```

4. 用 Python 子进程直接验证（排除 Inno 与 Java 自身因素）：

```text
TEMP-DIR     FAIL PermissionError [WinError 5] 拒绝访问: 'C:\Users\ADMINI~1.DES\AppData\Local\Temp\pyprobe-xxxx'
LOCALAPPDATA FAIL PermissionError [WinError 5] 拒绝访问: 'C:\Users\...\AppData\Local\Programs\pyprobe-xxxx'
WORKSPACE    OK   E:\超星小工具\.tmp
```

## 结论

**问题不在安装包，在本机用户目录的写入权限。**

- `C:\Users\<用户>\AppData\Local\Temp` 以及整个 `AppData\Local` 树，对由脚本/工具派生的子进程（Inno 安装器、java、python）创建子目录一律返回 `ERROR_ACCESS_DENIED`（WinError 5）。
- 宿主的 PowerShell 进程自己能建目录（它是被单独放行的那一个），所以"手工能建、程序建不了"这种假象会误导判断。
- 只要程序需要"在系统临时目录里建一个子目录"，就必死：Inno 的 `is-*.tmp`、Tomcat 的 `tomcat.*` 都是同一类操作。
- 可疑来源（未逐一证实）：机器上常驻火绒安全软件（`HipsDaemon` / `HipsTray`）；Temp 目录 ACL 里带一个已不存在的域账户 SID（`S-1-5-21-252598369-...-204844227`），说明配置目录被迁移/改过；系统为 Windows 11 26200，Inno 日志显示 RedirectionGuard 处于 enforcing 模式。

## 已验证的规避方式

1. **安装器不要依赖系统 Temp**：改成"用 PowerShell 复制文件到用户选的目录"，全程不碰 `%TEMP%`。实测安装 0.92 GB / 36373 个文件成功。
2. **应用把临时目录搬到数据目录**：启动前设置 `TEMP`/`TMP`，并加 `-Djava.io.tmpdir`，指向 `<数据目录>\tmp`（该目录需预先创建，JVM 不会自己建）。改完后 `/actuator/health` 返回 200，首页 200。
3. **命令行里不要出现中文路径**：本机把中文作为参数传给子进程会变成 `?`（`-Djava.io.tmpdir=E:\??????`、`powershell -File "中文路径"` 都中招）。改成先 `cd /d` 到安装根目录、再用相对路径启动，问题消失。

## 打包成果状态

- 本轮试做的 PowerShell 安装器（`dist\SuperStar-Setup-1.0.0-x64\`）未达到预期，相关文件已按要求清理。
- 旧的 Inno Setup 安装包已从 `.archive\inno-installer-1.0.0\` 恢复回 `dist\`，保持原样。
- 下次重做时的正确顺序：先确认目标机器的 `%TEMP%` 可用（`cmd /c mkdir "%TEMP%\probe"` 能成功），再决定用 Inno 还是别的打包方式。

## 未验证的部分

- 在正常桌面（非本机受限环境）双击旧 Inno 包是否也会失败，未验证。
- 换用 NSIS / MSI / 其他打包器是否同样被拦截，未验证。
- 火绒具体规则与本现象的关系，未验证（日志是编码过的，读不出可读条目）。
