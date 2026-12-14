using System;
using System.IO;
using Microsoft.Data.Sqlite;
using Newtonsoft.Json.Linq;

static class AccountRoutes {
    public static JObject Call(ConsoleConfig cfg, Codes codes, string path, JObject body) {
        switch(path) {
            case "/api/status":
                return new JObject { ["ok"]=true, ["accountsOnly"]=true, ["dbReady"]=true,
                    ["dbName"]=Path.GetFileName(cfg.DbPath), ["catalogReady"]=false, ["gamePort"]=cfg.GamePort };
            case "/api/log": return new JObject { ["log"]=new JArray("账号版：仅支持账号、角色查询与邀请码管理") };
            case "/api/codes":
                if ((string)body["kind"]=="reg") return codes.Exec(body);
                break;
            case "/api/characters": return Characters(cfg,null);
            case "/api/character":
                int id=(int?)body["characNo"]??0;
                if(id>0) return Characters(cfg,id);
                break;
        }
        return new JObject { ["ok"]=false, ["error"]="账号版不支持此操作，请使用完整版桥接" };
    }

    static JObject Characters(ConsoleConfig cfg,int? id) {
        var rows=new JArray();
        using(var db=new SqliteConnection(new SqliteConnectionStringBuilder {
            DataSource=cfg.DbPath,Mode=SqliteOpenMode.ReadOnly,Pooling=false
        }.ToString())) {
            db.Open();
            using(var cmd=db.CreateCommand()) {
                cmd.CommandText=@"SELECT c.charac_no,c.m_id,c.charac_name,c.job,c.lev,c.grow_type,
                    COALESCE(i.money,0),COALESCE(m.cera,0),m.user_id
                    FROM charac_info c JOIN member_info m ON m.m_id=c.m_id
                    LEFT JOIN inventory i ON i.charac_no=c.charac_no
                    WHERE c.delete_flag=0 AND ($id IS NULL OR c.charac_no=$id) ORDER BY c.charac_no";
                cmd.Parameters.AddWithValue("$id",(object)id??DBNull.Value);
                using(var r=cmd.ExecuteReader()) {
                    while(r.Read()) {
                        var row=new JObject { ["characNo"]=r.GetInt64(0),["mId"]=r.GetInt64(1),
                            ["name"]=r.GetString(2),["job"]=r.GetInt32(3),["lev"]=r.GetInt32(4),
                            ["growType"]=r.GetInt32(5),["money"]=r.GetInt64(6),["cera"]=r.GetInt64(7),
                            ["account"]=Convert.ToString(r.GetValue(8)) };
                        if(id.HasValue)return row;
                        rows.Add(row);
                    }
                }
            }
        }
        if(id.HasValue)throw new ArgumentException("角色不存在");
        return new JObject { ["ok"]=true, ["characters"]=rows };
    }
}
