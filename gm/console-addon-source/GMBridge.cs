using System;
using System.IO;
using System.Net;
using System.Text;
internal sealed class ConsoleConfig {
    public string DbPath, GatewayDbPath, ClientDir;
    public int GamePort;
    private string LinkFile => Path.Combine(Path.GetDirectoryName(GatewayDbPath),"gm-update-url.txt");
    private string link;
    public string GatewayUpdateDir {
        get { return link ?? (File.Exists(LinkFile) ? File.ReadAllText(LinkFile).Trim() : ""); }
        set { link=value; }
    }
    public void Save() {
        string tmp=LinkFile+"."+Guid.NewGuid().ToString("N");
        File.WriteAllText(tmp,GatewayUpdateDir,new UTF8Encoding(false));
        if(File.Exists(LinkFile)) File.Replace(tmp,LinkFile,null);
        else File.Move(tmp,LinkFile);
    }
}

internal static class GMBridge {
    [STAThread]
    static int Main(string[] args) {
        if (args.Length != 1 || !Console.IsInputRedirected) return 2;
        Console.InputEncoding = new UTF8Encoding(false);
        Console.OutputEncoding = new UTF8Encoding(false);
        try {
            var root = Path.GetFullPath(args[0]);
            Directory.SetCurrentDirectory(AppDomain.CurrentDomain.BaseDirectory);
            var pass = Console.ReadLine();
            if (string.IsNullOrWhiteSpace(pass) || pass.Length < 8) return 3;
            var cfg = new ConsoleConfig {
                DbPath = Path.Combine(root,"data","s1a5.db"),
                GatewayDbPath = Path.Combine(root,"data","gateway.db"),
                ClientDir = Path.Combine(root,"client"),
                GamePort = 10011
            };
#if !ACCOUNT_ONLY
            if (!File.Exists(Path.Combine(cfg.ClientDir,"Script.pvf"))) return 4;
#endif
            SQLitePCL.Batteries_V2.Init();
            var icons = Path.Combine(root,"ImagePacks2");
            if (!Directory.Exists(icons))
                icons = Path.GetFullPath(Path.Combine(root,"..","仙人60模拟客户端","ImagePacks2"));
            using (var server = new Backend(cfg,IPAddress.Loopback,60760,pass,false,icons)) {
                Console.WriteLine("GM 127.0.0.1:60760 SHA256 " + server.Pin);
                Console.Out.Flush();
                Console.ReadLine();
            }
            return 0;
        } catch (Exception ex) {
            Console.Error.WriteLine("GM 接口启动失败：" + ex.GetBaseException().GetType().Name + " " + ex.GetBaseException().Message);
            return 1;
        }
    }
}
