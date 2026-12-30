# Standalone numerical replay on a disposable trace. No Minecraft or Fettle classes are loaded.
param(
    [Parameter(Mandatory)][string]$GameDirectory,
    [Parameter(Mandatory)][string]$ModJar,
    [Parameter(Mandatory)][string]$JavaHome,
    [Parameter(Mandatory)][string]$OutputDirectory,
    [ValidateRange(0,16)][int]$Pairs=6
)
$ErrorActionPreference='Stop'
$source=(Get-Item -LiteralPath $GameDirectory).FullName
$core=(Get-Item -LiteralPath $ModJar).FullName
$sha=(Get-FileHash -LiteralPath $core).Hash
$manifest=ConvertFrom-StringData (Get-Content -LiteralPath "$source/trials/1/manifest.txt" -Raw)
if($manifest.verify_arena -cne 'True' -or $manifest.version -cne '0.1.9' -or
        $manifest.exit_code -cne '0' -or (Get-Content -LiteralPath "$source/trials/1/complete" -Raw) -cne 'complete'){
    throw 'Use a completed isolated arena trace'
}
$events=Get-Content -LiteralPath "$source/trials/1/probe.txt"
$order=@($events -cmatch '^\d+ (done$|inventory |arena_queries |stats )')
if($order.Count -lt 4 -or $order[-4] -cnotmatch '^\d+ done$' -or $order[-3] -cnotmatch '^\d+ inventory ' -or
        $order[-2] -cnotmatch '^\d+ arena_queries lookups=16 slots=\d+ matched=[1-9]\d*$' -or
        $order[-1] -cnotmatch ' RECIPE_READ_CHECK=[1-9]\d* ' -or $order[-1] -cnotmatch ' RECIPE_MISMATCH=0 '){
    throw 'Expected verified in-game crafting queries after timing and JEI checks'
}
$files=@(Get-ChildItem -LiteralPath $source -Filter 'arena-*.far' -File|Sort-Object Name)
if(!$files.Count -or @($files|Where-Object {$_.Attributes -band [IO.FileAttributes]::ReparsePoint}).Count){
    throw 'Missing or invalid trace files'
}
$digests=@($files|Get-FileHash|Select-Object -ExpandProperty Hash)
$work=(New-Item -ItemType Directory -Path "$PSScriptRoot/../../build/arena-replay-$([guid]::NewGuid().ToString('N'))").FullName
$target=(New-Item -ItemType Directory -Path $OutputDirectory).FullName
$java=(Get-Item -LiteralPath "$JavaHome/bin/java.exe").FullName
& "$JavaHome/bin/javac.exe" -J-XX:ActiveProcessorCount=2 -proc:none --release 21 -encoding UTF-8 -cp $core -d $work "$PSScriptRoot/OfflineArenaRows.java" "$PSScriptRoot/ArenaReplay.java"
if($LASTEXITCODE){throw 'Arena replay compilation failed'}
$cp=($work,$core) -join [IO.Path]::PathSeparator
$result=& $java -Xmx128m -XX:ActiveProcessorCount=1 -cp $cp dev.fastdfu.OfflineArenaRows
if($LASTEXITCODE -or $result -cne 'offline comparator controls=6 rejected=6'){throw 'Invalid negative controls'}
$parser=& $java -Xmx128m -XX:ActiveProcessorCount=1 -cp $cp dev.fastdfu.ArenaReplay controls $work
if($LASTEXITCODE -or $parser -cne 'trace parser controls=10 rejected=10'){throw 'Invalid parser controls'}
$summary=@("java=$((Get-Item $java).VersionInfo.ProductVersion) jar_sha256=$sha",$result,$parser,
           ($order[-2] -replace '^\d+ ',''),($order[-1] -creplace '^.* (RECIPE_READ_CHECK=\d+) .*$','$1'))
$jobs=@()
$jobs+=,@(0,0,'verify')
for($i=1;$i -le $Pairs;$i++){
    $order=if($i % 2){'dense','paged'}else{'paged','dense'}
    foreach($position in 1,2){$jobs+=,@($i,$position,$order[$position-1])}
}
$expected=$null
$records=foreach($job in $jobs){
    $i,$position,$mode=$job
    $lines=@(& $java -Xms512m -Xmx5g -XX:ActiveProcessorCount=2 -cp $cp dev.fastdfu.ArenaReplay $mode $source "$work/$i-$mode.csv")
    if($LASTEXITCODE -or !$lines -or $lines[-1] -cnotmatch "checksum=(-?\d+) mismatches=0$"){
        throw "Replay failure at $i $mode"
    }
    if(!$i){
        $expected=$Matches[1]
        $summary+=@($lines|Where-Object {$_ -cmatch '^page_words=\d+ pages=\d+ occupied_words=\d+$'})
    }elseif($Matches[1] -cne $expected){throw 'Readback checksum changed'}
    $data=[ordered]@{pair=$i;position=$position;mode=$mode}
    foreach($field in $lines[-1].Split(' ')){
        $key,$value=$field.Split('=')
        if($key -eq 'mode'){continue}
        if($key -cnotmatch '^[a-zA-Z_]+$' -or $value -cnotmatch '^-?\d+$'){throw 'Malformed result'}
        $data[$key]=[long]$value
    }
    if($data.tables -ne $files.Count -or !$data.marks -or (!$i -and !$data.offline_merges)){throw 'Empty replay'}
    if(!$i){$mixed=$data.mixed_hash}
    if($data.mixed_reads -ne 32768*$data.tables -or $data.mixed_hash -ne $mixed){throw 'Mixed replay changed'}
    [pscustomobject]$data
}
$after=@($files|Get-FileHash|Select-Object -ExpandProperty Hash)
if(($digests -join ',') -cne ($after -join ',') -or (Get-FileHash $core).Hash -cne $sha){throw 'Changed inputs'}
$records|Export-Csv -LiteralPath "$target/arena-replay.csv" -Encoding utf8NoBOM
$summary|Set-Content -LiteralPath "$target/arena-replay.txt" -Encoding utf8NoBOM
$records|Format-Table pair,position,mode,tables,marks,offline_merges,allocation_B,build_cpu_ns,read_cpu_ns,mismatches
