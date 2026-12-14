package com.dylan.net;

import com.google.gson.*;
import java.io.*;
import java.net.*;
import java.nio.file.*;
import java.security.*;
import java.util.*;
import java.util.concurrent.*;
import javax.net.ssl.*;
import static java.nio.charset.StandardCharsets.UTF_8;

final class NativeGm implements AutoCloseable {
    private final NativeGmApi api;
    private final Set<Socket> clients=ConcurrentHashMap.newKeySet();
    private final Gson json=new Gson();
    private volatile SSLServerSocket server;

    NativeGm(NativeGmApi api) { this.api=api; }

    synchronized void start(String pass) throws Exception {
        if(server!=null || pass.isBlank() || pass.length()<8 || pass.length()>128)
            throw new IllegalArgumentException();
        Path tmp=Files.createTempDirectory(Files.createDirectories(Path.of("data","native")), "act4-gm-");
        Path file=tmp.resolve("identity.p12");
        String key=UUID.randomUUID().toString();
        KeyStore ks=KeyStore.getInstance("PKCS12");
        try {
            String tool=File.separatorChar=='\\'?"keytool.exe":"keytool";
            var pb=new ProcessBuilder(Path.of(System.getProperty("java.home"),"bin",tool).toString(),
                    "-genkeypair","-alias","gm","-keyalg","RSA","-keysize","2048","-validity","30",
                    "-dname","CN=GM60","-storetype","PKCS12","-keystore",file.toString(),"-storepass:env","ACT4_TEMP_KEY");
            pb.environment().remove("ACT4_LOGIN_STORE_PASS");
            pb.environment().put("ACT4_TEMP_KEY",key);
            var p=pb.redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD).start();
            if(!p.waitFor(20,TimeUnit.SECONDS)) { p.destroyForcibly().waitFor(); throw new IOException(); }
            if(p.exitValue()!=0) throw new IOException();
            try(var in=Files.newInputStream(file)) { ks.load(in,key.toCharArray()); }
        } finally { Files.deleteIfExists(file); Files.deleteIfExists(tmp); }
        var km=KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        km.init(ks,key.toCharArray());
        var ctx=SSLContext.getInstance("TLS");
        ctx.init(km.getKeyManagers(),null,null);
        byte[] digest=sha(pass.getBytes(UTF_8));
        String pin=HexFormat.of().withUpperCase().formatHex(sha(ks.getCertificate("gm").getEncoded()));
        var listener=(SSLServerSocket)ctx.getServerSocketFactory().createServerSocket(
                60760,6,InetAddress.getByName("127.0.0.1"));
        listener.setEnabledProtocols(new String[]{"TLSv1.2","TLSv1.3"});
        server=listener;
        Thread.ofVirtual().start(() -> {
            while(!listener.isClosed()) {
                try {
                    var peer=listener.accept();
                    synchronized(this) {
                        if(listener!=server || clients.size()>=6) { peer.close(); continue; }
                        clients.add(peer);
                    }
                    Thread.ofVirtual().start(() -> serve(peer,digest));
                } catch(IOException ex) { if(!listener.isClosed()) System.err.println("GM 连接失败"); }
            }
        });
        System.out.println("ACT4_GM_READY 127.0.0.1:60760 SHA256 "+pin);
    }

    private static byte[] sha(byte[] bytes) throws GeneralSecurityException {
        return MessageDigest.getInstance("SHA-256").digest(bytes);
    }

    private JsonObject read(DataInputStream in,int limit) throws IOException {
        int n=Integer.reverseBytes(in.readInt());
        if(n<=0 || n>limit) throw new IOException();
        byte[] buf=new byte[n];
        in.readFully(buf);
        return json.fromJson(new String(buf,UTF_8),JsonObject.class);
    }

    private void write(DataOutputStream out,Object value) throws IOException {
        byte[] b=json.toJson(value).getBytes(UTF_8);
        if(b.length>16777216) throw new IOException();
        out.writeInt(Integer.reverseBytes(b.length));
        out.write(b);
        out.flush();
    }

    private void serve(Socket peer,byte[] digest) {
        try(peer) {
            peer.setSoTimeout(8000);
            var in=new DataInputStream(peer.getInputStream());
            var out=new DataOutputStream(peer.getOutputStream());
            var password=read(in,2048).get("password").getAsString();
            if(!MessageDigest.isEqual(sha(password.getBytes(UTF_8)),digest)) {
                Thread.sleep(1500);
                write(out,Map.of("ok",false));
                return;
            }
            write(out,Map.of("ok",true));
            peer.setSoTimeout(1800000);
            while(!peer.isClosed()) {
                var request=read(in,65536);
                Object response;
                try {
                    response=api.call(request.get("path").getAsString(),request.getAsJsonObject("body"));
                } catch(NativeGmApi.Reject ex) {
                    response=Map.of("ok",false,"error",ex.getMessage()==null?"请求被拒绝":ex.getMessage());
                } catch(Exception ex) { response=Map.of("ok",false,"error","请核对输入、角色状态和数据库"); }
                write(out,response);
            }
        } catch(Exception ignored) {
            // Never echo credentials or request data.
        } finally { clients.remove(peer); }
    }

    public synchronized void close() {
        var old=server;
        server=null;
        if(old!=null) try { old.close(); } catch(IOException ignored) {}
        for(var client:clients) try { client.close(); } catch(IOException ignored) {}
    }
}
