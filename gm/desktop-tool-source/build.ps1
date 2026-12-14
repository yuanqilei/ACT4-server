param([switch]$CoreOnly,[string]$TemplateDir)
if($CoreOnly -and $TemplateDir){throw 'Choose one build mode'}
if($TemplateDir){$TemplateDir=(Resolve-Path -LiteralPath $TemplateDir -ErrorAction Stop).Path}
Set-Location -LiteralPath $PSScriptRoot
[void](mkdir -Force modified)
$ErrorActionPreference='Stop'
$fx="$env:windir/Microsoft.NET/Framework/v4.0.30319"
$csc=(ls 'C:/Program Files/dotnet/sdk/*/Roslyn/bincore/csc.dll'|select -Last 1).FullName
$a=@('/nologo','/nostdlib','/target:winexe','/platform:x86','/utf8output')
foreach($k in 'netstandard','mscorlib','System','System.Core','System.Drawing','System.Security','System.Data','System.Xml','System.Net.Http','System.Web','System.Windows.Forms','System.Runtime.Serialization','System.Numerics','Microsoft.CSharp'){$a+="/r:$fx/$k.dll"}
foreach($k in 'Newtonsoft.Json','Microsoft.Web.WebView2.Core','Microsoft.Web.WebView2.WinForms'){$a+="/r:deps/$k.dll";$a+="/resource:deps/$k.dll,$k"}
foreach($k in (ls web -File -Name | Where-Object { $_ -match '\.(js|css|html|ico|png)$' })){$a+="/resource:web/$k,web.$k"}
if($CoreOnly){
 $a+='/define:CORE_ONLY'
 $out='modified/GM-Core.exe'
}elseif($TemplateDir){
 $a+='/define:LOCAL_TEMPLATE','TemplateBuilder.cs'
 foreach($n in '仙人60启动器.exe','仙人60启动器.exe.config','a4popuppatch.dll'){
  $file=Get-Item -LiteralPath (Join-Path $TemplateDir $n)
  if(!$file.Length){throw "Empty template: $n"}
  $a+="/resource:$($file.FullName),template.$n"
 }
 $out='modified/GM-Template.exe'
}else{
 $a+='/r:A4ServerConsole.exe','/resource:A4ServerConsole.exe,A4ServerConsole'
 $out='modified/GM.exe'
}
dotnet $csc @a /resource:deps/WebView2Loader.dll,loader /out:$out Client.cs Wire.cs Bundle.cs
if($LASTEXITCODE){throw 'compile'}
