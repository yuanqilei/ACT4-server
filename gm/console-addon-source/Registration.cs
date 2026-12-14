using System;
using System.Security.Cryptography;
using Microsoft.Data.Sqlite;
using Newtonsoft.Json.Linq;

partial class Codes {
    JObject Registration(JObject body, string op, string code) {
        var connection = new SqliteConnectionStringBuilder {
            DataSource=cfg.GatewayDbPath, Mode=SqliteOpenMode.ReadWrite, Pooling=false
        };
        using(var db = new SqliteConnection(connection.ToString())) {
            db.Open();
            using(var tx=db.BeginTransaction())
            using(var cmd=db.CreateCommand()) {
                cmd.Transaction=tx;
                var result=new JObject { ["ok"]=true };
                switch(op) {
                    case "generate":
                        int n=Num(body,"n",1000);
                        var generated=new JArray();
                        cmd.CommandText="INSERT INTO cdkey(code,kind,created_at) VALUES($code,'register',unixepoch())";
                        var param=cmd.Parameters.Add("$code",SqliteType.Text);
                        using(var rng=RandomNumberGenerator.Create()) {
                            var bytes=new byte[10];
                            for(int i=0;i<n;i++) {
                                rng.GetBytes(bytes);
                                string value="XR-"+BitConverter.ToString(bytes).Replace("-","");
                                param.Value=value;
                                cmd.ExecuteNonQuery();
                                generated.Add(value);
                            }
                        }
                        result["generated"]=generated;
                        break;
                    case "toggle":
                        if(body["enabled"]?.Type!=JTokenType.Boolean) throw new ArgumentException("请选择注册开关状态");
                        cmd.CommandText="INSERT OR REPLACE INTO config(key,value) VALUES('cdk_required',$v)";
                        cmd.Parameters.AddWithValue("$v",(bool)body["enabled"]?"1":"0");
                        cmd.ExecuteNonQuery();
                        break;
                    case "revoke":
                        cmd.CommandText="DELETE FROM cdkey WHERE code=$code AND kind='register' AND used_at=0 AND used_by=''";
                        cmd.Parameters.AddWithValue("$code",code);
                        if(cmd.ExecuteNonQuery()!=1) throw new InvalidOperationException("该码已使用或不存在");
                        break;
                    case "list": break;
                    default: throw new ArgumentException("操作无效");
                }
                cmd.Parameters.Clear();
                cmd.CommandText="SELECT value FROM config WHERE key='cdk_required'";
                result["enabled"]=Convert.ToString(cmd.ExecuteScalar())!="0";
                cmd.CommandText="SELECT code,used_by,used_at FROM cdkey WHERE kind='register' ORDER BY created_at DESC,rowid DESC LIMIT 1000";
                var rows=new JArray();
                using(var r=cmd.ExecuteReader()) {
                    while(r.Read()) {
                        var user=r.GetString(1);
                        var used=r.GetInt64(2);
                        rows.Add(new JObject {
                            ["code"]=r.GetString(0), ["target"]=user, ["time"]=used,
                            ["status"]=user.Length==0 && used==0 ? "未使用" : "已注册"
                        });
                    }
                }
                tx.Commit();
                result["rows"]=rows;
                return result;
            }
        }
    }
}
