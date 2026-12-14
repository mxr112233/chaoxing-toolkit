using System;
using System.Diagnostics;
using System.IO;
using System.Net;
using System.Net.NetworkInformation;
using System.Threading;
using System.Windows.Forms;

/// <summary>
/// 安装版唯一的入口程序。
///
/// 它自己不常驻：起后端 → 等健康检查通过 → 打开浏览器 → 退出。
/// 后端由 --superstar.exit-on-idle=true 负责“页面全关就退出”，
/// 所以关掉网页之后进程会自己消失，不需要这个启动器去监视。
///
/// 两个本机坑（见 docs/INSTALLER-ROOT-CAUSE.md）：
/// 1. 系统 %TEMP% 对子进程不可写 → 这里把 TEMP/TMP 指到数据目录下的 tmp；
/// 2. 命令行里出现中文路径会被转成问号 → 参数全部用相对路径（-jar app.jar），
///    绝对路径只通过环境变量传（环境块是 Unicode，安全）。
/// </summary>
internal static class Launcher
{
    private const int BasePort = 18080;
    private const int HealthTimeoutSeconds = 90;

    private static string s_logFile;
    private static bool s_noBrowser;

    [STAThread]
    private static int Main(string[] args)
    {
        bool silent = Array.IndexOf(args, "--silent") >= 0;
        s_noBrowser = Array.IndexOf(args, "--no-browser") >= 0;

        string installDir = AppDomain.CurrentDomain.BaseDirectory.TrimEnd(Path.DirectorySeparatorChar);
        string mutexName = "Local\\SuperStarLauncher_"
                           + Math.Abs(installDir.ToLowerInvariant().GetHashCode()).ToString("x8");

        using (var mutex = new Mutex(false, mutexName))
        {
            bool acquired = false;
            try
            {
                acquired = mutex.WaitOne(TimeSpan.FromSeconds(30));
            }
            catch (AbandonedMutexException)
            {
                acquired = true;
            }
            if (!acquired)
            {
                return Fail("另一个启动器正在运行，请稍后再试。", silent);
            }
            try
            {
                return Run(installDir, silent);
            }
            finally
            {
                mutex.ReleaseMutex();
            }
        }
    }

    private static void LogLine(string message)
    {
        try
        {
            if (string.IsNullOrEmpty(s_logFile))
            {
                return;
            }
            File.AppendAllText(s_logFile,
                DateTime.Now.ToString("yyyy-MM-dd HH:mm:ss") + "  " + message + Environment.NewLine);
        }
        catch
        {
        }
    }

    private static int Run(string installDir, bool silent)
    {
        string dataDir = Environment.GetEnvironmentVariable("SUPERSTAR_DATA_DIR");
        if (string.IsNullOrWhiteSpace(dataDir))
        {
            dataDir = Path.Combine(
                Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData), "SuperStar");
        }
        // 安装根目录只放 SuperStar.exe，Java / Python / 脚本 / 上游全部在 app\ 下。
        string appDir = Path.Combine(installDir, "app");
        string portFile = Path.Combine(appDir, "runtime", "port.txt");
        s_logFile = Path.Combine(dataDir, "launcher.log");

        try
        {
            Directory.CreateDirectory(dataDir);
            LogLine("启动 installDir=" + installDir + " appDir=" + appDir + " dataDir=" + dataDir);

            int running = ReadPort(portFile);
            LogLine("port.txt 记录端口=" + running);
            if (running > 0 && IsHealthy(running, 1500))
            {
                LogLine("已有实例在跑，直接打开页面");
                OpenBrowser(running);
                return 0;
            }

            string tmpDir = Path.Combine(dataDir, "tmp");
            Directory.CreateDirectory(tmpDir);

            string javaExe = Path.Combine(appDir, "runtime", "bin", "java.exe");
            if (!File.Exists(javaExe) || !File.Exists(Path.Combine(appDir, "app.jar")))
            {
                return Fail("找不到 app\\runtime\\bin\\java.exe 或 app\\app.jar，安装可能不完整，请重新安装。", silent);
            }

            int port = FindFreePort(BasePort);
            LogLine("选用端口=" + port);

            var psi = new ProcessStartInfo();
            psi.FileName = Path.Combine("runtime", "bin", "java.exe");
            psi.WorkingDirectory = appDir;
            psi.Arguments = "-jar app.jar --server.address=127.0.0.1 --server.port=" + port
                            + " --superstar.exit-on-idle=true";
            psi.UseShellExecute = false;
            psi.CreateNoWindow = true;
            psi.EnvironmentVariables["TEMP"] = tmpDir;
            psi.EnvironmentVariables["TMP"] = tmpDir;
            psi.EnvironmentVariables["SUPERSTAR_DATA_DIR"] = dataDir;
            psi.EnvironmentVariables["SUPERSTAR_PYTHON"] = Path.Combine(appDir, "python.exe");
            psi.EnvironmentVariables["SUPERSTAR_WORKER_SCRIPT"] = Path.Combine(appDir, "service", "worker.py");
            psi.EnvironmentVariables["SUPERSTAR_UPSTREAM_DIR"] = Path.Combine(appDir, "upstream");
            psi.EnvironmentVariables["LOGGING_FILE_NAME"] = Path.Combine(dataDir, "application.log");

            Environment.CurrentDirectory = appDir;
            LogLine("启动命令 " + psi.FileName + " " + psi.Arguments);
            Process.Start(psi);
            LogLine("java 已启动，等待健康检查");

            if (WaitForHealth(port, HealthTimeoutSeconds))
            {
                LogLine("健康检查通过");
                WritePort(portFile, port);
                OpenBrowser(port);
                return 0;
            }
            return Fail("后端启动超时。请查看日志：" + Environment.NewLine
                        + Path.Combine(dataDir, "application.log"), silent);
        }
        catch (Exception ex)
        {
            return Fail(ex.Message, silent);
        }
    }

    private static int ReadPort(string portFile)
    {
        try
        {
            if (!File.Exists(portFile))
            {
                return 0;
            }
            int port;
            return int.TryParse(File.ReadAllText(portFile).Trim(), out port) ? port : 0;
        }
        catch
        {
            return 0;
        }
    }

    private static void WritePort(string portFile, int port)
    {
        try
        {
            Directory.CreateDirectory(Path.GetDirectoryName(portFile));
            File.WriteAllText(portFile, port.ToString());
        }
        catch
        {
        }
    }

    private static int FindFreePort(int start)
    {
        var used = new System.Collections.Generic.HashSet<int>();
        foreach (var endpoint in IPGlobalProperties.GetIPGlobalProperties().GetActiveTcpListeners())
        {
            used.Add(endpoint.Port);
        }
        int port = start;
        while (used.Contains(port) && port < start + 50)
        {
            port++;
        }
        return port;
    }

    private static bool IsHealthy(int port, int timeoutMs)
    {
        try
        {
            var request = (HttpWebRequest)WebRequest.Create("http://127.0.0.1:" + port + "/actuator/health");
            request.Timeout = timeoutMs;
            request.Proxy = null;
            using (var response = (HttpWebResponse)request.GetResponse())
            {
                return response.StatusCode == HttpStatusCode.OK;
            }
        }
        catch
        {
            return false;
        }
    }

    private static bool WaitForHealth(int port, int seconds)
    {
        DateTime deadline = DateTime.UtcNow.AddSeconds(seconds);
        while (DateTime.UtcNow < deadline)
        {
            if (IsHealthy(port, 1500))
            {
                return true;
            }
            Thread.Sleep(700);
        }
        return false;
    }

    private static void OpenBrowser(int port)
    {
        if (s_noBrowser)
        {
            LogLine("跳过打开浏览器（--no-browser）");
            return;
        }
        try
        {
            Process.Start(new ProcessStartInfo("http://127.0.0.1:" + port + "/") { UseShellExecute = true });
            LogLine("已打开浏览器");
        }
        catch (Exception ex)
        {
            LogLine("打开浏览器失败：" + ex.Message);
        }
    }

    private static int Fail(string message, bool silent)
    {
        LogLine("失败：" + message);
        if (!silent)
        {
            MessageBox.Show(message, "SuperStar", MessageBoxButtons.OK, MessageBoxIcon.Error);
        }
        return 1;
    }
}
