package com.dylan.net;

import com.dylan.account.AccountService;
import com.dylan.store.GameStore;
import java.io.*;
import java.net.*;
import java.nio.ByteBuffer;
import java.security.SecureRandom;
import java.sql.SQLException;
import java.util.HexFormat;
import java.util.regex.Pattern;
import static java.nio.charset.StandardCharsets.UTF_8;

/** Desktop launcher protocol has no TLS. Never bind to a public interface. */
final class LocalGateway implements AutoCloseable {
    private static final Pattern LOGIN = Pattern.compile(
            "<hz><c>login</c><u>([a-zA-Z0-9_]{1,10})</u><p>([^<>]{1,256})</p></hz>");
    private static final String DENIED = "login|{\"code\":1,\"msg\":\"账号或密码错误，或账号不可用\"}";
    private final ServerSocket listener;
    private final SecureRandom random = new SecureRandom();
    private volatile Socket current;
    private Thread worker;

    LocalGateway(int port) throws IOException {
        listener = new ServerSocket(port, 8, InetAddress.getByName("127.0.0.1"));
    }

    int port() { return listener.getLocalPort(); }

    void start(GameStore store) {
        if (store == null) throw new IllegalStateException("登录网关需要数据库");
        var auth = new AccountService(store);
        worker = Thread.ofVirtual().start(() -> {
            while (!listener.isClosed()) {
                try (Socket peer = listener.accept()) {
                    current = peer;
                    if (listener.isClosed()) break;
                    String reply;
                    try {
                        reply = handle(read(peer), auth, store);
                    } catch (SQLException | RuntimeException e) {
                        System.err.println("本机网关处理失败：" + e.getClass().getSimpleName());
                        reply = "login|{\"code\":2,\"msg\":\"网关暂不可用\"}";
                    }
                    peer.getOutputStream().write(("<hz>" + reply + "</hz>").getBytes(UTF_8));
                } catch (IOException ignored) {
                    // Disconnected, timed out or malformed. Never log the request.
                } finally {
                    current = null;
                }
                try { Thread.sleep(200); }
                catch (InterruptedException ex) { break; }
            }
        });
        System.out.println("登录网关监听 127.0.0.1:" + port());
    }

    private String read(Socket socket) throws IOException {
        var in = new BufferedInputStream(socket.getInputStream());
        byte[] bytes = new byte[2048];
        long deadline = System.nanoTime() + 3_000_000_000L;
        for (int i = 0; i < bytes.length; i++) {
            long remaining = deadline - System.nanoTime();
            if (remaining <= 0) throw new SocketTimeoutException();
            socket.setSoTimeout((int)(remaining / 1_000_000L) + 1);
            int b = in.read();
            if (b < 0) throw new EOFException();
            bytes[i] = (byte)b;
            if (i >= 4 && b == 62 && bytes[i-1] == 122 && bytes[i-2] == 104
                    && bytes[i-3] == 47 && bytes[i-4] == 60)
                return UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes,0,i+1)).toString();
        }
        throw new IOException("请求过长");
    }

    private String handle(String request, AccountService auth, GameStore store) throws SQLException {
        if (request.equals("<hz><c>news</c></hz>")) return "news|{\"code\":0,\"msg\":\"\"}";
        var match = LOGIN.matcher(request);
        if (!match.matches()) return "error|{\"code\":1,\"msg\":\"仅支持已有账号登录，请检查输入\"}";
        var result = auth.loginExisting(match.group(1), match.group(2));
        if (!result.ok()) return DENIED;
        byte[] bytes = new byte[16];
        random.nextBytes(bytes);
        String token = HexFormat.of().formatHex(bytes);
        store.account().issueLocalToken(result.account(), token);
        return "login|{\"code\":0,\"msg\":\"登录成功\",\"token\":\"" + token
                + "\",\"host\":\"127.0.0.1\",\"port\":\"" + ServerConfig.ENTRANCE_PORT + "\"}";
    }

    public void close() throws IOException {
        listener.close();
        Socket peer = current;
        if (peer != null) peer.close();
        if (worker != null) worker.interrupt();
    }
}
