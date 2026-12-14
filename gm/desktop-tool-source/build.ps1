Set-Location -LiteralPath $PSScriptRoot
[void](mkdir -Force modified)
$ErrorActionPreference='Stop'
$fx="$env:windir/Microsoft.NET/Framework/v4.0.30319"
$csc=(ls 'C:/Program Files/dotnet/sdk/*/Roslyn/bincore/csc.dll'|select -Last 1).FullName
$a=@('/nologo','/nostdlib','/target:winexe','/platform:x86','/utf8output')
foreach($k in 'netstandard','mscorlib','System','System.Core','System.Drawing','System.Security','System.Data','System.Xml','System.Net.Http','System.Web','System.Windows.Forms','System.Runtime.Serialization','System.Numerics','Microsoft.CSharp'){$a+="/r:$fx/$k.dll"}
foreach($k in 'Newtonsoft.Json','Microsoft.Web.WebView2.Core','Microsoft.Web.WebView2.WinForms'){$a+="/r:deps/$k.dll";$a+="/resource:deps/$k.dll,$k"}
foreach($k in (ls web -File -Name | Where-Object { $_ -match '\.(js|css|html|ico|png)$' })){$a+="/resource:web/$k,web.$k"}
dotnet $csc @a /r:A4ServerConsole.exe /resource:A4ServerConsole.exe,A4ServerConsole /resource:deps/WebView2Loader.dll,loader /out:modified/GM.exe Client.cs Wire.cs Bundle.cs
if($LASTEXITCODE){throw 'compile'}
