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
