# One real client. Use only a fresh isolated Copy-AtmTrial directory with its own launch.args.
param(
    [Parameter(Mandatory)][string]$JavaHome,
    [Parameter(Mandatory)][string]$GameDir,
    [Parameter(Mandatory)][ValidateSet('none','0.1.6','0.1.7','0.1.8','0.1.9','0.1.10','opcodes','prefixes')][string]$Version,
    [Parameter(Mandatory)][ValidateRange(1,2)][int]$Round,
    [switch]$World,
    [switch]$Record,
    [switch]$AfterGc,
    [switch]$VerifyModels,
    [switch]$VerifyTooltips,
    [switch]$VerifyArena,
    [switch]$VerifyPrefixes,
    [switch]$VerifyPackPaths,
    [switch]$LegacyTrio
)
$ErrorActionPreference='Stop'
$game=Get-Item -LiteralPath $GameDir
$dir=$game.FullName
$out="$dir/trials/$Round"
$java=Get-Item -LiteralPath "$JavaHome/bin/java.exe"
$probeName=if($AfterGc){'aftergc.jar'}else{'observe.jar'}
$timer=Get-Item -LiteralPath "$PSScriptRoot/../build/atm/$probeName"
$format=if($Version -in '0.1.9','0.1.10'){2}else{1}
$cache="$dir/config/fastdfucodecs/voxel-v$format.bin"
$foreignCache="$dir/config/fastdfucodecs/voxel-v$(3-$format).bin"
$worldFile="$dir/saves/benchmark/level.dat"
$observer="$dir/mods/fastdfuatmprobe.jar"
$agent=$Version -in 'opcodes','prefixes'
if($Version -eq 'prefixes' -and $LegacyTrio){throw 'Prefix tests use the 0.1.8 control'}
$versionJar=if (!$agent){$Version}elseif($LegacyTrio){'0.1.7'}else{'0.1.8'}
$mod=if ($Version -ne 'none') {Get-Item -LiteralPath "$PSScriptRoot/../build/libs/fastdfucodecs-$versionJar-experimental+1.21.1-neoforge.jar"}
$agentVersion=if($Version -eq 'prefixes'){'0.1.9'}else{$versionJar}
$companion=if ($agent){Get-Item -LiteralPath "$PSScriptRoot/../build/optional/fastdfu-$Version-$agentVersion-experimental.jar"}
if($VerifyPrefixes -and (!$Record -or $Version -ne 'prefixes')){throw 'Prefix verification needs a recorded prefix trial'}
if($VerifyArena -and (!$Record -or !$World -or $Version -notin '0.1.9','0.1.10')){throw 'Use an isolated recorded world with indexed recipes'}
if($VerifyPackPaths -and (!$Record -or $Version -ne '0.1.10')){throw 'Resource path checks need a separate recorded 0.1.10 trial'}
function Get-AtmSurveyHash([string]$File) {
    if (!$File) {return 'none'}
    (Get-FileHash -LiteralPath $File).Hash
}
function Get-AtmCacheLength {
    if(!(Test-Path -LiteralPath $cache)){return 0L}
    (Get-Item -LiteralPath $cache).Length
}
if (!(Test-Path -LiteralPath "$dir/.fastdfu-test") -or (Get-Content -LiteralPath "$dir/.fastdfu-test") -cne 'fastdfu benchmark' -or
    !(Test-Path -LiteralPath "$dir/launch.args") -or ($World -and !(Test-Path -LiteralPath $worldFile)) -or
    (!(Test-Path -LiteralPath $worldFile) -and !(Test-Path -LiteralPath "$dir/.fastdfu-menu"))) { throw 'Expected a copied ATM10 game' }
if(Test-Path -LiteralPath $foreignCache){throw 'Unexpected cache from a different version'}
foreach($leaf in '.', 'mods','config','config/fastdfucodecs','config/fastdfucodecs/voxel-v1.bin','config/fastdfucodecs/voxel-v2.bin',
        'launch.args','logs','logs/latest.log','trials','saves','saves/benchmark','saves/benchmark/level.dat'){
    $file="$dir/$leaf"
    if ((Test-Path -LiteralPath $file) -and ((Get-Item -LiteralPath $file -Force).Attributes -band [IO.FileAttributes]::ReparsePoint)){
        throw 'Unexpected link in copied game'
    }
}
foreach($file in $out,"$dir/probe.txt","$dir/client.jfr","$dir/client.pid","$dir/recipe-ids.txt","$dir/crafting-links.fdj"){
    if(Test-Path -LiteralPath $file){throw "Refusing to overwrite $file"}
}
$cp=[int](Get-ItemPropertyValue -LiteralPath 'HKLM:\SYSTEM\CurrentControlSet\Control\Nls\CodePage' -Name ACP)
$lines=[IO.File]::ReadAllLines("$dir/launch.args",[Text.Encoding]::GetEncoding($cp))
$idx=[Array]::IndexOf($lines,'"--gameDir"')
if($idx -lt 0 -or $lines[$idx+1] -cne ('"'+$dir.Replace('\','/')+'"') -or $lines -notcontains '"FastDFUProbe"' -or
   $lines -notcontains '"forgeclient"' -or $lines -notcontains '"-Xmx10240m"' -or
   ($lines+@($env:JAVA_TOOL_OPTIONS,$env:_JAVA_OPTIONS,$env:JDK_JAVA_OPTIONS)) -match 'fastdfucodecs\.|atmtiming\.|StartFlightRecording|javaagent:' ){
    throw 'Check isolated game arguments'
}
if(($VerifyTooltips -or $VerifyModels) -and !$Record){throw 'Extra verification is limited to diagnostic clients'}
$hash=Get-AtmSurveyHash $mod.FullName
$agentHash=Get-AtmSurveyHash $companion.FullName
$probeHash=Get-AtmSurveyHash $timer.FullName
$before=Get-AtmCacheLength
$beforeHash=if($before){Get-AtmSurveyHash $cache}else{'none'}
$level=if(Test-Path -LiteralPath $worldFile){Get-AtmSurveyHash $worldFile}else{'none'}
$identity=@("version=$Version","java=$($java.VersionInfo.ProductVersion)","java_sha256=$(Get-AtmSurveyHash $java.FullName)",
    "mod_sha256=$hash","agent_sha256=$agentHash","probe_sha256=$probeHash","args_sha256=$(Get-AtmSurveyHash "$dir/launch.args")","level_sha256=$level")
$mods=@(Get-ChildItem -LiteralPath "$dir/mods" -File -Filter 'fastdfucodecs*.jar')
if($Round -eq 1) {
    if($mods.Count -or (Test-Path -LiteralPath $observer) -or (Test-Path -LiteralPath $cache) -or (Test-Path -LiteralPath "$dir/logs/latest.log")){
        throw 'Fresh copy required'
    }
    [IO.File]::Copy($timer.FullName,$observer)
    if($mod){[IO.File]::Copy($mod.FullName,"$dir/mods/$($mod.Name)")}
    if($agent){[IO.File]::Copy($companion.FullName,"$dir/opcodes.jar")}
} else {
    $old=Get-Content -LiteralPath "$dir/trials/1/manifest.txt"
    foreach($item in $identity){if($old -cnotcontains $item){throw "Different trial $item"}}
    if($old -cnotcontains 'exit_code=0' -or $old -cnotcontains 'world=False' -or $old -cnotcontains "cache_after_bytes=$before" -or
            $old -cnotcontains "cache_after_sha256=$beforeHash" -or $old -cnotcontains "record=$Record" -or
            ($mod -and $before -eq 0)){throw 'Warmup failed or cache state changed'}
}
function Test-AtmSurveyFiles {
    $installed=@(Get-ChildItem -LiteralPath "$dir/mods" -File -Filter 'fastdfucodecs*.jar')
    if($installed.Count -ne [int][bool]$mod -or ($mod -and (Get-AtmSurveyHash $installed[0].FullName) -cne $hash) -or
        (Get-AtmSurveyHash $observer) -cne $probeHash -or ($agent -and (Get-AtmSurveyHash "$dir/opcodes.jar") -cne $agentHash)){
        throw 'Unexpected installed binaries'
    }
}
Test-AtmSurveyFiles
New-Item -ItemType Directory -Path $out|Out-Null
$opts=@('-Xms2048m','-Dfile.encoding=UTF-8','-Datmtiming.observe=true','-Datmtiming.reloads=1')
if(!$World){$opts+='-Datmtiming.menuOnly=true','-Datmtiming.checkModels=true'}
if($agent){$opts+='-javaagent:opcodes.jar'}
if($VerifyPrefixes){$opts+='-Dfastdfucodecs.verifyPrefixes=true'}
if($VerifyPackPaths){$opts+='-Dfastdfucodecs.verifyPackPaths=true'}
if($VerifyTooltips){$opts+='-Dfastdfucodecs.verifyTooltips=true'}
if($VerifyArena){$opts+='-Dfastdfucodecs.verifyRecipeArena=true'}
if($VerifyModels){$opts+='-Datmtiming.checkModelSet=true','-Dfastdfucodecs.verifyMipColors=true'}
if($Record){
    $opts+='-Dfastdfucodecs.diagnostics=true','-XX:FlightRecorderOptions=stackdepth=96',
        '-XX:StartFlightRecording=name=atm,filename=client.jfr,dumponexit=true,settings=profile,jdk.ClassLoad#enabled=true,maxsize=1800m'
}
$opts+='@launch.args','--width','960','--height','540'
($identity+@("round=$Round","world=$World","record=$Record","verify=$VerifyTooltips","cache_before_bytes=$before","cache_before_sha256=$beforeHash",
    'reloads=1',"logical_processors=$([Environment]::ProcessorCount)","verify_models=$VerifyModels","verify_pack_paths=$VerifyPackPaths","after_gc=$AfterGc","verify_arena=$VerifyArena",
    "start=$([DateTimeOffset]::Now.ToString('o'))")) | Set-Content -LiteralPath "$out/manifest.txt" -Encoding ascii
# System counters are read once per sample. Only aggregate machine load and the child process are observed.
if(!('AtmSystemTimes' -as [type])){
    Add-Type -TypeDefinition @'
using System;
using System.Runtime.InteropServices;
public static class AtmSystemTimes {
    [DllImport("kernel32.dll")]
    public static extern bool GetSystemTimes(out long idle,out long kernel,out long user);
}
'@
}
$monitor=[IO.StreamWriter]::new("$out/process.csv",$false,[Text.UTF8Encoding]::new($false))
try {
    $monitor.WriteLine('epoch,rss,peak,private,cpu_ms,idle,kernel,user')
    $proc=Start-Process -FilePath $java.FullName -WindowStyle Hidden -WorkingDirectory $dir -ArgumentList $opts -PassThru -RedirectStandardOutput "$out/console.log" -RedirectStandardError "$out/stderr.log"
    $proc.Id|Set-Content -LiteralPath "$out/client.pid" -Encoding ascii
    Write-Host "Started $($game.Name) JVM $($proc.Id) round=$Round version=$Version world=$World profile=$Record at $(Get-Date -Format HH:mm:ss)"
    [long]$idle=0;[long]$kernel=0;[long]$user=0
    $since=[Diagnostics.Stopwatch]::StartNew()
    $nextNotice=600
    while(!$proc.WaitForExit(300)){
        try {
            $proc.Refresh()
            $epoch=[DateTimeOffset]::UtcNow.ToUnixTimeMilliseconds()
            if(![AtmSystemTimes]::GetSystemTimes([ref]$idle,[ref]$kernel,[ref]$user)){throw 'System load not available'}
            $monitor.WriteLine("$epoch,$($proc.WorkingSet64),$($proc.PeakWorkingSet64),$($proc.PrivateMemorySize64),$([long]$proc.TotalProcessorTime.TotalMilliseconds),$idle,$kernel,$user")
        } catch {
            if(!$proc.HasExited){Write-Warning 'Missing process sample'}
        }
        # Preserve very slow valid launches. Surface hangs for inspection without
        # killing a live JVM or automatically retrying a modified world.
        if($since.Elapsed.TotalSeconds -ge $nextNotice){
            $nextNotice+=600
            $last=(Get-Item -LiteralPath "$dir/logs/latest.log","$dir/logs/debug.log","$dir/probe.txt" -ErrorAction SilentlyContinue |
                Sort-Object LastWriteTimeUtc -Descending | Select-Object -First 1)
            if(!$last -or ([DateTime]::UtcNow-$last.LastWriteTimeUtc).TotalMinutes -ge 10){
                Write-Warning "No game log in 10 minutes for $($game.Name), round $Round, JVM $($proc.Id)"
            }
        }
    }
    $proc.WaitForExit()
} finally {$monitor.Dispose()}
foreach($leaf in 'probe.txt','client.jfr','recipe-ids.txt','crafting-links.fdj'){
    if(Test-Path -LiteralPath "$dir/$leaf"){Move-Item -LiteralPath "$dir/$leaf" -Destination "$out/$leaf"}
}
function Copy-AtmSurveyLog {
    # A launch may span midnight. Stop at this process's own ModLauncher line,
    # never include the previous JVM's rotated log in the second measurement.
    $latest="$dir/logs/latest.log"
    if(!(Test-Path -LiteralPath $latest)){return}
    if(Select-String -LiteralPath $latest -SimpleMatch 'ModLauncher running: args' -Quiet){
        [IO.File]::Copy($latest,"$out/latest.log")
        return
    }
    $parts=[Collections.Generic.List[string]]::new()
    $parts.Add([IO.File]::ReadAllText($latest))
    $files=Get-ChildItem -LiteralPath "$dir/logs" -File -Filter '*.log.gz' |
        Where-Object Name -match '^\d{4}-\d{2}-\d{2}-\d+\.log\.gz$' | Sort-Object LastWriteTimeUtc -Descending
    foreach($file in $files){
        if($file.Attributes -band [IO.FileAttributes]::ReparsePoint){throw 'Unexpected archived log link'}
        $inputStream=$file.OpenRead()
        try{
            $z=[IO.Compression.GZipStream]::new($inputStream,[IO.Compression.CompressionMode]::Decompress)
            $reader=[IO.StreamReader]::new($z,[Text.Encoding]::UTF8)
            try{$part=$reader.ReadToEnd()}finally{$reader.Dispose();$z.Dispose()}
        }finally{$inputStream.Dispose()}
        $parts.Insert(0,$part)
        if($part.Contains('ModLauncher running: args')){break}
    }
    [IO.File]::WriteAllText("$out/latest.log",($parts -join ''),[Text.UTF8Encoding]::new($false))
}
Copy-AtmSurveyLog
$after=Get-AtmCacheLength
$cacheHash=if($after){Get-AtmSurveyHash $cache}else{'none'}
if(Test-Path -LiteralPath $foreignCache){throw 'Game wrote a cache for the wrong version'}
@("exit_code=$($proc.ExitCode)","cache_after_bytes=$after","cache_after_sha256=$cacheHash") |
    Add-Content -LiteralPath "$out/manifest.txt" -Encoding ascii
if($proc.ExitCode -ne 0 -or !(Test-Path -LiteralPath "$out/probe.txt")){throw "Client failure $($proc.ExitCode)"}
Test-AtmSurveyFiles
$logs=Get-Content -LiteralPath "$out/probe.txt"
if(@($logs -cmatch '^\d+ menu$').Count -ne 1 -or @($logs -cmatch '^\d+ metrics menu ').Count -ne 1 -or
    ($logs -cmatch '^\d+ failed ') -or ($mod -and (!$after -or !($logs -cmatch ' hook BitSetDiscreteVoxelShape fastdfu\$join=true$'))) -or
    (!$mod -and ($after -or ($logs -cmatch ' hook .*true$'))) -or
    ($World -and (!($logs -cmatch '^\d+ done$') -or !($logs -cmatch '^\d+ reload_client ') -or !($logs -cmatch '^\d+ ready '))) -or
    (!$World -and (!($logs -cmatch '^\d+ menu_only$') -or !($logs -cmatch '^\d+ model '))) -or
    ($Record -and !(Test-Path -LiteralPath "$out/client.jfr"))) {throw 'Incomplete client or incorrect hooks'}
if($agent -and !(Select-String -LiteralPath "$out/stderr.log","$out/console.log" -SimpleMatch '[fastdfu-opcodes] cached opcode names' -Quiet)){
    throw 'Optional opcode handler not active'
}
if($Version -eq 'prefixes'){
    & "$PSScriptRoot/Read-AtmPrefixes.ps1" -Trial $out -Verify:$VerifyPrefixes
}
if($logs -cmatch '^\d+ inventory_error '){Write-Warning 'Recipe check failed after timing'}
if($AfterGc -and $World){
    if(@($logs -cmatch '^\d+ inventory ').Count -ne 1 -or
            !(Test-Path -LiteralPath "$out/crafting-links.fdj" -PathType Leaf)){
        throw 'Missing crafting data after timing'
    }
    'crafting_trace=FDJ1'|Add-Content -LiteralPath "$out/manifest.txt" -Encoding ascii
}
if($VerifyArena){
    $counters=@($logs -cmatch '^\d+ stats ')
    if(!$counters -or $counters[-1] -cnotmatch ' RECIPE_TABLES=[1-9]\d* ' -or
            $counters[-1] -cnotmatch ' RECIPE_MARK_CHECK=[1-9]\d* ' -or
            $counters[-1] -cnotmatch ' RECIPE_MISMATCH=0 '){
        throw 'No verified recipe-index writes or mismatch in an isolated client'
    }
}
$logs |Where-Object {$_ -match '^\d+ (menu$|ready |reload_server |reload_client |done$|inventory_error)'}
'complete'|Set-Content -LiteralPath "$out/complete" -NoNewline -Encoding ascii
Get-Date -Format HH:mm:ss
