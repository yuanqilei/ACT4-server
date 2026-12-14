using System;
using System.IO;
using System.Linq;
using System.Text;

internal class ConsoleConfig {
    public int GatewayPort=8188, EntrancePort=7001;
    public bool IsPublicMode, LocalLoginClient;
    public string PublicIp, LauncherRegion="华南区", LauncherServerName="一区",
        LauncherServerState="空闲", LauncherTelecomRegions="华南区",
        LauncherNetcomRegions="华南区", LauncherServerList="一区|空闲",
        LinkWebsite="", LinkService="";
}

internal static class LauncherBuilder {
    static readonly string[] Names={"仙人60启动器.exe","仙人60启动器.exe.config","a4popuppatch.dll","launcher.ini"};
    public static string[] GetExistingOutputFiles(string path) =>
        Names.Select(n=>Path.Combine(path,n)).Where(File.Exists).ToArray();

    static string Value(string s) {
        if ((s??"").IndexOfAny(new[]{'\r','\n','\0'})>=0)
            throw new ArgumentException("配置值不能包含换行或空字符");
        return (s??"").Trim();
    }

    public static (bool Success,string Message) Build(ConsoleConfig c,string path,bool overwrite) {
        if(overwrite || GetExistingOutputFiles(path).Length!=0)
            throw new IOException("模板版不会覆盖已有文件，请另选空目录。");
        var host=Value(c.PublicIp);
        if(Uri.CheckHostName(host)==UriHostNameType.Unknown ||
           c.GatewayPort<1 || c.GatewayPort>65535 || c.EntrancePort<1 || c.EntrancePort>65535)
            throw new ArgumentException("地址或端口无效");
        string ini=string.Join("\r\n",new[]{
            "[gateway]","host = "+(c.LocalLoginClient?"127.0.0.1":host),"port = "+(c.LocalLoginClient?8188:c.GatewayPort),
            "[game]","host = "+host,"port = "+c.EntrancePort,
            "[login]","region = "+Value(c.LauncherRegion),"server = "+Value(c.LauncherServerName),
            "server_state = "+Value(c.LauncherServerState),
            "[links]","website = "+Value(c.LinkWebsite),"helper = ","shop = ","forum = ","service = "+Value(c.LinkService),
            "[regions]","telecom = "+Value(c.LauncherTelecomRegions),"netcom = "+Value(c.LauncherNetcomRegions),
            "[servers]","list = "+Value(c.LauncherServerList),"[debug]","allow_multi = 0",""});
        var data=Names.Take(3).Select(n=>Bundle.Read("template."+n)).ToList();
        data.Add(Encoding.UTF8.GetBytes(ini));
        Directory.CreateDirectory(path);
        int created=0;
        try {
            for(int i=0;i<Names.Length;i++){
                using(var f=new FileStream(Path.Combine(path,Names[i]),FileMode.CreateNew,FileAccess.Write)){
                    created++;
                    f.Write(data[i],0,data[i].Length);
                }
            }
        } catch {
            for(int i=0;i<created;i++) File.Delete(Path.Combine(path,Names[i]));
            throw;
        }
        return (true,"已生成四个文件。launcher.ini 为明文，请勿写入密码或令牌。");
    }
}
