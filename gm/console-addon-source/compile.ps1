Set-Location -LiteralPath $PSScriptRoot
$ErrorActionPreference='Stop'
$fx="$env:windir/Microsoft.NET/Framework/v4.0.30319"
$csc=(ls 'C:/Program Files/dotnet/sdk/*/Roslyn/bincore/csc.dll'|select -Last 1).FullName
$a=@('/nologo','/nostdlib','/target:winexe','/platform:x86','/utf8output')
foreach($k in 'netstandard','mscorlib','System','System.Core','System.Drawing','System.Security','System.Data','System.Xml','System.Net.Http','System.Web','System.Windows.Forms','System.Runtime.Serialization','System.Numerics','Microsoft.CSharp'){$a+="/r:$fx/$k.dll"}
[void](mkdir -Force localtest)
foreach($k in 'PresentationFramework','PresentationCore','WindowsBase','System.Xaml'){if(Test-Path "$fx/WPF/$k.dll"){$a+="/r:$fx/WPF/$k.dll"}else{$a+="/r:$fx/$k.dll"}}
dotnet $csc @a /r:stage/A4ServerConsole.dll /r:stage/A4GmTool.Core.dll /r:stage/Newtonsoft.Json.dll /r:stage/BouncyCastle.Cryptography.dll /out:localtest/仙人60控制台.exe Server.cs Campaign.cs Recovery.cs /r:stage/SQLitePCLRaw.batteries_v2.dll /r:"$fx/System.Management.dll" Wire.cs Tls.cs Codes.cs Icons.cs /r:stage/Microsoft.Data.Sqlite.dll
if($LASTEXITCODE){throw 'compile failed'}
