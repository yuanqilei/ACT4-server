package com.dylan.net;

import java.io.*;
import java.net.*;
import java.security.*;
import java.security.cert.*;
import java.util.HexFormat;
import javax.net.ssl.*;

/** A single launcher request and a single gateway reply per connection. */
public final class LoginClient {
    private static byte[] frame(InputStream in, int limit) throws IOException {
        var buffer=new ByteArrayOutputStream();
        int matched=0;
        String end="</hz>";
        while (buffer.size()<limit) {
            int b=in.read();
            if (b<0) throw new EOFException();
            buffer.write(b);
            matched = b==end.charAt(matched) ? matched+1 : (b=='<' ? 1 : 0);
            if (matched==end.length()) return buffer.toByteArray();
        }
        throw new IOException("消息过长");
    }

    public static void main(String[] args) throws Exception {
        if (args.length!=2 || !args[1].matches("[a-fA-F0-9]{64}"))
            throw new IllegalArgumentException("LoginClient <服务器地址> <登录证书SHA256>");
        byte[] pin=HexFormat.of().parseHex(args[1]);
        X509TrustManager trust=new X509TrustManager() {
            public X509Certificate[] getAcceptedIssuers(){return new X509Certificate[0];}
            public void checkClientTrusted(X509Certificate[] chain,String auth) throws CertificateException {
                throw new CertificateException();
            }
            public void checkServerTrusted(X509Certificate[] chain,String auth) throws CertificateException {
                chain[0].checkValidity();
                try {
                    if (!MessageDigest.isEqual(pin,MessageDigest.getInstance("SHA-256").digest(chain[0].getEncoded())))
                        throw new CertificateException("登录证书指纹不符");
                } catch(NoSuchAlgorithmException e) { throw new CertificateException(e); }
            }
        };
        var context=SSLContext.getInstance("TLSv1.3");
        context.init(null,new TrustManager[]{trust},null);
        try (var local = new ServerSocket(8188,8,InetAddress.getByName("127.0.0.1"))) {
            System.out.println("启动器本机入口 127.0.0.1:8188");
            while (true) {
                try (var peer=local.accept(); var tls=(SSLSocket)context.getSocketFactory().createSocket()) {
                    peer.setSoTimeout(3000);
                    var request=frame(new BufferedInputStream(peer.getInputStream()),2048);
                    tls.connect(new InetSocketAddress(args[0],18188),4000);
                    tls.setSoTimeout(6000);
                    tls.setEnabledProtocols(new String[]{"TLSv1.3"});
                    tls.startHandshake();
                    tls.getOutputStream().write(request);
                    peer.getOutputStream().write(frame(new BufferedInputStream(tls.getInputStream()),16384));
                } catch (IOException e) { System.err.println("登录连接失败："+e.getClass().getSimpleName()); }
            }
        }
    }
}
