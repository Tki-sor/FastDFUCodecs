# Windows / PowerShell 7. This launches a real graphical single-player client.
param(
    [Parameter(Mandatory)][string]$JavaHome,
    [Parameter(Mandatory)][string]$GameDir,
    [string]$ModJar,
    [switch]$Record,
    [switch]$MenuOnly,
    [switch]$Inventory,
    [switch]$CheckMerry,
    [switch]$CheckModels,
    [switch]$Wrappers,
    [ValidateRange(1,10)][int]$Reloads=1
)
$ErrorActionPreference='Stop'
$game=(Get-Item -LiteralPath $GameDir).FullName
$java=(Get-Item -LiteralPath "$JavaHome/bin/java.exe").FullName
if (!(Test-Path -LiteralPath "$game/.fastdfu-test") -or
    (!(Test-Path -LiteralPath "$game/saves/benchmark/level.dat") -and !($MenuOnly -and (Test-Path -LiteralPath "$game/.fastdfu-menu"))) -or
    !(Test-Path -LiteralPath "$game/launch.args") -or (Test-Path -LiteralPath "$game/client.pid") -or
    (Test-Path -LiteralPath "$game/console.log") -or (Test-Path -LiteralPath "$game/probe.txt")) {
    throw 'Need an unused isolated game directory prepared by Copy-AtmTrial and Atm-Arguments'
}
if ($Inventory -and ($MenuOnly -or $Record)) {throw 'Run inventory separately from all measurements'}
$timerName=if($Inventory){'inventory.jar'}else{'timer.jar'}
if($Wrappers){
    if(!$MenuOnly -or $Inventory){throw 'Wrapper probe is menu-only'}
    $timerName='wrapper.jar'
    $CheckModels=$true
}
$timer=(Get-Item -LiteralPath "$PSScriptRoot/../build/atm/$timerName").FullName
Copy-Item -LiteralPath $timer -Destination "$game/mods/fastdfuatmprobe.jar"
$hash='none'
if ($ModJar) {
    $hash=(Get-FileHash -LiteralPath $ModJar).Hash
    Copy-Item -LiteralPath $ModJar -Destination "$game/mods"
}
$opts=@('-Xms2048m','-Dfile.encoding=UTF-8',"-Datmtiming.reloads=$Reloads")
if ($MenuOnly) { $opts+='-Datmtiming.menuOnly=true' }
if ($CheckMerry) { $opts+='-Datmtiming.checkMerry=true' }
if ($CheckModels) { $opts+='-Datmtiming.checkModels=true' }
if ($Inventory) { $opts+='-Dfastdfucodecs.diagnostics=true' }
if ($Record) {
    $opts+=@('-Dfastdfucodecs.diagnostics=true','-XX:FlightRecorderOptions=stackdepth=96',
        '-XX:StartFlightRecording=name=atm,filename=client.jfr,dumponexit=true,settings=profile,jdk.ClassLoad#enabled=true,maxsize=1400m')
}
$opts+=@('@launch.args','--width','960','--height','540')
@("mod_sha256=$hash","probe_sha256=$((Get-FileHash $timer).Hash)","java=$((Get-Item $java).VersionInfo.ProductVersion)",
  "record=$Record menu_only=$MenuOnly reloads=$Reloads") | Set-Content -LiteralPath "$game/manifest.txt" -Encoding ascii
$proc=Start-Process -FilePath $java -WindowStyle Hidden -WorkingDirectory $game -ArgumentList $opts -RedirectStandardOutput "$game/console.log" -RedirectStandardError "$game/stderr.log" -PassThru
$proc.Id | Set-Content -LiteralPath "$game/client.pid" -Encoding ascii
"Started client $($proc.Id) in $(Split-Path $game -Leaf)"
$proc.WaitForExit()
if ($Inventory) {
    if ($proc.ExitCode -ne 0 -or !(Test-Path -LiteralPath "$game/inventory-files.txt") -or
        !(Test-Path -LiteralPath "$game/inventory-recipes.txt") -or
        ($ModJar -and !(Test-Path -LiteralPath "$game/inventory-counts.txt"))) { throw 'Inventory incomplete' }
    "Recorded recipe inventory in $(Split-Path $game -Leaf)"
    return
}
if ($proc.ExitCode -ne 0 -or !(Test-Path -LiteralPath "$game/probe.txt")) { throw "Client exit $($proc.ExitCode). Inspect logs in $game" }
$events=Get-Content -LiteralPath "$game/probe.txt"
$events | Where-Object { $_ -notmatch ' stats | screen ' }
if (!($events -match '^\d+ menu$')) {throw 'Client failed before menu'}
if ($events -match '^\d+ failed ') {throw "Client trial failed, see the last probe events and console in $game"}
if ($MenuOnly) {
    if (!($events -match '^\d+ menu_only$')) {throw 'Missing menu-only stop'}
} elseif (!($events -match '^\d+ done$') -or !($events -match '^\d+ ready ms=') -or
         @($events -match '^\d+ reload_server ').Count -ne $Reloads -or @($events -match '^\d+ reload_client ').Count -ne $Reloads) {
    throw 'Incomplete world or reload'
}
