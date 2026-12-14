package com.dylan.net;

import com.dylan.account.AccountService;
import com.dylan.store.GameStore;
import java.net.Socket;
import java.nio.file.Files;
import java.util.UUID;
import java.util.regex.Pattern;
import static java.nio.charset.StandardCharsets.UTF_8;

public class LocalGatewaySmoke {
    static String call(int port, String body) throws Exception {
        try (var client = new Socket("127.0.0.1", port)) {
            client.setSoTimeout(5000);
            var out = client.getOutputStream();
            out.write("<hz>".getBytes(UTF_8));
            out.write((body + "</hz>").getBytes(UTF_8));
            return new String(client.getInputStream().readAllBytes(), UTF_8);
        }
    }

    public static void main(String[] args) throws Exception {
        System.setProperty("s1a5.loginMode","token");
        var tmp = Files.createTempDirectory(java.nio.file.Path.of("."),"gateway-test-");
        try (var db = GameStore.open("jdbc:sqlite:" + tmp.resolve("test.db"));
             var gw = new LocalGateway(0)) {
            String password = UUID.randomUUID().toString();
            db.account().createAccount("demo", password);
            var data = new GatewayData("jdbc:sqlite:" + tmp.resolve("test.db"));
            gw.start(db,data);
            String login = "<c>login</c><u>demo</u><p>";
            if (!call(gw.port(),login + "invalid</p>").contains("\"code\":1")) throw new AssertionError();
            if (call(gw.port(),"<c>reg</c>").contains("\"code\":0")) throw new AssertionError();
            String reply = call(gw.port(), login + password + "</p>");
            var token = Pattern.compile("\"token\":\"([0-9a-f]{32})\"").matcher(reply);
            if (!token.find() || !reply.contains("\"port\":\"7001\"")) throw new AssertionError();
            var auth = new AccountService(db);
            if (auth.authenticateFromGame("demo",password,false).ok()
                || auth.authenticateFromGame("other",token.group(1),false).ok()
                || !auth.authenticateFromGame("demo",token.group(1),false).ok())
                throw new AssertionError();
            String code=data.invite();
            String reg="<c>reg</c><u>fresh</u><p>"+password+"</p><k>"+code+"</k>";
            if (!call(gw.port(),reg).contains("\"code\":0")
                || call(gw.port(),reg.replace("fresh","fresh2")).contains("\"code\":0")
                || !auth.loginExisting("fresh",password).ok()) throw new AssertionError("register");
            String next=UUID.randomUUID().toString();
            String reset="<c>reSetPassword</c><u>demo</u><p>"+password+"</p><n>"+next+"</n>";
            if (call(gw.port(),reset.replace(password,"bad")).contains("\"code\":0")
                || !call(gw.port(),reset).contains("\"code\":0") || auth.loginExisting("demo",password).ok()
                || !auth.loginExisting("demo",next).ok() || auth.authenticateFromGame("demo",token.group(1),false).ok())
                throw new AssertionError("reset");
            if (!Files.exists(data.backup().resolve("COMPLETE"))) throw new AssertionError("backup");
            System.out.println("PASS login, invite, reuse denied, reset, token revocation and backup");
        }
    }
}
