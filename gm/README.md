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
