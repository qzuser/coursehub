using System;
using System.Diagnostics;
using System.IO;
using System.Text;
using System.Threading;

// icve-multi 的一键启动器：有 icve-multi.exe 就用它，没有就回落 python -m app
class IcveLauncher
{
    static string root;
    static bool standalone;
    static string exePath;

    static int Main(string[] args)
    {
        try { Console.OutputEncoding = Encoding.UTF8; } catch { }
        root = AppDomain.CurrentDomain.BaseDirectory;

        exePath = FindBundled();
        standalone = exePath != null;

        if (!standalone && !PythonExists())
        {
            Console.WriteLine("[错误] 既没有 icve-multi.exe，也没找到 Python。");
            Console.WriteLine("       把 icve-multi.exe 放到本目录，或装 Python 3.10+。");
            Pause();
            return 2;
        }

        if (args.Length > 0) return Run(string.Join(" ", args));

        while (true)
        {
            Console.Clear();
            Console.WriteLine("==================================================================");
            Console.WriteLine("   智慧职教（ICVE）刷课工具  -  SPOC / MOOC / 资源库");
            Console.WriteLine("==================================================================");
            Console.WriteLine("   1. 保存登录态   (贴 JWT)");
            Console.WriteLine("   2. 看有哪些课   (list)");
            Console.WriteLine("   3. 开刷（全部）  (run -c all)");
            Console.WriteLine("   4. 只演练不真刷  (run -c all --dry-run)");
            Console.WriteLine("   5. 看登录态/上次结果 (status)");
            Console.WriteLine("   6. 环境体检     (doctor)");
            Console.WriteLine("   7. 离线自检     (selftest)");
            Console.WriteLine("   0. 退出");
            Console.WriteLine("==================================================================");
            Console.WriteLine("   [回车] 直接走 5（只看状态，不会误开刷）");
            Console.WriteLine("   解释器：" + (standalone ? "内置（不需要装 Python）" : "系统 Python"));
            Console.Write("\n  选一个（0-7）：");

            string input = Console.ReadLine();
            if (input == null) return 0;
            input = input.Trim();
            if (input.Length == 0) input = "5";

            switch (input)
            {
                case "0": return 0;
                case "1":
                    Console.Clear();
                    Console.WriteLine("   浏览器登录 https://www.icve.com.cn 后，按 F12 -> Console，敲：");
                    Console.WriteLine("       localStorage.getItem('token')");
                    Console.WriteLine("   把带引号的那一整串（JWT，两个点）粘到这里：\n");
                    Console.Write("  token> ");
                    string tk = Console.ReadLine();
                    if (!string.IsNullOrEmpty(tk)) Run("login --token \"" + tk.Trim() + "\"");
                    Pause();
                    break;
                case "2": Run("list"); Pause(); break;
                case "3":
                    Console.Write("\n  课程序号（留空=全部，可写 1,3 或 2-4）：");
                    string cs = Console.ReadLine();
                    if (cs == null) cs = "";
                    cs = cs.Trim();
                    if (cs.Length == 0) cs = "all";
                    Run("run -c \"" + cs + "\"");
                    Pause();
                    break;
                case "4": Run("run -c all --dry-run"); Pause(); break;
                case "5": Run("status"); Pause(); break;
                case "6": Run("doctor"); Pause(); break;
                case "7": Run("selftest"); Pause(); break;
                default:
                    Console.WriteLine("  看不懂这个选项：" + input);
                    Pause();
                    break;
            }
        }
    }

    static string FindBundled()
    {
        string env = Environment.GetEnvironmentVariable("ICVE_MULTI_EXE");
        if (!string.IsNullOrEmpty(env) && File.Exists(env)) return env;
        string a = Path.Combine(root, "icve-multi.exe");
        if (File.Exists(a)) return a;
        string b = Path.Combine(Path.Combine(root, "bin"), "icve-multi.exe");
        if (File.Exists(b)) return b;
        return null;
    }

    static bool PythonExists()
    {
        try
        {
            ProcessStartInfo psi = new ProcessStartInfo("python", "-c \"import sys\"");
            psi.CreateNoWindow = true;
            psi.UseShellExecute = false;
            psi.RedirectStandardOutput = true;
            psi.RedirectStandardError = true;
            Process p = Process.Start(psi);
            p.WaitForExit(5000);
            return p.ExitCode == 0;
        }
        catch { return false; }
    }

    static int Run(string appArgs)
    {
        string file;
        string args;
        if (standalone)
        {
            file = exePath;
            args = appArgs;
        }
        else
        {
            file = "python";
            args = "-m app " + appArgs;
        }
        try
        {
            ProcessStartInfo psi = new ProcessStartInfo(file, args);
            psi.WorkingDirectory = root;
            psi.UseShellExecute = false;
            Console.WriteLine("\n  > " + Path.GetFileName(file) + " " + appArgs + "\n");
            Process p = Process.Start(psi);
            p.WaitForExit();
            Console.WriteLine("\n  退出码 " + p.ExitCode);
            return p.ExitCode;
        }
        catch (Exception ex)
        {
            Console.WriteLine("  [错误] 启动失败：" + ex.Message);
            return 2;
        }
    }

    static void Pause()
    {
        Console.WriteLine("\n  按回车继续…");
        Console.ReadLine();
    }
}