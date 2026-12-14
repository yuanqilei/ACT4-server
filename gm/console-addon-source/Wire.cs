using System;
using System.IO;
using System.Text;
using System.Net.Sockets;
using System.Security.Cryptography;
using System.Net.Security;
using System.Security.Authentication;
using System.Security.Cryptography.X509Certificates;
using Newtonsoft.Json.Linq;
static class Wire{
 public static string Pin(X509Certificate c){using(var h=SHA256.Create())return BitConverter.ToString(h.ComputeHash(c.GetRawCertData())).Replace("-","");}
 public static void Send(Stream s,JObject v){var b=Encoding.UTF8.GetBytes(v.ToString(Newtonsoft.Json.Formatting.None));s.Write(BitConverter.GetBytes(b.Length),0,4);s.Write(b,0,b.Length);s.Flush();}
 public static JObject Read(Stream s,int limit=16777216){var r=new BinaryReader(s);int n=r.ReadInt32();if(n<=0||n>limit)throw new IOException("消息过大或无效");var b=r.ReadBytes(n);if(b.Length!=n)throw new EndOfStreamException();return JObject.Parse(Encoding.UTF8.GetString(b));}
}
sealed class Link:IDisposable{
 TcpClient c=new TcpClient();SslStream s;
 public Link(string host,int port,string pin,string pwd){
 try{c.ReceiveTimeout=30000;c.SendTimeout=15000;
 var result=c.BeginConnect(host,port,null,null);if(!result.AsyncWaitHandle.WaitOne(6000))throw new IOException("连接超时");c.EndConnect(result);
 s=new SslStream(c.GetStream(),false,(src,cert,chain,err)=>cert!=null&&Wire.Pin(cert)==pin.Trim().ToUpperInvariant());
 s.AuthenticateAsClient("GM60",null,SslProtocols.Tls12,false);
 Wire.Send(s,new JObject{{"password",pwd}});
 if((bool?)Wire.Read(s)["ok"]!=true)throw new UnauthorizedAccessException("管理员密码不正确");}
 catch{Dispose();throw;}}
 public JObject Call(string path,JObject b){lock(this){Wire.Send(s,new JObject{{"path",path},{"body",b}});return Wire.Read(s);}}
 public void Dispose(){c.Close();}
}
