using System;
using System.Linq;
using System.IO;
using System.Diagnostics;
using System.Reflection;
using System.Windows;
using System.Windows.Controls;
using System.Management;
using System.Net;
using System.Net.NetworkInformation;
using A4ServerConsole;
using A4ServerConsole.Models;
using A4ServerConsole.Services;
using A4ServerConsole.Services.Gateway;
static class Recovery {
 const BindingFlags Priv=BindingFlags.Instance|BindingFlags.NonPublic;
 static string LogPath=Path.Combine(AppDomain.CurrentDomain.BaseDirectory,"logs","console-health.log");
 public static void Trace(string label,Exception ex=null){
 try{Directory.CreateDirectory(Path.GetDirectoryName(LogPath));File.AppendAllText(LogPath,DateTime.Now.ToString("s")+" "+label+(ex==null?"":" "+ex.GetType().FullName+" "+ex.HResult+" "+ex.StackTrace)+Environment.NewLine);}catch{}}
 public static void Watch(Application app){
 AppDomain.CurrentDomain.UnhandledException+=(sender,e)=>Trace("background fatal",e.ExceptionObject as Exception);
 app.DispatcherUnhandledException+=(sender,e)=>{
 Trace("UI exception",e.Exception);
 if(e.Exception is OutOfMemoryException||e.Exception is AccessViolationException)return;
 e.Handled=true;
 try{MessageBox.Show("控制台操作失败："+e.Exception.GetBaseException().Message+"\n请查看 "+LogPath,"仙人60控制台");}catch{}};
 }
 static bool Listening(int port)=>IPGlobalProperties.GetIPGlobalProperties().GetActiveTcpListeners().Any(ep=>ep.Port==port);
 static Process Match(ConsoleConfig c){
 string expected=Path.GetFullPath(c.JavaExePath);
 var matches=Process.GetProcessesByName(Path.GetFileNameWithoutExtension(expected)).ToArray();
 if(matches.Length==0)return null;
 foreach(var p in matches){
 using(var q=new ManagementObjectSearcher("select CommandLine,ExecutablePath from Win32_Process where ProcessId="+p.Id))
 using(var results=q.Get()){
 foreach(ManagementObject item in results){
 var cmd=(string)item["CommandLine"]??"";
 if(String.Equals((string)item["ExecutablePath"],expected,StringComparison.OrdinalIgnoreCase)&&cmd.IndexOf(c.ServerJarPath,StringComparison.OrdinalIgnoreCase)>=0&&cmd.Contains("-Ds1a5.port="+c.GamePort+"\"")&&!p.HasExited)return p;
 }}}
 return null;
 }
 static void Refresh(MainWindow w)=>typeof(MainWindow).GetMethod("UpdateStatusUi",Priv).Invoke(w,null);
 public static void Bind(MainWindow w,ConsoleConfig c,bool testing){
 var b=(Button)w.FindName("BtnStart");
 var mgr=(GameServerManager)typeof(MainWindow).GetField("_gameServer",Priv).GetValue(w);
 var gw=(GatewayServer)typeof(MainWindow).GetField("_gatewayServer",Priv).GetValue(w);
 var click=(RoutedEventHandler)Delegate.CreateDelegate(typeof(RoutedEventHandler),w,typeof(MainWindow).GetMethod("BtnStart_Click",Priv));
 b.Click-=click;
 if(Listening(c.GamePort))b.ToolTip="已有游戏端口在监听，点击后会先核对进程，不会重复启动。";
 b.Click+=(sender,args)=>{
 try{
 Trace("start request");
 if(mgr.IsRunning||gw.IsRunning)return;
 bool gateway=((CheckBox)w.FindName("ChkEnableGateway")).IsChecked==true;
 if(gateway&&Listening(c.GatewayPort))throw new InvalidOperationException("网关端口已占用："+c.GatewayPort);
 var existing=Match(c);
 if(existing==null){
 if(Listening(c.GamePort)||Listening(c.EntrancePort))throw new InvalidOperationException("游戏或入口端口已占用，未启动第二份服务。");
 click(sender,args);Trace("normal start game="+mgr.IsRunning+" gateway="+gw.IsRunning);return;}
 if(!Listening(c.GamePort)||!Listening(c.EntrancePort))throw new InvalidOperationException("已有同版本进程，游戏端口尚未就绪，未重复启动。");
 if(!testing&&MessageBox.Show(w,"检测到本目录的游戏服 PID "+existing.Id+" 正在运行。\n接管该进程"+(gateway?"并恢复登录网关":"")+"？不会重启游戏服。\n接管后，点击停止服务将结束该游戏进程。","恢复控制台",MessageBoxButton.YesNo,MessageBoxImage.Question)!=MessageBoxResult.Yes)return;
 if(existing.HasExited)throw new Exception("游戏进程已退出，请重新启动。");
 if(gateway&&!gw.Start(c,out var err))throw new Exception(err);
 typeof(GameServerManager).GetField("_process",Priv).SetValue(mgr,existing);
 existing.Exited+=(o,e)=>w.Dispatcher.BeginInvoke((Action)(()=>{if(!mgr.IsRunning){gw.Stop();Refresh(w);}}));
 existing.EnableRaisingEvents=true;
 Refresh(w);Trace("attached "+existing.Id+" gateway="+gw.IsRunning);
 }catch(Exception ex){Trace("start failed",ex);if(testing)throw;MessageBox.Show(w,ex.GetBaseException().Message,"启动未完成");}
 };
 }
}

