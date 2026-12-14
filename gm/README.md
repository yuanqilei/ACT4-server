# GM 构建说明

Windows、PowerShell 7、.NET Framework 4.8 和带 Roslyn 的 .NET SDK。以下路径相对于本目录。原版程序集及模板须自行准备，不能只靠本仓库生成完整运行环境。

## 桌面端

在 desktop-tool-source 下放入带启动器模板的 A4ServerConsole.exe。在其 deps 子目录放置 Newtonsoft.Json.dll、Microsoft.Web.WebView2.Core.dll、Microsoft.Web.WebView2.WinForms.dll 和 x86 WebView2Loader.dll。运行：

    pwsh -File ./desktop-tool-source/build.ps1

输出 desktop-tool-source/modified/GM.exe。运行需要 WebView2 Runtime。Link.cs 属于启动器模板，GM 构建不会自动更改模板。品牌图标未附带。

## 控制台

在 console-addon-source/stage 放入以下 DLL：A4ServerConsole、A4GmTool.Core、Newtonsoft.Json、BouncyCastle.Cryptography、SQLitePCLRaw.batteries_v2、Microsoft.Data.Sqlite。运行：

    pwsh -File ./console-addon-source/compile.ps1

输出 console-addon-source/localtest/仙人60控制台.exe。运行仍需匹配的配置、依赖库、SQLite 原生库和游戏资源。不要用空目录直接替换生产环境。

## GM 独立客户端（不含登录器生成）

只准备上文 deps 中的 4 个文件即可，不需要 A4ServerConsole.exe。验证所用版本：Newtonsoft.Json 13.0.3（net45）、Microsoft.Web.WebView2 1.0.4314.35（net462 和 win-x86 加载器）。

    pwsh -File ./desktop-tool-source/build.ps1 -CoreOnly

输出 desktop-tool-source/modified/GM-Core.exe。此模式隐藏登录器生成入口。连接仍需要正在运行的 GM 服务端接口，不是离线管理器。不传 -CoreOnly 则保留原完整版构建方式。控制台扩展仍依赖原版程序集。

## 本地模板版：不引用原控制台，保留登录器生成

准备与独立版相同的 deps，另在仓库外的可信目录放置配套的 仙人60启动器.exe、仙人60启动器.exe.config 和 a4popuppatch.dll。确认模板不含私人配置。示例（从仓库根目录执行）：

    pwsh -File ./gm/desktop-tool-source/build.ps1 -TemplateDir C:/ACT4/Templates

输出 modified/GM-Template.exe。上述三个文件会嵌入 GM，生成时按原样复制，另写 UTF-8 明文 launcher.ini。配置可被读取和修改，不要填写敏感信息。请选择空目录，不覆盖已有输出。若要求加密，请用原完整版。不要与 -CoreOnly 同用。仅验证了配套模板的配置读取，未验证游戏登录。

## Java 控制台使用的 GM 桥接组件

在 console-addon-source/stage 中准备配套 x86 依赖。桥接构建不需要 A4ServerConsole.dll。需准备 A4GmTool.Core、Newtonsoft.Json、BouncyCastle.Cryptography、SQLitePCLRaw.batteries_v2、Microsoft.Data.Sqlite，以及 e_sqlite3、SQLitePCLRaw.core、SQLitePCLRaw.provider.dynamic_cdecl、System.Buffers、System.Memory、System.Numerics.Vectors、System.Runtime.CompilerServices.Unsafe 的 DLL。不要从不明来源下载程序集。

    pwsh -File ./console-addon-source/compile.ps1 -Bridge

将 localtest/gm-bridge 整个目录放在 Java 运行目录下，和 data、client 同级。目录包含 GMBridge.exe、配套配置及依赖。GM 管理器本体仍应放在服务端外。图标优先读服务端 ImagePacks2，目录不存在时回退到同级仙人60模拟客户端的 ImagePacks2。

启动游戏服完成首次建库后，在窗口点“启动 GM 接口”，输入至少 8 位的独立管理密码。使用 GM 管理器连接 127.0.0.1:60760，核对 GM 指纹。该组件只监听本机，远程管理需另行使用可信加密隧道。重启接口须重新输入密码。证书在 gm-bridge 下，由 Windows 当前用户保护，勿上传。正常停服后可重新启动接口做离线管理，重新开服前须关闭离线接口。

桥接组件仅保留原 A4GmTool.Core 作为业务依赖。配置和邀请码管理已由仓库源码实现，直接使用 Java 网关初始化的 gateway.db。升级时请用干净输出目录，旧输出中残留的 A4ServerConsole.dll 无需部署。直链地址仅保存到 data/gm-update-url.txt。完整旧控制台与新窗口不可同时操作同一个服务端。旧直链更新设置不等于 Java 网关已经实现更新分发。

## 账号版桥接（无原版 A4 程序集）

从 gm 目录运行：

    pwsh -File ./console-addon-source/compile.ps1 -AccountsOnly
    pwsh -File ./desktop-tool-source/build.ps1 -CoreOnly

桥接依赖使用上面的 stage 清单，但无需 A4GmTool.Core、A4ServerConsole 或游戏资源。将 localtest/accounts/gm-bridge 作为独立目录部署在 Java 运行目录下，勿与完整版混装。客户端使用本次构建的 GM-Core.exe。先由 Java 网关初始化数据库。

支持 TLS 管理员登录、最近 1000 个账号、关联角色只读查询、邀请码生成/作废和注册开关。角色修改、装备、背包、发放、活动和 GM 命令不在此版本内，服务端拒绝这些请求。需要这些功能时仍用 -Bridge 完整版。

## Java 原生 GM（无需桥接）

`-CoreOnly` 构建的 GM-Core.exe 可直连游戏服内“启动 Java GM”开放的本机 60760 接口，不依赖 A4 程序集或 GMBridge.exe。当前原生后端提供账号/角色查询、邀请码、角色属性（等级/经验/SP/金币/点券/胜点/疲劳/职业转职）、背包/穿戴/金库/宠物栏读取、普通物品写入背包与邮件发放、背包单件强化/耐久/附魔/附加信息修改与删除、技能等级修改、任务标记可交/标成已通关/强制完成与材料补发、组合 CDK 与旧版单项兑换码管理、GM 名单增删、物品与技能图标解码。修改要求目标角色不在游戏中（小退到选择界面），每次写入前自动备份整库，失败回滚。物品目录/发放页、时装、一键紫装、角色复制删除与邮箱删除仍走兼容桥接，原生界面会隐藏未支持页面。回归命令见仓库根 README。
