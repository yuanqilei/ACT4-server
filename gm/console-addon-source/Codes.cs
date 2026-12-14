using System;
using System.IO;
using System.Linq;
using System.Security.Cryptography;
#if !GM_BRIDGE
using A4ServerConsole.Models;
using A4ServerConsole.Services.Gateway;
#endif
using Microsoft.Data.Sqlite;
using Newtonsoft.Json.Linq;
partial class Codes {
 readonly ConsoleConfig cfg;
 readonly Func<int,int,int,JObject> give;
 public Codes(ConsoleConfig config,Func<int,int,int,JObject> send){cfg=config;give=send;}
 static int Num(JObject b,string key,int max){int n=(int?)b[key]??0;if(n<=0||n>max)throw new Exception("无效数值："+key);return n;}
 static string NewCode(){var bytes=new byte[15];using(var rng=RandomNumberGenerator.Create())rng.GetBytes(bytes);return "G"+new string(bytes.Select(x=>"ABCDEFGHJKLMNPQRSTUVWXYZ23456789"[x&31]).ToArray());}
 public JObject Exec(JObject b){
 var op=(string)b["op"];var code=((string)b["code"]??"").Trim().ToUpperInvariant();var ret=new JObject{{"ok",true}};
 if((string)b["kind"]=="reg"){
#if GM_BRIDGE
 return Registration(b,op,code);
#else
 using(var db=new GatewayDatabase()){
 string err;if(!db.Open(cfg.DbPath,cfg.GatewayDbPath,out err))throw new Exception(err);
 switch(op){
 case "generate":ret["generated"]=JArray.FromObject(db.GenerateCdkeys(Num(b,"n",1000),"XR"));break;
 case "toggle":db.SetCdkRequired((bool)b["enabled"]);break;
 case "revoke":if(!db.ListCdkeys(1000).Any(x=>x.Code==code&&x.Kind=="register"&&String.IsNullOrEmpty(x.UsedBy)&&x.UsedAt==0))throw new Exception("该码已使用或不存在");db.DeleteCdkey(code);break;
 case "list":break;default:throw new Exception("操作无效");}
 ret["enabled"]=db.IsCdkRequired();ret["rows"]=JArray.FromObject(db.ListCdkeys(1000).Where(r=>r.Kind=="register").Select(r=>new{code=r.Code,status=String.IsNullOrEmpty(r.UsedBy)?"未使用":"已注册",target=r.UsedBy,time=r.UsedAt}));return ret;}
#endif
 }
 if((string)b["kind"]!="gift")throw new Exception("类型无效");
 using(var c=new SqliteConnection(new SqliteConnectionStringBuilder{DataSource=Path.Combine(Path.GetDirectoryName(cfg.GatewayDbPath),"gm60-rewards.db"),Pooling=false}.ToString())){
 c.Open();
 using(var q=c.CreateCommand()){
 q.CommandText="CREATE TABLE IF NOT EXISTS gift(code TEXT PRIMARY KEY,item INTEGER,qty INTEGER,expires INTEGER,state TEXT DEFAULT '未使用',target INTEGER DEFAULT 0,stamp INTEGER DEFAULT 0)";q.ExecuteNonQuery();
 long now=DateTimeOffset.UtcNow.ToUnixTimeSeconds();
 if(op=="generate"){
 int n=Num(b,"n",1000),item=Num(b,"item",int.MaxValue),qty=Num(b,"qty",9999),days=Num(b,"days",3650);
 var arr=new JArray();using(var tx=c.BeginTransaction()){
 q.Transaction=tx;q.CommandText="INSERT INTO gift(code,item,qty,expires) VALUES($k,$i,$q,$t)";
 q.Parameters.AddWithValue("$i",item);q.Parameters.AddWithValue("$q",qty);q.Parameters.AddWithValue("$t",now+days*86400L);
 var k=q.Parameters.AddWithValue("$k","");for(int i=0;i<n;i++){string x=NewCode();k.Value=x;q.ExecuteNonQuery();arr.Add(x);}tx.Commit();}
 q.Transaction=null;ret["generated"]=arr;
 }else if(op=="claim"||op=="revoke"){
 bool send=op=="claim";int target=send?Num(b,"target",int.MaxValue):0;
 q.CommandText="UPDATE gift SET state=$s,target=$id,stamp=$t WHERE code=$k AND state='未使用' AND expires>$t";
 q.Parameters.AddWithValue("$k",code);q.Parameters.AddWithValue("$t",now);q.Parameters.AddWithValue("$s",send?"待核对":"已作废");q.Parameters.AddWithValue("$id",target);
 if(q.ExecuteNonQuery()!=1)throw new Exception("无效、已使用或已过期，未重复发放");
 if(send){
 q.CommandText="SELECT item,qty FROM gift WHERE code=$k";int i,n;using(var row=q.ExecuteReader()){row.Read();i=row.GetInt32(0);n=row.GetInt32(1);}
 var response=give(target,i,n);
 if((bool?)response["ok"]!=true)throw new Exception("发放未确认，已锁定防重复，请核对："+(string)response["error"]);
 q.CommandText="UPDATE gift SET state='已兑换' WHERE code=$k";q.ExecuteNonQuery();}}
 else if(op!="list")throw new Exception("操作无效");
 q.Parameters.Clear();q.CommandText="SELECT code,item,qty,expires,state,target,stamp FROM gift ORDER BY rowid DESC LIMIT 1000";
 var rows=new JArray();using(var row=q.ExecuteReader()){while(row.Read())rows.Add(new JObject{{"code",row.GetString(0)},{"item",row.GetInt32(1)},{"qty",row.GetInt32(2)},{"expires",row.GetInt64(3)},{"status",row.GetString(4)=="未使用"&&row.GetInt64(3)<=now?"已过期":row.GetString(4)},{"target",row.GetInt32(5)},{"time",row.GetInt64(6)}});}
 ret["rows"]=rows;return ret;}}
 }
}
