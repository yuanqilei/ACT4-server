param([string]$Maven = 'mvn.cmd', [string]$Cache = "$PSScriptRoot/.maven-cache")
$ErrorActionPreference = 'Stop'
$repo = [IO.Path]::GetFullPath($Cache)
& $Maven "-Dmaven.repo.local=$repo" -f "$PSScriptRoot/pom.xml" package
if ($LASTEXITCODE) { exit $LASTEXITCODE }
$jar = Get-Item "$PSScriptRoot/target/s1a5-0.1.0-SNAPSHOT-all.jar"
Add-Type -AssemblyName System.IO.Compression.FileSystem
$zip = [IO.Compression.ZipFile]::OpenRead($jar.FullName)
try {
    foreach ($entry in 'META-INF/MANIFEST.MF','com/dylan/tools/InitDb.class','com/dylan/game/CharacterService.class','org/sqlite/JDBC.class') {
        if (!$zip.GetEntry($entry)) { throw "Missing entry: $entry" }
    }
} finally { $zip.Dispose() }
Get-FileHash -LiteralPath $jar.FullName -Algorithm SHA256 | Format-List
