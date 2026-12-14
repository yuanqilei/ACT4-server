using System;
using System.IO;
using System.Reflection;
public static class DesktopLink{
 public static bool EnsureDesktopLink(string folder,string exe){
 try{
 
 string path=Path.Combine(folder,"仙人60启动器.lnk");
 if(File.Exists(path))return false;
 object shell=Activator.CreateInstance(Type.GetTypeFromProgID("WScript.Shell"));
 object link=shell.GetType().InvokeMember("CreateShortcut",BindingFlags.InvokeMethod,null,shell,new object[]{path});
 Type t=link.GetType();
 t.InvokeMember("TargetPath",BindingFlags.SetProperty,null,link,new object[]{exe});
 t.InvokeMember("WorkingDirectory",BindingFlags.SetProperty,null,link,new object[]{Path.GetDirectoryName(exe)});
 t.InvokeMember("IconLocation",BindingFlags.SetProperty,null,link,new object[]{exe+",0"});
 t.InvokeMember("Save",BindingFlags.InvokeMethod,null,link,null);
 return File.Exists(path);
 }catch{return false;}
 }
 public static void AutoLink(){
 try{EnsureDesktopLink(Environment.GetFolderPath(Environment.SpecialFolder.DesktopDirectory),Assembly.GetExecutingAssembly().Location);}catch{}
 }
}

