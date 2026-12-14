package com.dylan.net;

import java.awt.*;
import java.io.*;
import java.nio.file.*;
import java.util.List;
import javax.swing.*;
import static java.nio.charset.StandardCharsets.UTF_8;

public final class ServerConsole {
    private static final String READY = "ACT4_GAME_READY";
    private final JFrame window = new JFrame("ACT4 游戏服控制台 · 本机登录 · 管理");
    private final JTextArea logs = new JTextArea(26, 88);
    private final JButton start = new JButton("启动游戏服");
    private final JButton stop = new JButton("正常停服");
    private final JLabel state = new JLabel("未启动");

    private final JTextField address = new JTextField("127.0.0.1",15);
    private final JCheckBox remote = new JCheckBox("公网 TLS");
    private final JButton invite = new JButton("生成邀请码");
    private final JButton backup = new JButton("立即备份");
    private final JButton gm = new JButton("启动 GM 接口");
    private Process managed, bridge;
    private final JButton nativeBtn=new JButton("启动 Java GM");
    private boolean nativeOn;

    private void nativeClick() {
        if(nativeOn) { send("gm-close"); return; }
        if(bridge!=null && bridge.isAlive()) return;
        var field=new JPasswordField(22);
        if(JOptionPane.showConfirmDialog(window,field,"原生 GM 密码（8–128 位）",
                JOptionPane.OK_CANCEL_OPTION)!=JOptionPane.OK_OPTION) return;
        char[] pass=field.getPassword();
        try {
            if(pass.length<8 || pass.length>128 || new String(pass).isBlank()) {
                JOptionPane.showMessageDialog(window,"请输入 8–128 位非空密码"); return;
            }
            nativeBtn.setEnabled(false);
            gm.setEnabled(false);
            send("gm-open "+new String(pass));
        } finally { java.util.Arrays.fill(pass,'\0'); field.setText(""); }
    }

    private void send(String command) {
        try {
            var w = managed.outputWriter(UTF_8);
            w.write(command + "\n");
            w.flush();
        } catch (IOException ex) { logs.append(ex + "\n"); }
    }

    private void toggleGM() {
        if (bridge != null && bridge.isAlive()) {
            try { bridge.getOutputStream().close(); } catch (IOException ex) { logs.append(ex+"\n"); }
            return;
        }
        var pass = new JPasswordField(22);
        if (JOptionPane.showConfirmDialog(window, pass, "GM 管理密码（至少 8 位）",
                JOptionPane.OK_CANCEL_OPTION) != JOptionPane.OK_OPTION) return;
        char[] secret = pass.getPassword();
        try {
            if (secret.length < 8) throw new IOException("密码至少 8 位");
            Path exe = Path.of("gm-bridge","GMBridge.exe").toAbsolutePath();
            if (!Files.isRegularFile(exe)) throw new IOException("缺少 " + exe);
            ProcessBuilder process = new ProcessBuilder(exe.toString(),Path.of("").toAbsolutePath().toString());
            process.environment().remove("ACT4_LOGIN_STORE_PASS");
            Process p = process
                    .redirectErrorStream(true).start();
            bridge = p;
            gm.setText("关闭兼容桥接");
            Thread.ofVirtual().start(() -> {
                try (var in = p.inputReader(UTF_8)) {
                    String line;
                    while ((line=in.readLine())!=null) {
                        String msg=line;
                        SwingUtilities.invokeLater(() -> logs.append(msg+"\n"));
                    }
                } catch (IOException ignored) {}
                p.onExit().thenRun(() -> SwingUtilities.invokeLater(() -> {
                    if (bridge==p) { bridge=null; gm.setText("启动兼容桥接"); }
                    logs.append("GM 接口退出码 "+p.exitValue()+"\n");
                }));
            });
            var out = p.outputWriter(UTF_8);
            out.write(secret);
            out.newLine();
            out.flush();
        } catch (IOException ex) { JOptionPane.showMessageDialog(window,ex.getMessage()); }
        finally { java.util.Arrays.fill(secret,'\0'); pass.setText(""); }
    }

    private void show() {
        logs.setEditable(false);
        stop.setEnabled(false);
        JPanel bar = new JPanel();
        bar.add(start);
        bar.add(stop);
        bar.add(state);
        JPanel actions = new JPanel();
        actions.add(new JLabel("管理操作："));
        bar.add(new JLabel("下发 IPv4"));
        bar.add(address);
        bar.add(remote);
        for (var b : List.of(invite,backup,gm,nativeBtn)) { actions.add(b); b.setEnabled(false); }
        invite.addActionListener(e -> send("invite"));
        backup.addActionListener(e -> send("backup"));
        gm.setText("启动兼容桥接");
        nativeBtn.addActionListener(e -> nativeClick());
        gm.addActionListener(e -> toggleGM());
        JPanel controls = new JPanel(new GridLayout(2,1));
        controls.add(bar);
        controls.add(actions);
        window.add(controls, BorderLayout.NORTH);
        gm.setEnabled(Files.isRegularFile(Path.of("data","s1a5.db")) && Files.isRegularFile(Path.of("data","gateway.db")));
        window.add(new JScrollPane(logs));
        window.add(new JLabel("工作目录：" + Path.of("").toAbsolutePath()), BorderLayout.SOUTH);
        window.setDefaultCloseOperation(JFrame.EXIT_ON_CLOSE);
        start.addActionListener(e -> launch());
        window.pack();
        window.setLocationRelativeTo(null);
        window.setVisible(true);
    }

    private void launch() {
        try {
            if (!Files.isRegularFile(Path.of("client", "Script.pvf")))
                throw new IOException("请先准备 client/Script.pvf");
            Files.createDirectories(Path.of("data"));
            Files.createDirectories(Path.of("data", "native"));
            String host = address.getText().trim();
            if (!host.matches("[0-9]{1,3}(\\.[0-9]{1,3}){3}") ||
                    !java.net.InetAddress.getByName(host).getHostAddress().equals(host) || host.equals("0.0.0.0"))
                throw new IOException("请输入有效的游戏服务器 IPv4 地址");
            if (remote.isSelected() && (!Files.isRegularFile(Path.of("login.p12")) || System.getenv("ACT4_LOGIN_STORE_PASS")==null))
                throw new IOException("公网模式需 login.p12 及 ACT4_LOGIN_STORE_PASS，见 README");
            if (bridge != null && bridge.isAlive()) throw new IOException("请先关闭离线 GM 接口再启动游戏服");
            Process child = spawn(host,remote.isSelected());
            gm.setEnabled(false);
            remote.setEnabled(false);
            managed=child;
            address.setEnabled(false);
            start.setEnabled(false);
            window.setDefaultCloseOperation(JFrame.DO_NOTHING_ON_CLOSE);
            state.setText("启动中，PID " + child.pid());
            for (var old : stop.getActionListeners()) stop.removeActionListener(old);
            stop.addActionListener(e -> {
                try {
                    for (var b : List.of(invite,backup,gm,nativeBtn)) b.setEnabled(false);
                    if (bridge != null && bridge.isAlive()) toggleGM();
                    requestStop(child);
                    stop.setEnabled(false);
                    state.setText("等待停服");
                } catch (IOException ex) { logs.append(ex + "\n"); }
            });
            Thread.ofVirtual().start(() -> {
                try (var reader = child.inputReader(UTF_8)) {
                    String line;
                    while ((line = reader.readLine()) != null) {
                        String msg = line;
                        SwingUtilities.invokeLater(() -> {
                            if (READY.equals(msg) && child.isAlive()) {
                                state.setText("游戏服运行中，PID " + child.pid());
                                stop.setEnabled(true);
                                for (var b : List.of(invite,backup,gm,nativeBtn)) b.setEnabled(true);
                            }
                            if(msg.startsWith("ACT4_GM_")) {
                                nativeOn=msg.startsWith("ACT4_GM_READY");
                                nativeBtn.setText(nativeOn?"关闭 Java GM":"启动 Java GM");
                                nativeBtn.setEnabled(stop.isEnabled());
                                gm.setEnabled(!nativeOn && stop.isEnabled());
                            }
                            if (msg.startsWith("ACT4_INVITE:")) {
                                JOptionPane.showMessageDialog(window,new JTextField(msg.substring(12)),"一次性邀请码",JOptionPane.INFORMATION_MESSAGE);
                                return;
                            }
                            if (logs.getDocument().getLength() > 200000) logs.replaceRange("",0,50000);
                            logs.append(msg + "\n");
                            logs.setCaretPosition(logs.getDocument().getLength());
                        });
                    }
                } catch (IOException ex) { SwingUtilities.invokeLater(() -> logs.append(ex + "\n")); }
                child.onExit().thenRun(() -> SwingUtilities.invokeLater(() -> {
                    stop.setEnabled(false);
                    if (bridge!=null && bridge.isAlive()) toggleGM();
                    for (var b : List.of(invite,backup,gm,nativeBtn)) b.setEnabled(false);
                    gm.setEnabled(Files.isRegularFile(Path.of("data","s1a5.db")) && Files.isRegularFile(Path.of("data","gateway.db")));
                    nativeOn=false;
                    nativeBtn.setText("启动 Java GM");
                    address.setEnabled(true);
                    remote.setEnabled(true);
                    start.setEnabled(true);
                    state.setText("进程已退出，退出码 " + child.exitValue());
                    window.setDefaultCloseOperation(JFrame.EXIT_ON_CLOSE);
                }));
            });
        } catch (IOException ex) { JOptionPane.showMessageDialog(window, ex.getMessage()); }
    }

    private static Process spawn(String host, boolean remote) throws IOException {
        var cmd = new java.util.ArrayList<>(List.of(
            ProcessHandle.current().info().command().orElseThrow(),
            "-Dorg.sqlite.tmpdir=data/native", "-Dstdout.encoding=UTF-8", "-Dstderr.encoding=UTF-8",
            "-Ds1a5.peer.host="+host, "-Ds1a5.entrance.host="+host,
            "-Ds1a5.loginMode=token", "-Ds1a5.loginPasswordFallback=0",
            "-Ds1a5.dbAutoCreateAccount=0", "-Ds1a5.a4.channels=1:7002,6:7003,51:7004"));
        if (remote) cmd.addAll(List.of("-Dact4.tls=true","-Dact4.bind=0.0.0.0"));
        cmd.addAll(List.of("-cp",System.getProperty("java.class.path"),ServerConsole.class.getName(),"--child"));
        return new ProcessBuilder(cmd).redirectErrorStream(true).start();
    }

    private static void requestStop(Process p) throws IOException {
        var writer = p.outputWriter(UTF_8);
        writer.write("stop\n");
        writer.flush();
    }

    public static void main(String[] args) throws Exception {
        if (args.length == 1 && "--child".equals(args[0])) {
            try (var gateway = new LocalGateway(Integer.getInteger("act4.localPort",8188)); var tls = LoginTls.open()) {
                new GameServer(ServerConfig.PORT).run((store,scripts) -> {

                    GatewayData data;
                    try { data = new GatewayData(ServerConfig.DB_URL); }
                    catch (java.sql.SQLException e) { throw new IllegalStateException("网关数据库初始化失败",e); }
                    var nativeGm=new NativeGm(new NativeGmApi(store,scripts,data));
                    gateway.start(store,data);
                    if (tls != null) tls.start(store,data);
                    var timer=java.util.concurrent.Executors.newSingleThreadScheduledExecutor(Thread.ofVirtual().factory());
                    Runnable snapshot=() -> {
                        try { System.out.println("已备份："+data.backup()); }
                        catch (Exception e) { System.err.println("备份失败："+e.getMessage()); }
                    };
                    timer.scheduleWithFixedDelay(snapshot,10,3600,java.util.concurrent.TimeUnit.SECONDS);
                    System.out.println(READY);
                    Thread.ofVirtual().start(() -> {
                        try {
                            var input = new BufferedReader(new InputStreamReader(System.in, UTF_8));
                            String line;
                            while ((line = input.readLine()) != null && !"stop".equals(line)) {
                                if(line.startsWith("gm-open ")) {
                                    try { nativeGm.start(line.substring(8)); }
                                    catch(Exception e) { System.err.println("ACT4_GM_ERROR 请检查密码、JDK keytool 和端口 60760："+e.getClass().getSimpleName()); }
                                }
                                if("gm-close".equals(line)) {
                                    nativeGm.close();
                                    System.out.println("ACT4_GM_CLOSED");
                                }
                                if ("backup".equals(line)) timer.execute(snapshot);
                                if ("invite".equals(line)) {
                                    try { System.out.println("ACT4_INVITE:"+data.invite()); }
                                    catch (java.sql.SQLException e) { System.err.println("邀请码生成失败"); }
                                }
                            }
                        } catch (IOException ignored) {}
                        nativeGm.close();
                        timer.shutdown();
                        try { timer.awaitTermination(30,java.util.concurrent.TimeUnit.SECONDS); }
                        catch (InterruptedException ex) { Thread.currentThread().interrupt(); }
                        try { if (tls!=null) tls.close(); } catch (IOException ignored) {}
                        try { gateway.close(); } catch (IOException ignored) {}
                        GracefulShutdown.begin("控制台停服");
                    });
                });
            }
        } else {
            SwingUtilities.invokeLater(() -> new ServerConsole().show());
        }
    }
}
