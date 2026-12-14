using System;
using System.IO;
using System.Linq;
using System.Reflection;
using System.Windows.Forms;
using System.Drawing;
#if !CORE_ONLY && !LOCAL_TEMPLATE
using A4ServerConsole.Models;
using A4ServerConsole.Services;
#endif
class Bundle{
 static Assembly self=typeof(Bundle).Assembly;
 public static byte[] Read(string name){using(var s=self.GetManifestResourceStream(name))using(var m=new MemoryStream()){s.CopyTo(m);return m.ToArray();}}
 [STAThread]static void Main(string[] args){
 try{
 AppDomain.CurrentDomain.AssemblyResolve+=(s,e)=>{var n=new AssemblyName(e.Name).Name;if(n=="A4ServerConsole" && self.GetManifestResourceInfo(n)==null)return null;if(n=="A4ServerConsole"||n=="Newtonsoft.Json"||n=="Microsoft.Web.WebView2.Core"||n=="Microsoft.Web.WebView2.WinForms")return Assembly.Load(Read(n));return null;};
 var dir=Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData),"XianRen60","Runtime",self.ManifestModule.ModuleVersionId.ToString());
 if(args.Contains("--ui-test"))dir=Path.Combine(AppDomain.CurrentDomain.BaseDirectory,"cache");try{Directory.CreateDirectory(dir);}catch(UnauthorizedAccessException){dir=Path.Combine(Path.GetTempPath(),"XR60-"+Guid.NewGuid().ToString("N"));Directory.CreateDirectory(dir);}string file=Path.Combine(dir,"WebView2Loader.dll");var data=Read("loader");
 if(!File.Exists(file))File.WriteAllBytes(file,data);
 if(!File.ReadAllBytes(file).SequenceEqual(data))throw new Exception("WebView2 加载器校验失败。");
 Client.Run(args,dir);
 }catch(Exception ex){if(args.Contains("--ui-test")){Console.WriteLine(ex);Environment.Exit(1);}else MessageBox.Show(ex.Message);}
 }
#if CORE_ONLY
 public static void Build(string host,bool test){MessageBox.Show("独立版不含登录器模板，请使用完整版。");}
#else
 public static void Build(string host,bool test){
 using(var f=new Form{Text="生成配套登录器",ClientSize=new Size(560,586),StartPosition=FormStartPosition.CenterParent,Font=new Font("Microsoft YaHei UI",10),FormBorderStyle=FormBorderStyle.FixedDialog,MaximizeBox=false}){
 var c=new ConsoleConfig();int y=16;
 TextBox Field(string label,string value){
 f.Controls.Add(new Label{Text=label,Left=20,Top=y+3,Width=140,Height=28});
 var t=new TextBox{Left=165,Top=y,Width=370,Text=value};f.Controls.Add(t);y+=38;return t;}
 var ip=Field("游戏服务器地址",host);var gw=Field("登录网关端口",c.GatewayPort.ToString());var entry=Field("游戏入口端口",c.EntrancePort.ToString());
 var region=Field("大区",c.LauncherRegion);var name=Field("服务器名",c.LauncherServerName);var state=Field("状态",c.LauncherServerState);
 var telecom=Field("电信分区",c.LauncherTelecomRegions);var netcom=Field("网通分区",c.LauncherNetcomRegions);var list=Field("服务器列表",c.LauncherServerList);
 var site=Field("官网",c.LinkWebsite);var service=Field("客服",c.LinkService);
#if LOCAL_TEMPLATE
 f.ClientSize=new Size(560,624);
 var useTls=new CheckBox{Left=20,Top=y,Width=510,Height=28,Checked=true,Text="使用 Java 登录客户端（网关固定为本机 8188，游戏地址不变）"};
 f.Controls.Add(useTls);y+=38;
 gw.Enabled=false;
 useTls.CheckedChanged+=delegate{gw.Enabled=!useTls.Checked;if(useTls.Checked)gw.Text="8188";};
#endif
 var path=Field("输出目录","");path.ReadOnly=true;
 name.TextChanged+=delegate{list.Text=name.Text+"|"+state.Text;};state.TextChanged+=delegate{list.Text=name.Text+"|"+state.Text;};
 var choose=new Button{Left=165,Top=y,Width=155,Height=36,Text="选择文件夹…"};f.Controls.Add(choose);
 choose.Click+=delegate{using(var d=new FolderBrowserDialog()){if(d.ShowDialog(f)==DialogResult.OK)path.Text=d.SelectedPath;}};
 var ok=new Button{Left=340,Top=y,Width=195,Height=36,Text="生成配套登录器"};f.Controls.Add(ok);
 f.Controls.Add(new Label{Left=20,Top=y+49,Width=525,Height=54,Text="请核对控制台的游戏地址及端口，不能填 GM 管理端口。建议选择空文件夹，生成后将四个文件一起放入客户端。"});
 void Generate(){
 int Port(string p){if(!int.TryParse(p,out int n)||n<1||n>65535)throw new Exception("端口范围 1–65535");return n;}
 c.PublicIp=ip.Text.Trim();if(Uri.CheckHostName(c.PublicIp)==UriHostNameType.Unknown||string.IsNullOrWhiteSpace(name.Text)||path.Text=="")throw new Exception("请检查地址、服务器名和输出目录。");
 c.IsPublicMode=c.PublicIp!="127.0.0.1";c.GatewayPort=Port(gw.Text);c.EntrancePort=Port(entry.Text);
 c.LauncherRegion=region.Text;c.LauncherServerName=name.Text;c.LauncherServerState=state.Text;c.LauncherTelecomRegions=telecom.Text;c.LauncherNetcomRegions=netcom.Text;c.LauncherServerList=list.Text;c.LinkWebsite=site.Text;c.LinkService=service.Text;
#if LOCAL_TEMPLATE
 c.LocalLoginClient=useTls.Checked;
 if(LauncherBuilder.GetExistingOutputFiles(path.Text).Length>0)throw new IOException("模板版不覆盖已有文件，请另选空目录。");
 if(!test && MessageBox.Show(f,"将生成明文 launcher.ini，配置可被修改。继续？","本地模板",MessageBoxButtons.YesNo,MessageBoxIcon.Warning,MessageBoxDefaultButton.Button2)!=DialogResult.Yes)return;
#endif
 bool exists=LauncherBuilder.GetExistingOutputFiles(path.Text).Length>0;
 if(exists&&(test||MessageBox.Show(f,"目录中已有登录器，备份后覆盖？","确认",MessageBoxButtons.YesNo,MessageBoxIcon.Warning,MessageBoxDefaultButton.Button2)!=DialogResult.Yes))return;
 var result=LauncherBuilder.Build(c,path.Text,exists);if(!result.Success)throw new Exception(result.Message);
 if(!test)MessageBox.Show(f,result.Message);
 }
 ok.Click+=delegate{try{Generate();}catch(Exception ex){MessageBox.Show(f,ex.Message);}};
 if(!test)f.ShowDialog();else{path.Text=Path.Combine(AppDomain.CurrentDomain.BaseDirectory,Guid.NewGuid().ToString());Generate();if(!File.Exists(Path.Combine(path.Text,"仙人60启动器.exe"))||!File.Exists(Path.Combine(path.Text,"仙人60启动器.exe.config"))||LauncherBuilder.GetExistingOutputFiles(path.Text).Length!=4)throw new Exception("missing files");Console.WriteLine("PASS launcher "+path.Text);}
 }}
#endif
}
