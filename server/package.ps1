param([string]$Maven = 'mvn.cmd', [string]$Cache = "$PSScriptRoot/.maven-cache")
$ErrorActionPreference = 'Stop'
$repo = [IO.Path]::GetFullPath($Cache)
& $Maven "-Dmaven.repo.local=$repo" -f "$PSScriptRoot/pom.xml" package
if ($LASTEXITCODE) { exit $LASTEXITCODE }
$jar = Get-Item "$PSScriptRoot/target/s1a5-0.1.0-SNAPSHOT-all.jar"
Add-Type -AssemblyName System.IO.Compression.FileSystem
$zip = [IO.Compression.ZipFile]::OpenRead($jar.FullName)
try {
    foreach ($entry in 'META-INF/MANIFEST.MF','com/dylan/tools/InitDb.class','com/dylan/game/CharacterService.class','org/sqlite/JDBC.class','com/dylan/net/LoginClient.class','com/dylan/net/ServerConsole.class','com/dylan/net/GatewayData.class','com/dylan/net/NativeGm.class','com/google/gson/Gson.class') {
        if (!$zip.GetEntry($entry)) { throw "Missing entry: $entry" }
    }
} finally { $zip.Dispose() }
Get-FileHash -LiteralPath $jar.FullName -Algorithm SHA256 | Format-List
$client = Join-Path $PSScriptRoot 'target/ACT4-LoginClient.jar'
$classes = Join-Path $PSScriptRoot 'target/classes'
$jarTool = if ($env:JAVA_HOME) { Join-Path $env:JAVA_HOME 'bin/jar.exe' } else { 'jar.exe' }
& $jarTool --create --file $client --main-class com.dylan.net.LoginClient -C $classes 'com/dylan/net/LoginClient.class' -C $classes 'com/dylan/net/LoginClient$1.class'
if ($LASTEXITCODE) { exit $LASTEXITCODE }
Get-FileHash -LiteralPath $client -Algorithm SHA256 | Format-List
