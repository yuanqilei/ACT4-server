package com.dylan.net;

import java.io.*;
import java.net.*;
import java.nio.file.*;
import java.security.*;
import java.util.*;
import javax.net.ssl.*;

final class LoginTls {
    static LocalGateway open() throws Exception {
        if (!Boolean.getBoolean("act4.tls")) return null;
        String password = System.getenv("ACT4_LOGIN_STORE_PASS");
        if (password == null || password.isBlank()) throw new IOException("缺少 ACT4_LOGIN_STORE_PASS");
        char[] secret = password.toCharArray();
        KeyStore keys = KeyStore.getInstance("PKCS12");
        try (var in = Files.newInputStream(Path.of("login.p12"))) { keys.load(in, secret); }
        if (!keys.isKeyEntry("login") || keys.size()!=1) throw new IOException("login.p12 需且仅需 login 密钥");
        var certificate=(java.security.cert.X509Certificate)keys.getCertificate("login");
        certificate.checkValidity();
        var km=KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        km.init(keys,secret);
        Arrays.fill(secret,'\0');
        var context=SSLContext.getInstance("TLS");
        context.init(km.getKeyManagers(),null,null);
        var server=(SSLServerSocket)context.getServerSocketFactory().createServerSocket();
        try {
            server.setEnabledProtocols(new String[]{"TLSv1.3"});
            server.bind(new InetSocketAddress(InetAddress.getByName(System.getProperty("act4.bind","127.0.0.1")),18188),16);
            System.out.println("登录 TLS SHA256 "+HexFormat.of().withUpperCase().formatHex(
                    MessageDigest.getInstance("SHA-256").digest(certificate.getEncoded())));
            return new LocalGateway(server);
        } catch (Exception e) { server.close(); throw e; }
    }
}
