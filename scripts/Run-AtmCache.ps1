# Windows / PowerShell 7. One menu-only JVM per call. Prepare a separate directory
# per build and replicate with Copy-AtmTrial.ps1 + Atm-Arguments.ps1. Keep it between rounds.
param(
    [Parameter(Mandatory)][string]$JavaHome,
    [Parameter(Mandatory)][string]$GameDir,
    [Parameter(Mandatory)][string]$ModJar,
    [Parameter(Mandatory)][ValidateRange(1,10)][int]$Round,
    [switch]$ModelInventory
)
$ErrorActionPreference='Stop'
$game=(Get-Item -LiteralPath $GameDir -Force).FullName
$java=Get-Item -LiteralPath "$JavaHome/bin/java.exe"
$mod=Get-Item -LiteralPath $ModJar
$timer=Get-Item -LiteralPath "$PSScriptRoot/../build/atm/timer.jar"
$out=Join-Path $game "trials/$Round"
$cache=Join-Path $game 'config/fastdfucodecs/voxel-v1.bin'
$installed=Join-Path $game "mods/$($mod.Name)"
$probe=Join-Path $game 'mods/fastdfuatmprobe.jar'
$launch=Join-Path $game 'launch.args'

function Get-TrialHash([string]$File) {
    (Get-FileHash -LiteralPath $File -Algorithm SHA256).Hash
}
function Get-TrialCacheBytes {
    if (!(Test-Path -LiteralPath $cache)) {return 0L}
    $file=Get-Item -LiteralPath $cache -Force
    if ($file.PSIsContainer -or $file.LinkType) {throw 'Expected a regular cache file'}
    return $file.Length
}

foreach ($leaf in '.', '.fastdfu-test','mods','trials','logs','logs/latest.log','config',
        'config/fastdfucodecs','launch.args','saves','saves/benchmark','saves/benchmark/level.dat') {
    $path=Join-Path $game $leaf
    if ((Test-Path -LiteralPath $path) -and ((Get-Item -LiteralPath $path -Force).Attributes -band [IO.FileAttributes]::ReparsePoint)) {
        throw "Unexpected link at $path"
    }
}
if (!(Test-Path -LiteralPath "$game/.fastdfu-test" -PathType Leaf) -or
    (Get-Content -LiteralPath "$game/.fastdfu-test" -Raw).Trim() -cne 'fastdfu benchmark' -or
    (!(Test-Path -LiteralPath "$game/saves/benchmark/level.dat" -PathType Leaf) -and
     !(Test-Path -LiteralPath "$game/.fastdfu-menu" -PathType Leaf)) -or
    !(Test-Path -LiteralPath "$game/mods" -PathType Container) -or !(Test-Path -LiteralPath $launch -PathType Leaf)) {
    throw 'Need an isolated Copy-AtmTrial + Atm-Arguments directory'
}
foreach ($file in "$game/client.pid","$game/probe.txt","$game/console.log","$game/model-types.gz",$out) {
    if (Test-Path -LiteralPath $file) {throw "Refusing to overwrite a previous trial at $file"}
}
# Verify that the argument file points to this particular copy, not the source installation.
$cp=[int](Get-ItemPropertyValue -LiteralPath 'HKLM:\SYSTEM\CurrentControlSet\Control\Nls\CodePage' -Name ACP)
$lines=[IO.File]::ReadAllLines($launch,[Text.Encoding]::GetEncoding($cp))
$index=[Array]::IndexOf($lines,'"--gameDir"')
if ($index -lt 0 -or $lines[$index+1] -ne ('"'+$game.Replace('\','/')+'"') -or
    $lines -notcontains '"FastDFUProbe"' -or $lines -notcontains '"forgeclient"') {
    throw 'Incorrect launch arguments for this isolated client'
}
if (($lines + @($env:JAVA_TOOL_OPTIONS,$env:JDK_JAVA_OPTIONS,$env:_JAVA_OPTIONS)) -match 'fastdfucodecs\.|atmtiming\.|StartFlightRecording') {
    throw 'Run timing trials without extra mod, timer or recording flags'
}
if ($mod.Extension -ne '.jar' -or $mod.Name -eq 'fastdfuatmprobe.jar') {throw 'Expected a released NeoForge mod JAR'}
$zip=[IO.Compression.ZipFile]::OpenRead($mod.FullName)
try {
    foreach ($entry in 'dev/fastdfu/Options.class','fastdfucodecs/join.template','META-INF/neoforge.mods.toml') {
        if (!$zip.GetEntry($entry)) {throw 'Need the FastDFUCodecs 1.21.1 NeoForge JAR'}
    }
} finally { $zip.Dispose() }
$modHash=Get-TrialHash $mod.FullName
$probeHash=Get-TrialHash $timer.FullName
$javaHash=Get-TrialHash $java.FullName
$launchHash=Get-TrialHash $launch
$before=Get-TrialCacheBytes
$identity=@("mod_sha256=$modHash","probe_sha256=$probeHash","java=$($java.VersionInfo.ProductVersion)",
    "java_sha256=$javaHash","args_sha256=$launchHash",'record=False menu_only=True reloads=1')
if ($ModelInventory) {$identity+='post_menu_inventory=True'}
$others=Get-ChildItem -LiteralPath "$game/mods" -Filter '*fastdfucodecs*.jar' -File |
    Where-Object { $_.FullName -ne $installed }
if ($others) {throw 'Unexpected second FastDFUCodecs JAR'}
if ($Round -eq 1) {
    foreach ($file in $installed,$probe,$cache,"$game/logs/latest.log") {
        if (Test-Path -LiteralPath $file) {throw "Round 1 needs a fresh copy without $file"}
    }
} else {
    $prev=Join-Path $game "trials/$($Round-1)"
    $prior=Get-Content -LiteralPath "$prev/manifest.txt" -Encoding ascii
    foreach ($item in $identity) {
        if ($prior -cnotcontains $item) {throw 'Client identity changed between rounds'}
    }
    $last=Import-Csv -LiteralPath "$prev/summary.csv"
    if ([int]$last.round -ne $Round-1 -or [long]$last.cache_after_bytes -ne $before) {
        throw 'Previous launch incomplete or cache changed'
    }
}
# Creating this directory reserves the round before copying or launching.
New-Item -ItemType Directory -Path $out | Out-Null
if ($Round -eq 1) {
    [IO.File]::Copy($timer.FullName,$probe)
    [IO.File]::Copy($mod.FullName,$installed)
}
if ((Get-TrialHash $installed) -cne $modHash -or (Get-TrialHash $probe) -cne $probeHash) {
    throw 'Wrong installed mod or timer hash'
}
$start=[DateTimeOffset]::Now.ToString('o')
($identity + @("round=$Round","cache_before_bytes=$before","start=$start")) |
    Set-Content -LiteralPath "$out/manifest.txt" -Encoding ascii
$opts=@('-Xms2048m','-Dfile.encoding=UTF-8','-Datmtiming.reloads=1','-Datmtiming.menuOnly=true',
    '@launch.args','--width','960','--height','540')
if ($ModelInventory) {$opts=@('-Datmtiming.checkModels=true','-Datmtiming.modelInventory=true')+$opts}
$proc=Start-Process -FilePath $java.FullName -WindowStyle Hidden -WorkingDirectory $game -ArgumentList $opts -PassThru -RedirectStandardOutput "$out/console.log" -RedirectStandardError "$out/stderr.log"
$proc.Id | Set-Content -LiteralPath "$out/client.pid" -Encoding ascii
Write-Host "Started client $($proc.Id) in $(Split-Path $game -Leaf) round $Round"
$proc.WaitForExit()
if ($ModelInventory -and (Test-Path -LiteralPath "$game/model-types.gz" -PathType Leaf)) {
    Move-Item -LiteralPath "$game/model-types.gz" -Destination "$out/model-types.gz"
}
if (Test-Path -LiteralPath "$game/probe.txt" -PathType Leaf) {
    # Move only the timer's new file. The next run begins with no probe.txt.
    Move-Item -LiteralPath "$game/probe.txt" -Destination "$out/probe.txt"
}
if (Test-Path -LiteralPath "$game/logs/latest.log" -PathType Leaf) {
    [IO.File]::Copy("$game/logs/latest.log","$out/latest.log")
}
$after=Get-TrialCacheBytes
# Only hash cache data after exit. Reading the file before launch would warm the filesystem.
$cacheHash=if($after){Get-TrialHash $cache}else{'none'}
@("exit_code=$($proc.ExitCode)","cache_after_bytes=$after","cache_after_sha256=$cacheHash") |
    Add-Content -LiteralPath "$out/manifest.txt" -Encoding ascii
if ($proc.ExitCode -ne 0 -or !(Test-Path -LiteralPath "$out/probe.txt")) {
    throw "Client exit $($proc.ExitCode). Inspect logs in $out"
}
if ((Get-TrialHash $installed) -cne $modHash -or (Get-TrialHash $probe) -cne $probeHash) {
    throw 'Installed files changed during the launch'
}
& "$PSScriptRoot/Read-AtmCache.ps1" -GameDir $game -Round $Round
