# ACT4-server

- [Java 服务端](server/)：基于 [act4-serve](https://github.com/q997822739-afk/act4-serve) 的 f2035db。保留 [LICENSE](server/LICENSE) 和 [NOTICE](server/NOTICE.md)。
- [GM 桌面工具与控制台扩展](gm/)：包含 C#、Web 界面和构建脚本。不是可直接部署的运行包。

## 服务端

当前 pom.xml 指定 Java 25。安装 JDK 25 和 Maven 后在 server 目录运行 mvn package。首次构建需联网下载依赖，build.cmd 默认离线。

发布版 InitDb 使用 ACT4_INIT_PASSWORD 或第二个参数。非令牌模式开启自动建号时必须提供 S1A5_DB_DEFAULT_PASSWORD 或 JVM 属性 s1a5.dbDefaultPassword。不要将密码提交到仓库。

不包含数据库、证书、客户端资源和原版程序集。两项 GM 编译已在 Windows 配齐外部依赖后验证；Java 使用 Microsoft JDK 25 和 Maven 3.9.11 完成打包，未做游戏联调。

Windows 在仓库根目录运行 `pwsh -File ./server/package.ps1`。默认使用 server/.maven-cache 隔离依赖，可通过 -Maven 指定 mvn.cmd 绝对路径。成功后检查 JAR 内的清单、初始化类、角色服务及 SQLite 驱动，并输出 SHA256。
只构建不含登录器生成的 GM 客户端时，可使用 [独立版构建](gm/README.md)，无需原版控制台 EXE。
需要在不引用原控制台时生成登录器，可用 [本地模板版](gm/README.md)；需自备三份模板，输出明文 INI。

## 独立游戏服窗口（Java 25）

无需原版控制台 DLL。用本仓库新构建的 JAR，在独立运行目录准备 client/Script.pvf，把 JAR 放在该目录，在此执行：

    java -cp s1a5-0.1.0-SNAPSHOT-all.jar com.dylan.net.ServerConsole

点击启动后可查看进程日志和 PID，正常停服后再关窗口。数据写入当前目录 data，需可写。不要与旧控制台共用运行中的数据库或端口。默认使用令牌登录，游戏端口 10011、7002–7004，频道入口 7001，监听可能覆盖全部网卡，请限制访问范围。运行状态仅表示游戏主服务就绪，频道入口状态以日志为准。

这是独立游戏进程管理窗口，不提供 8188 登录网关、GM 管理接口、自动备份或公网配置。需要完整功能请保留原控制台。原 java -jar 入口不变。
