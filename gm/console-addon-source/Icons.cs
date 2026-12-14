using System;
using System.IO;
using System.IO.Compression;
using System.Text;
using System.Drawing;
using System.Drawing.Imaging;
using System.Runtime.InteropServices;
using System.Collections.Generic;
class Icons{
 readonly Dictionary<string,ArraySegment<byte>> entries=new Dictionary<string,ArraySegment<byte>>(StringComparer.OrdinalIgnoreCase);
 readonly Dictionary<string,string> cache=new Dictionary<string,string>();
 public bool Ready=>entries.Count>0;
 public Icons(string path){
 if(!Directory.Exists(path))return;
 foreach(string f in Directory.GetFiles(path,"sprite_item*.NPK")){
 if(new FileInfo(f).Length>67108864)continue;
 var b=File.ReadAllBytes(f);
 if(b.Length<20||Encoding.ASCII.GetString(b,0,15)!="NeoplePack_Bill")continue;
 int count=BitConverter.ToInt32(b,16);if(count<1||count>(b.Length-20)/264)continue;
 for(int i=0;i<count;i++){
 int p=20+i*264,start=BitConverter.ToInt32(b,p),len=BitConverter.ToInt32(b,p+4);
 if(start<20||len<32||start>b.Length-len)continue;
 string name=Encoding.ASCII.GetString(b,p+8,256).Split('\0')[0].Replace('\\','/');
 if(name.StartsWith("sprite/",StringComparison.OrdinalIgnoreCase))name=name.Substring(7);
 entries[name]=new ArraySegment<byte>(b,start,len);
 }}}
 public string Render(string path,int frame){
 try{if(String.IsNullOrEmpty(path))return null;path=path.Replace('\\','/').TrimStart('/');if(path.StartsWith("sprite/",StringComparison.OrdinalIgnoreCase))path=path.Substring(7);
 string key=path+"#"+frame;if(cache.TryGetValue(key,out string hit))return hit;
 if(!entries.TryGetValue(path,out var a))return null;
 using(var ms=new MemoryStream(a.Array,a.Offset,a.Count,false))
 using(var r=new BinaryReader(ms)){
 if(Encoding.ASCII.GetString(r.ReadBytes(17))!="Neople Image File")return null;
 ms.Position=24;if(r.ReadInt32()!=1)return null;int count=r.ReadInt32();
 if(frame<0||frame>=count||count>100000)return null;
 var offsets=new List<long>();int links=0;
 for(int i=0;i<=frame;i++){
 offsets.Add(ms.Position);int fmt=r.ReadInt32();
 if(fmt==17){int link=r.ReadInt32();if(i==frame){if(link<0||link>=i||++links>16)return null;ms.Position=offsets[link];frame=link;i=link-1;}continue;}
 int enc=r.ReadInt32(),w=r.ReadInt32(),h=r.ReadInt32(),len=r.ReadInt32();ms.Position+=16;
 if(w<=0||w>1024||h<=0||h>1024||fmt<14||fmt>16)return null;
 int size=w*h*(fmt==16?4:2);if(enc==5)len=size;
 if(len<1||len>ms.Length-ms.Position)return null;
 if(i!=frame){ms.Position+=len;continue;}
 byte[] src=new byte[size];
 if(enc==5)src=r.ReadBytes(size);
 else if(enc==6&&len>6){ms.Position+=2;using(var z=new DeflateStream(ms,CompressionMode.Decompress,true)){int k=0;while(k<size){int n=z.Read(src,k,size-k);if(n<=0)return null;k+=n;}}}else return null;
 byte[] rgba=fmt==16?src:new byte[4*w*h];
 if(fmt!=16)for(int j=0;j<w*h;j++){int u=src[j*2]|(src[j*2+1]<<8);
 for(int c=0;c<3;c++)rgba[j*4+c]=(byte)(fmt==14?((u>>(c*4))&15)*17:((u>>(c*5))&31)*255/31);
 rgba[j*4+3]=(byte)(fmt==14?(u>>12)*17:(u>>15)*255);}
 using(var bmp=new Bitmap(w,h,PixelFormat.Format32bppArgb)){
 var data=bmp.LockBits(new Rectangle(0,0,w,h),ImageLockMode.WriteOnly,PixelFormat.Format32bppArgb);
 try{Marshal.Copy(rgba,0,data.Scan0,rgba.Length);}finally{bmp.UnlockBits(data);}
 using(var output=new MemoryStream()){bmp.Save(output,ImageFormat.Png);if(cache.Count>3000)cache.Clear();return cache[key]=Convert.ToBase64String(output.ToArray());}}
 }}}
 catch(Exception){return null;}return null;}
}
