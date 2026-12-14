package com.dylan.net;

import com.dylan.game.MailService;
import com.dylan.pvf.GameScripts;
import com.dylan.store.GameStore;
import com.google.gson.*;
import java.sql.*;
import java.util.*;

final class NativeGmApi {
    private final GameStore store;
    private final GameScripts scripts;
    private final GatewayData data;
    private final NativeGmInventory inventory;
    private final NativeGmCharacter characterAdmin;
    private final NativeGmSkill skillAdmin;
    private final NativeGmQuest questAdmin;
    private final NativeGmCodes codeAdmin;
    private final NativeGmGmList gmList;
    private final NativeGmIcons icons;

    /** 业务校验失败：消息可以直接回给 GM 客户端。 */
    static final class Reject extends RuntimeException {
        Reject(String message) {
            super(message);
        }
    }

    NativeGmApi(GameStore store, GameScripts scripts, GatewayData data) {
        this.store=store;
        this.scripts=scripts;
        this.data=data;
        this.inventory=new NativeGmInventory(store,scripts,data);
        this.characterAdmin=new NativeGmCharacter(store,scripts,data);
        this.skillAdmin=new NativeGmSkill(store,scripts,data);
        this.questAdmin=new NativeGmQuest(store,scripts,data);
        this.codeAdmin=new NativeGmCodes(store,scripts,data);
        this.gmList=new NativeGmGmList(store,data);
        this.icons=new NativeGmIcons(scripts,data);
    }

    static int number(JsonObject body,String key,int max) {
        int value;
        try {
            value=body.get(key).getAsBigDecimal().intValueExact();
        } catch (RuntimeException e) {
            throw new Reject("参数 "+key+" 不是有效整数");
        }
        if(value<1 || value>max) throw new Reject("参数 "+key+" 超出允许范围");
        return value;
    }

    private static boolean kind(JsonObject body,String value) {
        return body.has("kind") && !body.get("kind").isJsonNull()
                && value.equals(body.get("kind").getAsString());
    }

    synchronized Object call(String path, JsonObject body) throws SQLException {
        return switch(path) {
            case "/api/csrf" -> Map.of("authenticated",true,"csrfToken","desktop");
            case "/api/status" -> Map.of("ok",true,"dbReady",true,"accountsOnly",true,
                    "nativeGm",true,"serverUp",true,"gamePort",ServerConfig.PORT,
                    "autoDetect",true,"inGameCount",com.dylan.game.SessionRegistry.playing().size(),
                    "nativePages",List.of("inventory","character","skills","quest","gift","gmlist"));
            case "/api/log" -> Map.of("log",List.of());
            case "/api/accounts" -> Map.of("ok",true,"rows",query(
                    "SELECT m_id AS id,user_id AS user,cera AS points FROM member_info ORDER BY m_id DESC LIMIT 1000",0));
            case "/api/characters" -> Map.of("ok",true,"characters",roles(0));
            case "/api/character" -> characterAdmin.detail(body);
            case "/api/character/level" -> characterAdmin.level(body);
            case "/api/character/sp" -> characterAdmin.sp(body);
            case "/api/character/money" -> characterAdmin.money(body);
            case "/api/character/cera" -> characterAdmin.cera(body);
            case "/api/character/winpoint" -> characterAdmin.winPoint(body);
            case "/api/character/fatigue" -> characterAdmin.fatigue(body);
            case "/api/character/class" -> characterAdmin.characterClass(body);
            case "/api/skills" -> skillAdmin.skills(body);
            case "/api/skills/set" -> skillAdmin.set(body);
            case "/api/quests" -> questAdmin.quests(body);
            case "/api/quests/ready" -> questAdmin.ready(body);
            case "/api/quests/clear" -> questAdmin.clear(body);
            case "/api/quests/force" -> questAdmin.force(body);
            case "/api/quests/materials" -> questAdmin.materials(body);
            case "/api/gmlist" -> gmList.list(body);
            case "/api/gmlist/add" -> gmList.add(body);
            case "/api/gmlist/remove" -> gmList.remove(body);
            case "/api/icon" -> icons.itemIcon(body);
            case "/api/skill-icon" -> icons.skillIcon(body);
            case "/api/codes" -> kind(body,"gift") ? codeAdmin.gift(body) : registrations(body);
            case "/api/campaign" -> codeAdmin.campaign(body);
            case "/api/inventory" -> inventory.inventory(body);
            case "/api/bag/send", "/api/give" -> inventory.add(body);
            case "/api/inventory/edit" -> inventory.edit(body);
            case "/api/native/item" -> {
                int id=number(body,"itemId",Integer.MAX_VALUE);
                var item=scripts.item(id).orElseThrow();
                yield Map.of("ok",true,"name",scripts.itemName(item.id()));
            }
            case "/api/mail/send" -> mail(body);
            default -> Map.of("ok",false,"error","原生 GM 暂不支持此操作");
        };
    }

    private List<Map<String,Object>> query(String sql,int id) throws SQLException {
        var rows=new ArrayList<Map<String,Object>>();
        try(var c=data.open(); var q=c.prepareStatement(sql)) {
            if(id!=0) q.setInt(1,id);
            try(var r=q.executeQuery()) {
                var meta=r.getMetaData();
                while(r.next()) {
                    var row=new LinkedHashMap<String,Object>();
                    for(int k=1;k<=meta.getColumnCount();k++) row.put(meta.getColumnLabel(k),r.getObject(k));
                    rows.add(row);
                }
            }
        }
        return rows;
    }

    private List<Map<String,Object>> roles(int id) throws SQLException {
        return query("""
            SELECT c.charac_no AS characNo,c.m_id AS mId,c.charac_name AS name,c.job,c.lev,
                   c.grow_type AS growType,coalesce(i.money,0) AS money,m.cera,m.user_id AS account
            FROM charac_info c JOIN member_info m ON m.m_id=c.m_id
            LEFT JOIN inventory i ON i.charac_no=c.charac_no WHERE c.delete_flag=0
            """ + (id==0 ? " ORDER BY c.charac_no" : " AND c.charac_no=?"),id);
    }

    private Object registrations(JsonObject b) throws SQLException {
        if(!"reg".equals(b.get("kind").getAsString())) throw new IllegalArgumentException();
        var generated=new ArrayList<String>();
        boolean enabled;
        try(var c=data.open(); var s=c.createStatement()) {
            c.setAutoCommit(false);
            try {
                switch(b.get("op").getAsString()) {
                    case "list" -> {}
                    case "generate" -> {
                        int n=number(b,"n",1000);
                        try(var add=c.prepareStatement("INSERT INTO gw.cdkey(code,created_at) VALUES(?,unixepoch())")) {
                            for(int i=0;i<n;i++) {
                                String code="XR-"+UUID.randomUUID().toString().replace("-","").substring(0,20).toUpperCase(Locale.ROOT);
                                add.setString(1,code);
                                add.executeUpdate();
                                generated.add(code);
                            }
                        }
                    }
                    case "toggle" -> {
                        if(!b.getAsJsonPrimitive("enabled").isBoolean()) throw new IllegalArgumentException();
                        try(var q=c.prepareStatement("INSERT OR REPLACE INTO gw.config(key,value) VALUES('cdk_required',?)")) {
                            q.setString(1,b.get("enabled").getAsBoolean()?"1":"0");
                            q.executeUpdate();
                        }
                    }
                    case "revoke" -> {
                        try(var q=c.prepareStatement("DELETE FROM gw.cdkey WHERE code=? AND used_by='' AND used_at=0 AND kind='register'")) {
                            q.setString(1,b.get("code").getAsString());
                            if(q.executeUpdate()!=1) throw new IllegalArgumentException();
                        }
                    }
                    default -> throw new IllegalArgumentException();
                }
                try(var r=s.executeQuery("SELECT value FROM gw.config WHERE key='cdk_required'")) {
                    enabled=!r.next() || !"0".equals(r.getString(1));
                }
                c.commit();
            } catch(SQLException | RuntimeException ex) { c.rollback(); throw ex; }
        }
        return Map.of("ok",true,"generated",generated,"enabled",enabled,"rows",query("""
            SELECT code,used_by AS target,used_at AS time,
            CASE WHEN used_at=0 AND used_by='' THEN '未使用' ELSE '已注册' END AS status
            FROM gw.cdkey WHERE kind='register' ORDER BY created_at DESC,rowid DESC LIMIT 1000
            """,0));
    }

    private Object mail(JsonObject b) throws SQLException {
        int id=number(b,"characNo",Integer.MAX_VALUE);
        int item=number(b,"itemId",Integer.MAX_VALUE);
        int count=number(b,"count",9999);
        if(scripts==null || roles(id).isEmpty()) throw new IllegalArgumentException();
        var script=scripts.item(item).orElseThrow();
        if(!script.isStackableItem() || script.isUnlimitedWaste() || script.isAvatar() || script.isCreature()
                || count>Math.max(1,script.stackLimit())) {
            return Map.of("ok",false,"error","仅支持普通堆叠物品，数量不得超过单组上限");
        }
        long postal=MailService.deliver(store,id,"GM",item,count,0,false);
        if(postal<=0) throw new IllegalStateException();
        return Map.of("ok",true,"postalId",postal,"message","邮件已写入");
    }
}
