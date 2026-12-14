using System;
using System.IO;
using System.Linq;
using Newtonsoft.Json.Linq;
using Microsoft.Data.Sqlite;
using A4GmTool.Core.Services;
partial class Codes {
 public GmEnv Env;
 public JObject Campaign(JObject b){
 string op=(string)b["op"],code=((string)b["code"]??"").Trim().ToUpperInvariant();
 using(var c=new SqliteConnection(new SqliteConnectionStringBuilder{DataSource=cfg.DbPath,Mode=SqliteOpenMode.ReadWrite,Pooling=false}.ToString())){
 c.Open();using(var tx=c.BeginTransaction())using(var q=c.CreateCommand()){
 q.Transaction=tx;
 void SQL(string sql,params object[] a){q.CommandText=sql;q.Parameters.Clear();for(int i=0;i<a.Length;i++)q.Parameters.AddWithValue("@p"+i,a[i]);}
 SQL("CREATE TABLE IF NOT EXISTS xr_campaign(code TEXT PRIMARY KEY,batch TEXT,rule TEXT,expiry INTEGER,status TEXT DEFAULT '未使用',target INTEGER DEFAULT 0,owner INTEGER,day TEXT,stamp INTEGER DEFAULT 0);CREATE INDEX IF NOT EXISTS xr_limits ON xr_campaign(batch,day,owner)");q.ExecuteNonQuery();
 long now=DateTimeOffset.UtcNow.ToUnixTimeSeconds();var generated=new JArray();
 if(op=="generate"){
 int n=Num(b,"n",1000),days=Num(b,"days",3650),limit=Num(b,"limit",10000);
 int gold=(int?)b["gold"]??0,points=(int?)b["points"]??0;
 var items=(JArray)b["items"];if(items.Count>20||gold<0||points<0||gold>1000000000||points>1000000000||items.Count+gold+points==0)throw new Exception("请配置有效奖励，最多 20 种物品");
 foreach(JObject x in items){var id=Num(x,"id",int.MaxValue);int qty=Num(x,"qty",9999);var item=Env.Catalog.Item(id);if(item==null||Env.Scripts.Get(id)?.IsAvatarItem==true)throw new Exception("物品不存在、目录未就绪或为时装："+id);x["name"]=item.Name;}
 var batch=Guid.NewGuid().ToString("N");string rule=b.ToString(Newtonsoft.Json.Formatting.None);
 for(int i=0;i<n;i++){var k="X"+NewCode().Substring(1);SQL("INSERT INTO xr_campaign(code,batch,rule,expiry) VALUES(@p0,@p1,@p2,@p3)",k,batch,rule,now+86400L*days);q.ExecuteNonQuery();generated.Add(k);}
 }else if(op=="claim"||op=="revoke"){
 SQL("SELECT rule,batch FROM xr_campaign WHERE code=@p0 AND status='未使用' AND expiry>@p1",code,now);
 JObject rule;string batch;using(var r=q.ExecuteReader()){if(!r.Read())throw new Exception("兑换码无效、已使用或过期");rule=JObject.Parse(r.GetString(0));batch=r.GetString(1);}
 if(op=="revoke"){SQL("UPDATE xr_campaign SET status='已作废' WHERE code=@p0",code);q.ExecuteNonQuery();}
 else{
 int ch=Num(b,"target",int.MaxValue);
 SQL("SELECT m_id FROM charac_info WHERE charac_no=@p0 AND delete_flag=0",ch);var mid=q.ExecuteScalar()??throw new Exception("找不到目标角色");
 long owner=(string)rule["scope"]=="account"?Convert.ToInt64(mid):ch;string day=DateTime.Now.ToString("yyyyMMdd");
 SQL("SELECT COUNT(*) FROM xr_campaign WHERE batch=@p0 AND owner=@p1 AND day=@p2",batch,owner,day);
 if(Convert.ToInt32(q.ExecuteScalar())>=(int)rule["limit"])throw new Exception("本批次今日兑换已达上限");
 int points=(int)rule["points"],gold=(int)rule["gold"];
 if(points>0){if(Env.ServerUp)throw new Exception("含点券的奖励请停服后兑换，未扣码");SQL("UPDATE member_info SET cera=coalesce(cera,0)+@p0 WHERE m_id=@p1 AND coalesce(cera,0)<=2147483647-@p0",points,mid);if(q.ExecuteNonQuery()!=1)throw new Exception("点券写入失败");}
 void Mail(int id,int qty,int money){SQL("INSERT INTO postal(occ_time,send_charac_no,send_charac_name,receive_charac_no,item_id,add_info,endurance,upgrade,amplify_option,amplify_value,gold,delete_flag,avata_flag,unlimit_flag,seal_flag,creature_flag,type) VALUES(datetime('now','localtime'),0,'GM',@p0,@p1,@p2,@p3,0,0,0,@p4,0,0,1,0,0,0)",ch,id,qty,id==0?0:Env.Scripts.Get(id)?.Durability??0,money);q.ExecuteNonQuery();}
 foreach(JObject x in rule["items"]){int id=(int)x["id"];if(Env.Catalog.Item(id)==null)throw new Exception("物品已失效");Mail(id,(int)x["qty"],0);}
 if(gold>0)Mail(0,0,gold);
 SQL("UPDATE xr_campaign SET status='已兑换',target=@p0,owner=@p1,day=@p2,stamp=@p3 WHERE code=@p4",ch,owner,day,now,code);q.ExecuteNonQuery();
 }}else if(op!="list")throw new Exception("操作无效");
 SQL("SELECT code,rule,expiry,status,target,stamp FROM xr_campaign ORDER BY rowid DESC LIMIT 1000");var rows=new JArray();
 using(var r=q.ExecuteReader()){while(r.Read()){var a=JObject.Parse(r.GetString(1));a["code"]=r.GetString(0);a["expires"]=r.GetInt64(2);a["status"]=r.GetString(3)=="未使用"&&r.GetInt64(2)<=now?"已过期":r.GetString(3);a["target"]=r.GetInt32(4);a["time"]=r.GetInt64(5);rows.Add(a);}}
 tx.Commit();return new JObject{{"ok",true},{"rows",rows},{"generated",generated}};
 }}}
}
