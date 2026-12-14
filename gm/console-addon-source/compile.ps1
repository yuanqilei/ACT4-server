param([switch]$Bridge)
Set-Location -LiteralPath $PSScriptRoot
$ErrorActionPreference='Stop'
$fx="$env:windir/Microsoft.NET/Framework/v4.0.30319"
$csc=(ls 'C:/Program Files/dotnet/sdk/*/Roslyn/bincore/csc.dll'|select -Last 1).FullName
$a=@('/nologo','/nostdlib','/target:winexe','/platform:x86','/utf8output')
foreach($k in 'netstandard','mscorlib','System','System.Core','System.Drawing','System.Security','System.Data','System.Xml','System.Net.Http','System.Web','System.Windows.Forms','System.Runtime.Serialization','System.Numerics','Microsoft.CSharp'){$a+="/r:$fx/$k.dll"}
[void](mkdir -Force localtest)
foreach($k in 'PresentationFramework','PresentationCore','WindowsBase','System.Xaml'){if(Test-Path "$fx/WPF/$k.dll"){$a+="/r:$fx/WPF/$k.dll"}else{$a+="/r:$fx/$k.dll"}}
$output='localtest/仙人60控制台.exe'
if($Bridge){
 $output='localtest/gm-bridge/GMBridge.exe'
 [void](mkdir -Force localtest/gm-bridge)
 $a=$a -replace '/target:winexe','/target:exe'
 $a+='/main:GMBridge','GMBridge.cs','/define:GM_BRIDGE','Registration.cs'
 foreach($file in 'A4GmTool.Core','BouncyCastle.Cryptography','e_sqlite3','Microsoft.Data.Sqlite','Newtonsoft.Json','SQLitePCLRaw.batteries_v2','SQLitePCLRaw.core','SQLitePCLRaw.provider.dynamic_cdecl','System.Buffers','System.Memory','System.Numerics.Vectors','System.Runtime.CompilerServices.Unsafe'){
   Copy-Item -LiteralPath "stage/$file.dll" -Destination localtest/gm-bridge
 }
 $ver=[Reflection.AssemblyName]::GetAssemblyName((Resolve-Path stage/SQLitePCLRaw.core.dll).Path).Version
 "<configuration><runtime><assemblyBinding xmlns='urn:schemas-microsoft-com:asm.v1'><dependentAssembly><assemblyIdentity name='SQLitePCLRaw.core' publicKeyToken='1488e028ca7ab535' culture='neutral'/><bindingRedirect oldVersion='0.0.0.0-$ver' newVersion='$ver'/></dependentAssembly></assemblyBinding></runtime></configuration>" | Set-Content "$output.config" -Encoding ascii
}
if(!$Bridge){$a+="/r:stage/A4ServerConsole.dll","Recovery.cs"}
dotnet $csc @a /r:stage/A4GmTool.Core.dll /r:stage/Newtonsoft.Json.dll /r:stage/BouncyCastle.Cryptography.dll /out:$output Server.cs Campaign.cs /r:stage/SQLitePCLRaw.batteries_v2.dll /r:"$fx/System.Management.dll" Wire.cs Tls.cs Codes.cs Icons.cs /r:stage/Microsoft.Data.Sqlite.dll
if($LASTEXITCODE){throw 'compile failed'}
