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

### 账号与备份

启动器在本机连接 127.0.0.1:8188。支持登录、注册、修改密码。账号为 1–10 位字母、数字或下划线，新密码 8–64 位，不含尖括号。新库默认需要邀请码，点击“生成邀请码”复制给注册者，已有库沿用 gateway.db 中的 cdk_required 设置。改密撤销旧令牌，但不会踢掉已登录的游戏角色。初始令牌有效 60 秒，验证后沿用原游戏服的续期规则。

启动就绪 10 秒后自动备份一次，以后每次完成约一小时后再备份，也可以点击“立即备份”。data/backups 下每个目录包含游戏库、网关库和存在时的 gm60-rewards.db。仅使用带 COMPLETE 的快照。各库依次生成并单独做 quick_check，不是跨库同一时刻的快照。备份含账号数据，限制权限、定期转存，程序不自动删除。正式迁移前停服做完整备份。不要在旧数据库的唯一副本上试运行。

### 公网登录（可选，Java 25）

1. 服务端运行目录中首次执行下列命令。按提示设置强密码，保管 login.p12，不要发送给玩家。PowerShell 7 中执行：

        keytool -genkeypair -alias login -keyalg RSA -keysize 3072 -validity 365 -storetype PKCS12 -keystore login.p12 -dname "CN=ACT4-Login"
        $env:ACT4_LOGIN_STORE_PASS = Read-Host '登录证书密码' -MaskInput
        try { java -cp s1a5-0.1.0-SNAPSHOT-all.jar com.dylan.net.ServerConsole } finally { Remove-Item Env:ACT4_LOGIN_STORE_PASS }

2. 在“下发 IPv4”填玩家可达的游戏地址，勾选“公网 TLS”，启动。该选项额外监听 TCP 18188，建议只允许指定来源。不要把明文 8188 或 GM 60760 暴露到公网。游戏和频道端口需另行配置，登录 TLS 不加密游戏协议。
3. 通过可信渠道把控制台的“登录 TLS SHA256”指纹和 server/target/ACT4-LoginClient.jar 交给玩家。玩家在自己的电脑运行以下命令并保持窗口开启：

        java -jar ACT4-LoginClient.jar <服务器地址> <64位登录证书指纹>

4. 配套启动器的 gateway.host 为 127.0.0.1，gateway.port 为 8188。game.host 留空使用网关下发地址，或显式设置游戏服公网地址；不要把 game.host 留成玩家本机。使用新 GM 模板版时勾选「使用 Java 登录客户端」，把游戏服务器地址填写为公网地址，即可分别生成本机网关和公网游戏地址。旧加密版配置不能直接手改。登录客户端与服务器必须在不同机器运行，否则会争用本机 8188。
5. 登录证书到期或更换后，重新核对并分发指纹。登录指纹和 GM 指纹不能混用。

### GM

**Java 原生 GM（第六阶段：GM 权限与图标）**：用 JDK 25 运行新版独立窗口，游戏服就绪后点击「启动 Java GM」，设置 8–128 位管理密码。在新版 GM-Core.exe 连接 127.0.0.1:60760，核对并填写本次窗口显示的 GM SHA256 指纹。每次开启使用新的临时证书，旧指纹不可复用。请勿将本机管理端口暴露到公网。服务端要求 JDK 包含 keytool，打包时 Maven 会引入 Gson。

客户端从 gm/desktop-tool-source 运行 pwsh -File ./build.ps1 -CoreOnly 构建。此组合无需 A4ServerConsole.dll、A4GmTool.Core.dll 或 GMBridge.exe。提供最近 1000 个账号、角色查询、注册邀请码管理、背包 / 穿戴 / 金库 / 宠物栏读取、按物品 ID 核对名称并给指定角色寄送普通堆叠物品。角色页可改等级（按经验表重算累计经验与 SP）、SP 余量、金币、账号点券、决斗胜点、恢复疲劳，以及职业 / 转职（按新职业重建技能表并重算 SP）。背包页可修改强化、耐久、附魔、附加信息或删除单件物品，也可按物品 ID 写入普通物品；宠物栏暂为只读。技能页按槽位改技能等级；任务页可标记可交、标成已通关、强制完成，并按缺口把收集材料投递到邮箱。活动页保留组合奖励 CDK（按批次每日限次、金币/物品走不过期系统邮件、点券要求角色小退后兑换）与旧版单项兑换码（gm60-rewards.db，数据与桥接共用）。GM 名单页可按账号名或编号加入 / 移出（写前备份，重启服务端生效）。物品图标直接读取服务端相邻客户端 ImagePacks2 的 sprite_item*.NPK 解码为 PNG；技能图标接口已提供，但当前客户端 17 个 sprite_item*.NPK 不含技能图标资源，找不到时返回空图。角色在游戏中时改动会被拒绝，需在游戏内小退到角色选择界面；账号点券在该账号任意角色在游戏中时拒绝。每次写入先做带 COMPLETE 的单库备份，再在单连接事务里修改并回读校验，失败回滚。发放成功表示邮件已写库，不表示已领取；连接中断时先核对再重试。

原生接口仅在开服时可用；物品目录/发放页、时装、一键紫装、角色复制删除与邮箱浏览删除仍待迁移。使用「兼容桥接」前先关闭 Java GM，两者共用一个端口。完整管理功能需要 [Windows GM 桥接组件](gm/README.md)，管理器客户端单独放在游戏服外。未安装桥接组件不影响 Java 游戏服和登录网关。原 java -jar 入口保持不变，不自动启动这些管理功能。

### 验证

在 server 下完成 package.ps1 后，可在隔离工作目录用 target/test-classes 与服务端全量 JAR 组成 classpath，执行 com.dylan.net.LocalGatewaySmoke。该程序创建临时数据库，不需要真实账号。公网 TLS 已在同机隔离端口联测，未验证实际云网络和进入游戏。

原生 GM 背包回归使用临时数据库，不写正式数据：

    java -cp "server/target/test-classes;server/target/s1a5-0.1.0-SNAPSHOT-all.jar" com.dylan.net.NativeGmRegression <client/Script.pvf> [ImagePacks2 目录]

覆盖读取、堆叠合并、装备强化 / 耐久 / 附魔 / 附加信息、删除、非法参数、角色归属、在线拒写、写前备份，以及角色等级 / 经验 / SP / 金币 / 点券 / 胜点 / 疲劳 / 职业转职、技能等级修改、任务标记可交 / 标成已通关 / 强制完成 / 材料补发、组合 CDK 生成 / 兑换 / 每日限次 / 作废 / 点券在线拦截、旧版单项码生成 / 兑换 / 作废、GM 名单增删与物品图标 PNG 解码。未验证真实窗口点击、游戏内实际穿戴、转职后技能表现与邮件实际领取。
