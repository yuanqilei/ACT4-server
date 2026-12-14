using System;
using System.Windows;
using System.Windows.Controls;
using System.Reflection;
using System.Linq;
using System.IO;
using System.Collections.Generic;
using System.Threading;
using System.Threading.Tasks;
using System.Net;
using System.Net.Sockets;
using System.Security.Cryptography;
#if !GM_BRIDGE
using A4ServerConsole;
using A4ServerConsole.Models;
#endif
#if !ACCOUNT_ONLY
using A4GmTool.Core.Services;
#endif
using Newtonsoft.Json.Linq;
using Org.BouncyCastle.Pkcs;
using System.Diagnostics;
class Backend:IDisposable {
#if !ACCOUNT_ONLY
 readonly Icons icons;
#endif
 readonly ConsoleConfig cfg;readonly string root=AppDomain.CurrentDomain.BaseDirectory;
#if !ACCOUNT_ONLY
 readonly GmEnv env=new GmEnv();readonly GmApiRouter router;
#endif
 readonly Codes codes;readonly TcpListener socket;
 readonly Pkcs12Store tls;readonly byte[] secret;readonly object gate=new object();
 readonly HashSet<TcpClient> peers=new HashSet<TcpClient>();volatile bool stopped;readonly SemaphoreSlim slots=new SemaphoreSlim(6);
 public string Pin;public int Port=>((IPEndPoint)socket.LocalEndpoint).Port;
 static byte[] Digest(string p){using(var h=SHA256.Create())return h.ComputeHash(System.Text.Encoding.UTF8.GetBytes(p));}
 public Backend(ConsoleConfig c,IPAddress addr,int port,string pass,bool test=false,string iconDir=null){
 if(string.IsNullOrWhiteSpace(pass))throw new Exception("请设置管理员密码");
 cfg=c;secret=Digest(pass);tls=NativeTls.Open(Path.Combine(root,"GM60.tls"),out Pin,test);
 if(!File.Exists(c.DbPath)||!File.Exists(c.GatewayDbPath))throw new Exception("游戏或网关数据库路径无效");
#if ACCOUNT_ONLY
 codes=new Codes(c,null);
#else
 var packs=iconDir??Path.GetFullPath(Path.Combine(root,@"..\仙人60模拟客户端\ImagePacks2"));
 if(test&&File.Exists("assets.txt")){var a=File.ReadAllLines("assets.txt");c.ClientDir=a[0];packs=a[1];}icons=new Icons(packs);env.Configure(c.DbPath,Path.Combine(c.ClientDir,"Script.pvf"),new List<string>(),c.GamePort);env.GmPort=port;
 router=new GmApiRouter(env);
 codes=new Codes(c,(ch,item,qty)=>JObject.Parse(router.Handle("/api/give",new JObject{{"characNo",ch},{"itemId",item},{"count",qty}})));
#endif
 socket=new TcpListener(addr,port);try{socket.Start(8);if(!SetHandleInformation(socket.Server.Handle,1,0))throw new System.ComponentModel.Win32Exception();}catch{socket.Stop();CloseEnv();throw;}
 Task.Run(()=>Loop());}
 [System.Runtime.InteropServices.DllImport("kernel32.dll",SetLastError=true)]static extern bool SetHandleInformation(IntPtr handle,uint mask,uint flags);void Loop(){
 while(!stopped){try{var c=socket.AcceptTcpClient();if(!slots.Wait(0)){c.Close();continue;}lock(peers){if(stopped){c.Close();return;}peers.Add(c);}Task.Run(()=>Handle(c));}catch{if(!stopped)Thread.Sleep(200);}}}
 void Handle(TcpClient c){
 try{using(c){c.ReceiveTimeout=8000;c.SendTimeout=20000;
 using(var stream=new NativeTls(tls).Accept(c.GetStream())){
 var supplied=Digest((string)Wire.Read(stream,2048)["password"]??"");int diff=0;for(int i=0;i<32;i++)diff|=supplied[i]^secret[i];
 if(diff!=0){Thread.Sleep(1500);Wire.Send(stream,new JObject{{"ok",false}});return;}
 Wire.Send(stream,new JObject{{"ok",true}});c.ReceiveTimeout=1800000;
 while(!stopped){var req=Wire.Read(stream,1048576);var path=(string)req["path"];var b=(JObject)req["body"];JObject reply;
 lock(gate){if(stopped)return;try{
#if ACCOUNT_ONLY
 if(path!="/api/accounts" && path!="/api/csrf")reply=AccountRoutes.Call(cfg,codes,path,b);
#else
 if(path=="/api/mail/send"||path=="/api/bag/send"){
 int ch=(int)b["characNo"],id=(int)b["itemId"],qty=(int)b["count"],plus=(int)b["enhance"],dur=(int)b["endurance"];
 if(ch<=0||id<=0||qty<1||qty>9999||plus<0||plus>31||dur<0||dur>65535)throw new Exception("发放参数无效");
 if(path=="/api/bag/send"&&env.ServerUp)throw new Exception("开服时请使用邮件发放");
 var result=path=="/api/mail/send"?new Online(env).GiveItem(ch,id,qty,plus,dur):new Offline(env).GiveItem(ch,id,qty,plus,dur);
 reply=new JObject{{"ok",result.Ok},{result.Ok?"message":"error",result.Message}};
 }
#endif
 else if(path=="/api/accounts"){
 var rows=new JArray();
 using(var db=new Microsoft.Data.Sqlite.SqliteConnection(new Microsoft.Data.Sqlite.SqliteConnectionStringBuilder{DataSource=cfg.DbPath,Mode=Microsoft.Data.Sqlite.SqliteOpenMode.ReadOnly,Pooling=false}.ToString())){
 db.Open();using(var q=db.CreateCommand()){q.CommandText="SELECT m_id,IFNULL(NULLIF(user_id,''),user_name),cera FROM member_info ORDER BY m_id DESC LIMIT 1000";
 using(var r=q.ExecuteReader())while(r.Read())rows.Add(new JObject{{"id",r.GetInt64(0)},{"user",r.GetValue(1).ToString()},{"points",r.GetValue(2).ToString()}});}}
 reply=new JObject{{"ok",true},{"rows",rows}};}
#if !ACCOUNT_ONLY
 else if(path=="/api/update"){
 string url=(string)b["url"];
 if(url!=null){
 if(url!=""&&(!Uri.TryCreate(url,UriKind.Absolute,out var dest)||dest.Scheme!="https"||dest.UserInfo!=""||url.Any(char.IsControl)))throw new Exception("请填写 HTTPS 直链");
 if(MessageBox.Show("确认修改登录器更新地址？\n"+url,"游戏连接",MessageBoxButton.YesNo)!=MessageBoxResult.Yes)throw new Exception("取消修改");
 var prev=cfg.GatewayUpdateDir;try{cfg.GatewayUpdateDir=url;cfg.Save();}catch{cfg.GatewayUpdateDir=prev;throw;}}
 reply=new JObject{{"ok",true},{"url",cfg.GatewayUpdateDir}};}
 else if(path=="/api/campaign"){codes.Env=env;reply=codes.Campaign(b);}
 else if(path=="/api/codes")reply=codes.Exec(b);
#endif
 else if(path=="/api/csrf")reply=new JObject{{"authenticated",true},{"csrfToken","desktop"}};
 else if(path=="/api/configure"||path=="/api/shutdown"||!path.StartsWith("/api/",StringComparison.Ordinal)||path.EndsWith("/"))throw new Exception("路径配置和启停仅在服务端操作");
#if ACCOUNT_ONLY
 else throw new Exception("不支持此操作");
#else
  else if(path=="/api/icon"){var item=env.Catalog.Item((int)b["id"]);var png=item==null?null:icons.Render(item.IconPath,item.IconFrame);reply=new JObject{{"ok",png!=null},{"png",png??""}};}
 else {reply=JObject.Parse(router.Handle(path,b));if(path=="/api/status")reply["imagepacksReady"]=icons.Ready;}
#endif
 }catch(Exception e){reply=new JObject{{"ok",false},{"error",e.Message}};}}
 Wire.Send(stream,reply);}
 }}}catch(Exception){}finally{lock(peers)peers.Remove(c);slots.Release();}}
 void CloseEnv(){
#if !ACCOUNT_ONLY
 env.Close();
#endif
 }
 public void Dispose(){stopped=true;socket.Stop();lock(peers)foreach(var c in peers)c.Close();lock(gate)CloseEnv();}
}
#if !GM_BRIDGE
class Host {
 [System.Runtime.InteropServices.DllImport("kernel32.dll",CharSet=System.Runtime.InteropServices.CharSet.Unicode)]static extern bool SetDllDirectory(string dir);
 static Backend svc;static bool test;static string root=AppDomain.CurrentDomain.BaseDirectory;
 static void LogGM(string msg){
 try{var dir=Path.Combine(root,"logs");Directory.CreateDirectory(dir);File.AppendAllText(Path.Combine(dir,"gm-startup.log"),DateTime.Now.ToString("s")+" "+msg+Environment.NewLine);}catch(Exception e){Recovery.Trace("GM logging",e);}
 }
 static IPAddress ResolveBind(IPAddress ip){
 if(ip.AddressFamily!=AddressFamily.InterNetwork||ip.Equals(IPAddress.Any))throw new Exception("请使用本机 IPv4 地址");
 if(IPAddress.IsLoopback(ip))return ip;
 var local=System.Net.NetworkInformation.NetworkInterface.GetAllNetworkInterfaces().Where(a=>a.OperationalStatus==System.Net.NetworkInformation.OperationalStatus.Up).SelectMany(a=>a.GetIPProperties().UnicastAddresses).Select(a=>a.Address).Where(a=>a.AddressFamily==AddressFamily.InterNetwork&&!IPAddress.IsLoopback(a)).Distinct().ToArray();
 if(local.Contains(ip))return ip;
 var lan=local.Where(a=>{var x=a.GetAddressBytes();return x[0]==10||(x[0]==172&&x[1]>=16&&x[1]<=31)||(x[0]==192&&x[1]==168);}).ToArray();
 if(lan.Length==1)return lan[0];
 throw new Exception("该公网 IP 不在本机网卡上。请填写本机内网 IP："+string.Join(" / ",local.Select(a=>a.ToString()))+"，或使用 127.0.0.1。");
 }
 static void Setup(MainWindow w){
 var chk=(CheckBox)w.FindName("ChkEnableGm");var old=(Button)w.FindName("BtnOpenGm");
 var cfg=(ConsoleConfig)typeof(MainWindow).GetField("_config",BindingFlags.Instance|BindingFlags.NonPublic).GetValue(w);
 Recovery.Bind(w,cfg,test);chk.IsChecked=false;cfg.EnableGm=false;chk.Visibility=Visibility.Collapsed;old.Visibility=Visibility.Collapsed;
 var parent=(StackPanel)chk.Parent;
 foreach(UIElement u in parent.Children)u.Visibility=Visibility.Collapsed;
 var title=new TextBlock{Text="独立 GM 管理接口 · TLS",FontWeight=FontWeights.Bold,Margin=new Thickness(0,0,0,5)};
 var row=new WrapPanel();var addr=new TextBox{Text="127.0.0.1",Width=115,ToolTip="本机或本机内网 IPv4"};var port=new TextBox{Text="60760",Width=66};
 if(System.Net.NetworkInformation.IPGlobalProperties.GetIPGlobalProperties().GetActiveTcpListeners().Any(x=>x.Port==60760)){port.Text="60761";title.Text="原端口被占用 · GM 请连接 60761";}var toggle=new Button{Content="开启接口",Margin=new Thickness(6,0,0,0),MinWidth=78};row.Children.Add(addr);row.Children.Add(port);row.Children.Add(toggle);
 var pass=new PasswordBox{MaxLength=128,ToolTip="留空沿用原 GM 管理密码。首次或修改密码须 8 位以上。"};
 var tip=new TextBlock{Text="管理密码（留空沿用原密码）",Margin=new Thickness(0,6,0,3)};
 var copy=new Button{Content="复制证书指纹",IsEnabled=false,Margin=new Thickness(0,5,0,0)};
 copy.Click+=(s,e)=>{if(svc!=null)try{Clipboard.SetText(svc.Pin);}catch(Exception ex){Recovery.Trace("clipboard",ex);MessageBox.Show("剪贴板忙，请重试。");}};
 foreach(var el in new UIElement[]{title,row,tip,pass,copy})parent.Children.Add(el);
 toggle.Click+=(s,e)=>{
 toggle.IsEnabled=false;
 string phase="检查地址";LogGM("request");
 try{
 if(svc!=null){phase="停止";svc.Dispose();svc=null;LogGM("stopped");title.Text="独立 GM 管理接口 · 已关闭";return;}
 if(!IPAddress.TryParse(addr.Text.Trim(),out var requested)||!int.TryParse(port.Text,out int n)||n<1024||n>65535)throw new Exception("请填写有效 IPv4 和端口 1024–65535");
 var ip=ResolveBind(requested);
 if(!IPAddress.IsLoopback(ip)&&MessageBox.Show("实际监听 "+ip+":"+n+"。如公网地址由云平台映射，客户端仍填公网 IP。请先限定防火墙来源为管理电脑。继续？","确认远程管理",MessageBoxButton.YesNo,MessageBoxImage.Warning,MessageBoxResult.No)!=MessageBoxResult.Yes)return;
 phase="检查端口";
 if(System.Net.NetworkInformation.IPGlobalProperties.GetIPGlobalProperties().GetActiveTcpListeners().Any(x=>x.Port==n&&(x.Address.Equals(ip)||x.Address.Equals(IPAddress.Any))))throw new Exception("端口已占用，请更换端口");
 phase="读取密码";bool change=pass.Password.Length>0;
 string password=change?pass.Password:cfg.ReadGmPassword();
 if(string.IsNullOrWhiteSpace(password)||password.Length<8)throw new Exception("迁移后请在本机重新输入至少 8 位管理密码");
 if(change&&MessageBox.Show("验证成功后保存新管理密码？","确认",MessageBoxButton.YesNo)!=MessageBoxResult.Yes)return;
 phase="启动 TLS";LogGM("binding "+ip+":"+n);
 Backend pending=null;
 try{
 pending=new Backend(cfg,ip,n,password);
 phase="验证 TLS 和管理员身份";
 using(var probe=new Link(ip.ToString(),n,pending.Pin,password)){}
 if(change){phase="保存密码";var previous=cfg.GmPasswordProtected;try{cfg.SetGmPassword(password);cfg.Save();}catch{cfg.GmPasswordProtected=previous;throw;}((TextBox)w.FindName("TxtGmPassword")).Text=password;}
 svc=pending;pending=null;
 }finally{pending?.Dispose();}
 addr.Text=ip.ToString();pass.Clear();title.Text="GM · 已监听 "+ip+":"+n;LogGM("ready "+ip+":"+n);
 }catch(Exception ex){LogGM(phase+" "+ex);MessageBox.Show(phase+"失败："+ex.Message+"\n日志：logs\\gm-startup.log","GM 接口");}
 finally{toggle.IsEnabled=true;addr.IsEnabled=port.IsEnabled=pass.IsEnabled=svc==null;copy.IsEnabled=svc!=null;toggle.Content=svc==null?"开启接口":"关闭接口";}
 };
 w.Closed+=(s,e)=>svc?.Dispose();
 if(test){Console.WriteLine("original window="+w.GetType().FullName+" web="+cfg.EnableGm+" open="+old.Visibility+" start="+(w.FindName("BtnStart")!=null)+" settings="+(w.FindName("BtnSettings")!=null));w.Dispatcher.BeginInvoke((Action)(()=>Smoke(cfg)));}
 }
 static async void Repro(MainWindow w,ConsoleConfig c){
try{
var dir=Path.Combine(root,Guid.NewGuid().ToString());Directory.CreateDirectory(dir);
c.DbPath=Path.Combine(dir,"test.db");c.GatewayDbPath=Path.Combine(dir,"gateway.db");c.ClientDir=File.ReadAllLines("assets.txt")[0];c.ServerRootDir=dir;c.BackupDir=Path.Combine(dir,"backups");c.ServerJarPath=Path.Combine(root,"Mock.exe");c.JavaExePath=c.ServerJarPath;c.GatewayPort=59783;c.GamePort=59784;c.EntrancePort=59785;c.IsPublicMode=false;File.Copy("fixture.db",c.DbPath);File.WriteAllBytes(c.GatewayDbPath,new byte[0]);
((CheckBox)w.FindName("ChkEnableGateway")).IsChecked=true;
Console.WriteLine("GM start");svc=new Backend(c,IPAddress.Loopback,0,Guid.NewGuid().ToString(),true);
if(File.Exists("recover.flag")){
var mock=Process.Start(new ProcessStartInfo(c.JavaExePath,"\"-Ds1a5.port=59784\" -jar \""+c.ServerJarPath+"\""){UseShellExecute=false,CreateNoWindow=true});Console.WriteLine("mock pid="+mock.Id);await Task.Delay(600);}
Console.WriteLine("click start");((Button)w.FindName("BtnStart")).RaiseEvent(new RoutedEventArgs(Button.ClickEvent));
await Task.Delay(2200);Console.WriteLine(((TextBlock)w.FindName("TxtStatus")).Text);
var gw=(A4ServerConsole.Services.Gateway.GatewayServer)typeof(MainWindow).GetField("_gatewayServer",BindingFlags.Instance|BindingFlags.NonPublic).GetValue(w);
Console.WriteLine("gateway="+gw.IsRunning);bool ok=gw.IsRunning;
((Button)w.FindName("BtnStop")).RaiseEvent(new RoutedEventArgs(Button.ClickEvent));svc.Dispose();Environment.Exit(ok?0:2);
}catch(Exception ex){Console.WriteLine(ex);Environment.Exit(3);}}
static void Smoke(ConsoleConfig c){
 try{var folder=Path.Combine(root,Guid.NewGuid().ToString());Directory.CreateDirectory(folder);
 c.DbPath=Path.Combine(folder,"test.db");c.GatewayDbPath=Path.Combine(folder,"gateway.db");c.ClientDir=folder;
  File.Copy(Path.Combine(root,"fixture.db"),c.DbPath);
 using(var db=new Microsoft.Data.Sqlite.SqliteConnection("Data Source="+c.DbPath+";Pooling=false")){db.Open();using(var q=db.CreateCommand()){
 q.CommandText="ALTER TABLE member_info ADD COLUMN user_id TEXT DEFAULT 'demo';ALTER TABLE member_info ADD COLUMN user_name TEXT;ALTER TABLE inventory ADD COLUMN inventory BLOB;ALTER TABLE inventory ADD COLUMN equipslot BLOB;INSERT INTO inventory VALUES(1,0,$i,$e)";
 q.Parameters.AddWithValue("$i",new A4GmTool.Core.Data.ItemContainer(249).Encode());q.Parameters.AddWithValue("$e",new A4GmTool.Core.Data.ItemContainer(12).Encode());q.ExecuteNonQuery();}}
 c.GamePort=59987;if(GmEnv.PortOpen("127.0.0.1",c.GamePort,200))throw new Exception("test port in use");File.WriteAllBytes(c.GatewayDbPath,new byte[0]);string p=new Random().Next(10000000,99999999).ToString();
 if(!ResolveBind(IPAddress.Loopback).Equals(IPAddress.Loopback))throw new Exception("bind");try{var mapped=ResolveBind(IPAddress.Parse("192.0.2.45"));Console.WriteLine("PASS mapped to local NIC");}catch(Exception){Console.WriteLine("Nonlocal IP requires explicit local address");}using(var server=new Backend(c,IPAddress.Loopback,0,p,true)){
 using(var link=new Link("127.0.0.1",server.Port,server.Pin,p)){
 JObject Do(string path,string args)=>link.Call("/api/"+path,JObject.Parse(args));
 void Check(bool ok,string label){if(!ok)throw new Exception(label);Console.WriteLine("PASS "+label);}
 Check((int)Do("characters","{}")["characters"][0]["characNo"]==1,"character");
 var acc=Do("accounts","{}");Check((bool)acc["ok"]&&(string)acc["rows"][0]["user"]=="demo","accounts");Check((bool)Do("update","{}")["ok"],"update read");Check((bool)Do("campaign","{op:'list'}")["ok"],"list");  if(File.Exists("assets.txt")){
 JObject status=null;for(int k=0;k<100;k++){status=Do("status","{}");if((bool?)status["catalogReady"]==true)break;Thread.Sleep(250);}
 Console.WriteLine("assets "+status["itemCount"]+" items "+status["catalogCount"]+" entries NPK "+status["imagepacksReady"]);
 var sample=Do("catalog","{size:100,named:1,page:7}");bool icon=false;int shown=0;
 foreach(var v in sample["items"]){var im=Do("icon","{id:"+v["id"]+"}");if(shown++<2)Console.WriteLine(v["id"]+" "+im["error"]+" "+im["reason"]+" "+im["ok"]);if(((string)im["png"]??"").StartsWith("iVBOR")){icon=true;break;}}Check(icon,"real PVF/NPK icon PNG");}
 var mail=Do("mail/send","{characNo:1,itemId:3602,count:2,enhance:0,endurance:0}");if(!(bool)mail["ok"])throw new Exception((string)mail["error"]);
 var bundle=Do("campaign","{op:'generate',scope:'account',limit:1,n:2,days:5,points:30,gold:50,items:[{id:3602,qty:1},{id:3603,qty:2}]}");
 if(!(bool)bundle["ok"])throw new Exception((string)bundle["error"]);
 JObject Claim(int i,int ch)=>Do("campaign","{op:'claim',target:"+ch+",code:'"+(string)bundle["generated"][i]+"'}");
 var one=Claim(0,1);if(!(bool)one["ok"])throw new Exception((string)one["error"]);
 Check(!(bool)Claim(0,1)["ok"]&&((string)Claim(1,2)["error"]).Contains("上限"),"repeat and account daily limit");
 using(var db2=new Microsoft.Data.Sqlite.SqliteConnection("Data Source="+c.DbPath)){db2.Open();using(var cmd=db2.CreateCommand()){cmd.CommandText="SELECT COUNT(*)=4 AND SUM(gold)=50 AND SUM(add_info)=5 AND (SELECT cera FROM member_info WHERE m_id=1)=30 FROM postal WHERE receive_charac_no=1";Check(Convert.ToInt32(cmd.ExecuteScalar())==1,"mail + multi reward + gold + points");}}
 var regs=Do("codes","{kind:'reg',op:'generate',n:3}");Check(regs["rows"].Count()==3,"register generate");
 Check((bool)Do("codes","{kind:'reg',op:'toggle',enabled:true}")["enabled"],"required");
 var res=Do("codes","{kind:'gift',op:'generate',item:3602,qty:1,days:2,n:5}");Check(res["rows"].Count()==5,"gift generate");
 var claim="{kind:'gift',op:'claim',target:1,code:'"+(string)res["generated"][0]+"'}";
  var first=Do("codes",claim);if(!(bool)first["ok"])throw new Exception((string)first["error"]);
 Check(!(bool)Do("codes",claim)["ok"],"duplicate claim blocked");
 var items=Do("inventory","{characNo:1,container:0}");Check((int)items["rows"][0]["itemId"]==3602&&items["rows"].Count()==1,"offline gift 3602 in fixture inventory");
 }
  if(File.Exists("client.path")){
 var pi=new ProcessStartInfo(File.ReadAllText("client.path").Trim(),"--ui-test"){UseShellExecute=false,CreateNoWindow=true,RedirectStandardOutput=true,WindowStyle=ProcessWindowStyle.Hidden};
 pi.EnvironmentVariables["XR_TEST_LINK"]=server.Port+"|"+server.Pin+"|"+p;
 using(var child=Process.Start(pi)){if(!child.WaitForExit(22000))throw new Exception("UI timeout");Console.WriteLine(child.StandardOutput.ReadToEnd());if(child.ExitCode!=0)throw new Exception("UI failed");}}
 try{new Link("127.0.0.1",server.Port,server.Pin,"wrong");throw new Exception("bad password accepted");}catch(UnauthorizedAccessException){Console.WriteLine("PASS wrong password denied");}
 try{new Link("127.0.0.1",server.Port,"wrong",p);throw new Exception("bad cert accepted");}catch(System.Security.Authentication.AuthenticationException){Console.WriteLine("PASS wrong pin denied");}
 }Environment.Exit(0);}catch(Exception e){Console.WriteLine(e);Environment.Exit(1);}}
 [STAThread]static int Main(string[] args){
 test=args.Contains("--test")&&File.Exists(Path.Combine(root,"fixture.db"));Directory.SetCurrentDirectory(root);
 SetDllDirectory(Path.Combine(root,"lib"));
 try{
 var app=new App();app.InitializeComponent();app.StartupUri=new Uri("/A4ServerConsole;component/mainwindow.xaml",UriKind.Relative);
 EventManager.RegisterClassHandler(typeof(MainWindow),FrameworkElement.LoadedEvent,new RoutedEventHandler((sender,e)=>{if(sender==e.OriginalSource&&sender is MainWindow w&&w.Tag as string!="desk"){w.Tag="desk";Setup(w);}}));
 if(!test)Recovery.Watch(app);app.DispatcherUnhandledException+=(s,e)=>{if(test){Console.WriteLine(e.Exception);Environment.Exit(1);}};
 return app.Run();}catch(Exception e){if(test)Console.WriteLine(e);else MessageBox.Show(e.Message);return 1;}}
}
#endif
