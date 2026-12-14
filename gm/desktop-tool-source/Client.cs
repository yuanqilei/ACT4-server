using System.Security.Cryptography;using System;
using System.Text;
using System.Drawing;
using System.IO;
using System.Linq;
using System.Net;
using System.Threading.Tasks;
using System.Windows.Forms;
using Microsoft.Web.WebView2.Core;
using Microsoft.Web.WebView2.WinForms;
using Newtonsoft.Json.Linq;
class Client:Form {
 static string root=AppDomain.CurrentDomain.BaseDirectory;
 const string origin="https://gm60.local/";
 Link link;WebView2 view;Panel panel;TextBox host,port,pwd,pin;Button go;Label note;bool test;
 TextBox Field(string label,string value,int y){
 panel.Controls.Add(new Label{Text=label,Left=38,Top=y,AutoSize=true,ForeColor=Color.Gainsboro});
 var t=new TextBox{Left=38,Top=y+26,Width=455,Text=value,BackColor=Color.FromArgb(22,26,35),ForeColor=Color.White,BorderStyle=BorderStyle.FixedSingle};panel.Controls.Add(t);return t;}
 Client(bool smoke){
 Icon=Icon.ExtractAssociatedIcon(Application.ExecutablePath);test=smoke;Text="仙人60 GM管理器";Font=new Font("Microsoft YaHei UI",10);StartPosition=FormStartPosition.CenterScreen;
 BackColor=Color.FromArgb(21,24,33);ClientSize=new Size(600,556);MinimumSize=Size;
 panel=new Panel{Width=532,Height=500,BackColor=Color.FromArgb(28,33,45)};Controls.Add(panel);
 Resize+=(s,e)=>Center();Center();
 panel.Controls.Add(new Label{Text="仙人60  /  GM 管理器",Font=new Font(Font.FontFamily,16,FontStyle.Bold),ForeColor=Color.FromArgb(247,181,0),Left=35,Top=22,AutoSize=true});
 host=Field("服务端 IP 或主机名","127.0.0.1",79);port=Field("管理端口","60760",146);
 pin=Field("证书指纹（从原控制台复制）","",213);pwd=Field("管理员密码","",280);pwd.UseSystemPasswordChar=true;pwd.MaxLength=128;
 go=new Button{Text="连接并登录",Left=38,Top=375,Width=455,Height=42,FlatStyle=FlatStyle.Flat,BackColor=Color.FromArgb(247,181,0)};
 panel.Controls.Add(go);AcceptButton=go;note=new Label{Left=38,Top=425,Width=455,Height=78,ForeColor=Color.Gainsboro,Text="本机和远程均使用 TLS 加密连接。勾选项在登录成功后由当前 Windows 用户加密保存。"};panel.Controls.Add(note);
 Setup();go.Click+=async(s,e)=>await Login();
 FormClosed+=(s,e)=>link?.Dispose();
 if(test){Opacity=0;ShowInTaskbar=false;Shown+=async(s,e)=>{try{var info=Environment.GetEnvironmentVariable("XR_TEST_LINK");if(info!=null){Environment.SetEnvironmentVariable("XR_TEST_LINK",null);var parts=info.Split('|');Bundle.Build("127.0.0.1",true);TestLogin(parts);link=new Link("127.0.0.1",int.Parse(parts[0]),parts[1],parts[2]);}await Open();}catch(Exception x){Fail(x);}};}
 }
 CheckBox remember,trust;
 string Store=>test?Path.Combine(root,"test-login.bin"):Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData),"XianRen60","login.bin");
 void SaveLogin(string ip,int n,string sha,string pass){
 if(!remember.Checked&&!trust.Checked){File.Delete(Store);return;}
 Directory.CreateDirectory(Path.GetDirectoryName(Store));
 var data=new JObject{{"host",ip},{"port",n},{"pin",trust.Checked?sha:""},{"pwd",remember.Checked?pass:""}};
 var bytes=ProtectedData.Protect(Encoding.UTF8.GetBytes(data.ToString()),null,DataProtectionScope.CurrentUser);
 string temp=Store+"."+Guid.NewGuid().ToString("N");
 try{File.WriteAllBytes(temp,bytes);if(File.Exists(Store))File.Replace(temp,Store,null);else File.Move(temp,Store);}finally{File.Delete(temp);}
 }
 void Restore(){
 if(!File.Exists(Store))return;
 try{var obj=JObject.Parse(Encoding.UTF8.GetString(ProtectedData.Unprotect(File.ReadAllBytes(Store),null,DataProtectionScope.CurrentUser)));
 host.Text=(string)obj["host"];port.Text=obj["port"].ToString();pin.Text=(string)obj["pin"];pwd.Text=(string)obj["pwd"];
 trust.Checked=pin.TextLength>0;remember.Checked=pwd.TextLength>0;
 }catch{note.Text="本机保存的登录信息无法读取，请重新填写。";}
 }
 void Setup(){
 CheckBox Box(string title,int x){var b=new CheckBox{Text=title,AutoSize=true,Left=x,Top=339,ForeColor=Color.White};panel.Controls.Add(b);return b;}
 remember=Box("记住密码",38);trust=Box("记住证书指纹",174);
 var forget=new Button{Text="清除记录",Left=389,Top=334,Width=104,Height=31,FlatStyle=FlatStyle.Flat,ForeColor=Color.Gainsboro};panel.Controls.Add(forget);
 forget.Click+=(s,e)=>{try{File.Delete(Store);pwd.Clear();pin.Clear();remember.Checked=trust.Checked=false;note.Text="已清除本机保存的登录信息。";}catch(Exception ex){note.Text=ex.Message;}};
 host.TextChanged+=(s,e)=>{pin.Clear();pwd.Clear();};port.TextChanged+=(s,e)=>{pin.Clear();pwd.Clear();};
 pin.TextChanged+=(s,e)=>{if(trust.Checked)pwd.Clear();};
 if(!test)Restore();
 }
 void TestLogin(string[] parts){
 try{
 foreach(int mode in new[]{3,1,2,0}){
 remember.Checked=(mode&1)!=0;trust.Checked=(mode&2)!=0;
 SaveLogin("127.0.0.1",int.Parse(parts[0]),parts[1],parts[2]);
 pwd.Clear();pin.Clear();Restore();
 if(pwd.Text!=((mode&1)!=0?parts[2]:"")||pin.Text!=((mode&2)!=0?parts[1]:"")||(mode==0&&File.Exists(Store)))throw new Exception("restore failed");
 if(mode==3){port.Text="1";if(pwd.TextLength+pin.TextLength!=0)throw new Exception("stale credentials");}
 }
 Console.WriteLine("PASS DPAPI both/password/pin/none + endpoint reset");
 }finally{File.Delete(Store);}
 }
 void Center(){panel.Left=(ClientSize.Width-panel.Width)/2;panel.Top=(ClientSize.Height-panel.Height)/2;}
 async Task Login(){
 if(!go.Enabled)return;go.Enabled=false;panel.Enabled=false;
 try{var ip=host.Text.Trim();int n=int.Parse(port.Text);var sha=pin.Text.Trim();var pass=pwd.Text;pwd.Clear();if(sha.Length!=64||pass.Length==0)throw new Exception("请填写正确指纹和密码");
 note.Text="正在验证服务端和管理员身份…";link=await Task.Run(()=>new Link(ip,n,sha,pass));try{SaveLogin(ip,n,sha,pass);}catch{MessageBox.Show("登录成功，但本机记录更新失败，请检查权限并清除旧记录。");}await Open();}
 catch(Exception ex){Logout();note.Text=ex.Message;}finally{go.Enabled=true;panel.Enabled=true;}}
 void Logout(){link?.Dispose();link=null;view?.Dispose();view=null;panel.Visible=true;AcceptButton=go;note.Text="已退出，请重新登录。";}
 void Fail(Exception e){Console.WriteLine(e);Environment.Exit(1);}
 async Task Open(){
 panel.Visible=false;AcceptButton=null;Size=new Size(1350,840);CenterToScreen();
 view=new WebView2{Dock=DockStyle.Fill};Controls.Add(view);view.BringToFront();
 string profile=Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData),"XianRen60","DesktopGM");
 if(test)profile=Path.Combine(root,"test-profile");
 var environment=await CoreWebView2Environment.CreateAsync(null,profile);
 await view.EnsureCoreWebView2Async(environment);
 var core=view.CoreWebView2;core.Settings.AreDevToolsEnabled=false;core.Settings.AreDefaultContextMenusEnabled=false;
 core.Settings.AreHostObjectsAllowed=false;core.Settings.IsStatusBarEnabled=false;
 
 core.NavigationStarting+=(s,e)=>{if(!e.Uri.StartsWith(origin,StringComparison.Ordinal))e.Cancel=true;};
 core.NewWindowRequested+=(s,e)=>e.Handled=true;
 core.DownloadStarting+=(s,e)=>e.Cancel=true;
 core.AddWebResourceRequestedFilter("*",CoreWebView2WebResourceContext.All);
 core.WebResourceRequested+=Request;
 core.WebMessageReceived+=(s,e)=>{
 if(!e.Source.StartsWith(origin,StringComparison.Ordinal))return;
 try{var v=JToken.Parse(e.WebMessageAsJson);if(v.Type==JTokenType.String){if((string)v=="launcher"&&link!=null)BeginInvoke((Action)(()=>Bundle.Build(host.Text.Trim(),false)));if((string)v=="logout")BeginInvoke((Action)Logout);return;}
 if((string)v["type"]!="export")return;
 var list=v["list"].Values<string>().ToArray();if(list.Length>1000||list.Any(x=>!System.Text.RegularExpressions.Regex.IsMatch(x,@"\A[A-Za-z0-9_-]{1,64}\z")))throw new Exception("码格式不符");
 using(var f=new SaveFileDialog{Filter="文本文件|*.txt",FileName=((string)v["kind"]=="reg"?"注册码":"兑换码")+DateTime.Now.ToString("yyyyMMdd-HHmmss")+".txt"})if(f.ShowDialog()==DialogResult.OK)File.WriteAllLines(f.FileName,list);
 }catch(Exception ex){MessageBox.Show(ex.Message);}};
 if(test)core.NavigationCompleted+=async(s,e)=>{try{
 await Task.Delay(1300);
 var v=await core.ExecuteScriptAsync(@"(async()=>{})();document.querySelector('button[data-page=gift]').click();document.querySelector('button[data-page=reg]').click();[document.querySelectorAll('.nav-item').length,!!document.querySelector('.page[data-page=reg].active'),!!document.querySelector('[data-page=inventory]'),!!document.querySelector('[data-page=character]'),typeof post]");
 Console.WriteLine(v);await Task.Delay(500);Console.WriteLine(await core.ExecuteScriptAsync("document.querySelector('#note-reg').textContent"));
  if(link!=null){
 await core.ExecuteScriptAsync("document.querySelector('#nav [data-page=accounts]').click()");
 await Task.Delay(700);
 await core.ExecuteScriptAsync("document.querySelector('#userRows tr').click();document.querySelector('#roleRows tr').click()");
 var active=await core.ExecuteScriptAsync("document.getElementById('characterSelect').value");Console.WriteLine("selected="+active);
 await core.ExecuteScriptAsync("let zz=new Image();zz.id='verifyIcon';document.body.append(zz);zz.src='/api/icon/?id=3602';");
 await Task.Delay(900);var width=await core.ExecuteScriptAsync("document.getElementById('verifyIcon').naturalWidth");Console.WriteLine("icon width="+width);if(active!="\"1\""||int.Parse(width)<1)Environment.Exit(4);}
 Environment.Exit(v.Contains("true,true,true")&&v.Contains("function")&&posts>=2?0:1);}catch(Exception x){Fail(x);}};
#if CORE_ONLY
 await core.AddScriptToExecuteOnDocumentCreatedAsync("window.gmCoreOnly=true;");
#endif
 core.Navigate(origin+"index.html");
 }
 int posts;
 async void Request(object sender,CoreWebView2WebResourceRequestedEventArgs e){
 var core=(CoreWebView2)sender;var req=e.Request;var url=new Uri(req.Uri);
 if(!req.Uri.StartsWith(origin,StringComparison.Ordinal)){if(url.Scheme!="data"&&url.Scheme!="blob")e.Response=core.Environment.CreateWebResourceResponse(null,403,"Denied","");return;}
 string path=url.AbsolutePath.TrimEnd('/');
  if(!path.StartsWith("/api/",StringComparison.Ordinal)&&path!="/logout"){
 var name=path.TrimStart('/');
 if(!new[]{"index.html","app.js","codes.js","style.css","icon.png","favicon.ico"}.Contains(name)){e.Response=core.Environment.CreateWebResourceResponse(null,404,"Missing","");return;}
 string mime=name.EndsWith(".js")?"text/javascript":name.EndsWith(".html")?"text/html":name.EndsWith(".css")?"text/css":name.EndsWith(".png")?"image/png":"image/x-icon";
 e.Response=core.Environment.CreateWebResourceResponse(new MemoryStream(Bundle.Read("web."+name)),200,"OK","Content-Type: "+mime+"\r\nCache-Control: no-store\r\nContent-Security-Policy: default-src 'self'; script-src 'self'; style-src 'self' 'unsafe-inline'; img-src 'self' data:; frame-src 'none'; object-src 'none'; base-uri 'none'");return;}
 var def=e.GetDeferral();
 try{
 JObject b=new JObject();
 if(req.Method=="POST"&&req.Content!=null){var reader=new StreamReader(req.Content);string data=reader.ReadToEnd();if(data.Length!=0)b=JObject.Parse(data);}
 else {var q=System.Web.HttpUtility.ParseQueryString(url.Query);foreach(string key in q.AllKeys)if(key!=null)b[key]=q[key];}
 JObject result;
 if(path=="/logout"){link?.Dispose();result=new JObject{{"ok",true}};}
 else if(test&&link==null){Console.WriteLine(req.Method+" "+path);if(path=="/api/codes"&&(string)b["op"]=="list")posts++;result=JObject.Parse("{authenticated:true,csrfToken:'test',characters:[],ok:true,rows:[],enabled:true}");}
 else {var session=link;result=await Task.Run(()=>session.Call(path,b));if(test&&path=="/api/codes"&&(bool?)result["ok"]==true)posts++;}
 bool png=(path=="/api/icon"||path=="/api/skill-icon")&&!string.IsNullOrEmpty((string)result["png"]);
 var bytes=png?Convert.FromBase64String((string)result["png"]):Encoding.UTF8.GetBytes(result.ToString(Newtonsoft.Json.Formatting.None));
 e.Response=core.Environment.CreateWebResourceResponse(new MemoryStream(bytes),200,"OK","Cache-Control: no-store\r\nContent-Type: "+(png?"image/png":"application/json; charset=utf-8"));
 }catch(Exception ex){if(test)Console.WriteLine(ex);try{e.Response=core.Environment.CreateWebResourceResponse(new MemoryStream(Encoding.UTF8.GetBytes("{\"error\":\"连接中断，请重新登录。写操作请先核对结果。\"}")),503,"Disconnected","Content-Type: application/json");}catch{}}
 finally{def.Complete();}
 }
 [STAThread]public static void Run(string[] args,string dir){CoreWebView2Environment.SetLoaderDllFolderPath(dir);Application.EnableVisualStyles();Application.Run(new Client(args.Contains("--ui-test")&&File.Exists(Path.Combine(root,"test.flag"))));}
}
