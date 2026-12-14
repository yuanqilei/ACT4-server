package com.dylan.net;

import java.awt.*;
import java.io.*;
import java.nio.file.*;
import java.util.List;
import javax.swing.*;
import static java.nio.charset.StandardCharsets.UTF_8;

public final class ServerConsole {
    private static final String READY = "ACT4_GAME_READY";
    private final JFrame window = new JFrame("ACT4 游戏服控制台 · 本机登录 · 不含 GM");
    private final JTextArea logs = new JTextArea(26, 88);
    private final JButton start = new JButton("启动游戏服");
    private final JButton stop = new JButton("正常停服");
    private final JLabel state = new JLabel("未启动");

    private void show() {
        logs.setEditable(false);
        stop.setEnabled(false);
        JPanel bar = new JPanel();
        bar.add(start);
        bar.add(stop);
        bar.add(state);
        window.add(bar, BorderLayout.NORTH);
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
            Process child = spawn();
            start.setEnabled(false);
            window.setDefaultCloseOperation(JFrame.DO_NOTHING_ON_CLOSE);
            state.setText("启动中，PID " + child.pid());
            for (var old : stop.getActionListeners()) stop.removeActionListener(old);
            stop.addActionListener(e -> {
                try {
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
                            }
                            if (logs.getDocument().getLength() > 200000) logs.replaceRange("",0,50000);
                            logs.append(msg + "\n");
                            logs.setCaretPosition(logs.getDocument().getLength());
                        });
                    }
                } catch (IOException ex) { SwingUtilities.invokeLater(() -> logs.append(ex + "\n")); }
                child.onExit().thenRun(() -> SwingUtilities.invokeLater(() -> {
                    stop.setEnabled(false);
                    start.setEnabled(true);
                    state.setText("进程已退出，退出码 " + child.exitValue());
                    window.setDefaultCloseOperation(JFrame.EXIT_ON_CLOSE);
                }));
            });
        } catch (IOException ex) { JOptionPane.showMessageDialog(window, ex.getMessage()); }
    }

    private static Process spawn() throws IOException {
        var cmd = new java.util.ArrayList<>(List.of(
            ProcessHandle.current().info().command().orElseThrow(),
            "-Dorg.sqlite.tmpdir=data/native", "-Dstdout.encoding=UTF-8", "-Dstderr.encoding=UTF-8",
            "-Ds1a5.loginMode=token", "-Ds1a5.loginPasswordFallback=0",
            "-Ds1a5.dbAutoCreateAccount=0", "-Ds1a5.a4.channels=1:7002,6:7003,51:7004"));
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
            try (var gateway = new LocalGateway(8188)) {
                new GameServer(ServerConfig.PORT).run(store -> {
                    gateway.start(store);
                    System.out.println(READY);
                    Thread.ofVirtual().start(() -> {
                        try {
                            var input = new BufferedReader(new InputStreamReader(System.in, UTF_8));
                            String line;
                            while ((line = input.readLine()) != null && !"stop".equals(line)) {}
                        } catch (IOException ignored) {}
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
