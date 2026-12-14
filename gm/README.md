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
