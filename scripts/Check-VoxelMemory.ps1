# Standalone JDK 21+ comparison of the same records. Each reader gets its own writer's image.
param(
    [Parameter(Mandatory)][string]$InputImage,
    [string]$JavaHome=$env:JAVA_HOME,
    [string]$BaselineJar='build/libs/fastdfucodecs-0.1.6-experimental+1.21.1-neoforge.jar',
    [string]$ModJar='build/libs/fastdfucodecs-0.1.10-experimental+1.21.1-neoforge.jar',
    [ValidateRange(1,12)][int]$Pairs=4,
    [ValidateRange(1,2)][int]$CandidateFormat=2,
    [string]$OutputDirectory
)
$ErrorActionPreference='Stop'
$source=(Get-Item -LiteralPath $InputImage).FullName
$sampleHash=(Get-FileHash -LiteralPath $source).Hash
$project=(Get-Item -LiteralPath "$PSScriptRoot/..").FullName
$mods=@{baseline=(Get-Item -LiteralPath $BaselineJar).FullName; candidate=(Get-Item -LiteralPath $ModJar).FullName}
$root=(New-Item -ItemType Directory -Path "$project/build/atm017/voxel/trial-$([guid]::NewGuid().ToString('N'))").FullName
if (!$OutputDirectory) {$OutputDirectory=$root}
$target=(New-Item -ItemType Directory -Force -Path $OutputDirectory).FullName
$log=[Collections.Generic.List[string]]::new()
$log.Add("sample_sha256=$sampleHash")
$formats=@{baseline=1;candidate=$CandidateFormat}
$log.Add("baseline_format=1 candidate_format=$CandidateFormat")
foreach ($key in 'baseline','candidate') { $log.Add("$key sha256=$((Get-FileHash -LiteralPath $mods[$key]).Hash)") }
$java=(Get-Item -LiteralPath "$JavaHome/bin/java.exe").FullName
$log.Add("java=$((Get-Item -LiteralPath $java).VersionInfo.ProductVersion) collector=SerialGC heap_mib=384")
& "$JavaHome/bin/javac.exe" -J-XX:ActiveProcessorCount=2 -J-Xmx192m -proc:none -cp $mods.baseline -d "$root/classes" "$PSScriptRoot/Check-VoxelMemory.java"
if ($LASTEXITCODE) {throw 'CheckVoxelMemory compilation failed'}
$verification=& $java '-XX:ActiveProcessorCount=2' '-Xmx384m' "$PSScriptRoot/Verify-VoxelImage.java" $source
if($LASTEXITCODE -or $verification -cnotmatch 'crc32c=ok .*errors=0$'){throw 'Input differs from the independent cell-by-cell reference'}
$log.Add($verification)

function New-VoxelMemoryRun([string]$Name) {
    $dir=(New-Item -ItemType Directory -Path "$root/$Name").FullName
    'isolated voxel benchmark' | Set-Content -LiteralPath "$dir/.fastdfu-voxel-fixture" -Encoding ascii
    $dir
}
function Invoke-VoxelMemoryRun([string]$RunDir,[string]$Which,[string[]]$Params) {
    Push-Location -LiteralPath $RunDir
    try {
        $cp="$root/classes;$($mods[$Which])"
        $lines=& $java '-XX:ActiveProcessorCount=2' '-XX:+UseSerialGC' -Xms384m -Xmx384m "-Dfixture.format=$($formats[$Which])" -cp $cp CheckVoxelMemory @Params 2>> "$RunDir/stderr.txt"
        if($LASTEXITCODE) {Get-Content -LiteralPath "$RunDir/stderr.txt" -Tail 20|Out-Host;throw "Failed $Which $($Params[0])"}
        $lines
    } finally {Pop-Location}
}
$disk=@{};$images=@{};$digests=@{}
foreach($key in 'baseline','candidate'){
    $disk[$key]=New-VoxelMemoryRun "disk-$key"
    $seed=Invoke-VoxelMemoryRun $disk[$key] $key @('store',$source)
    if($seed -cnotmatch '^mode=store .* mismatches=0$'){throw 'Could not seed isolated disk image'}
    $images[$key]="$($disk[$key])/config/fastdfucodecs/voxel-v$($formats[$key]).bin"
    $digests[$key]=(Get-FileHash -LiteralPath $images[$key]).Hash
    $log.Add("$key writer_sha256=$($digests[$key])")
}
$file="config/fastdfucodecs/voxel-v$CandidateFormat.bin"
$rows=foreach($n in 1..$Pairs){
    $versions=if($n%2){'baseline','candidate'}else{'candidate','baseline'}
    foreach($mode in 'read','store'){
        $order=0
        foreach($key in $versions){
            $order++
            $dir=if($mode -eq 'read'){$disk[$key]}else{New-VoxelMemoryRun "store-$n-$key"}
            $line=Invoke-VoxelMemoryRun $dir $key @($mode,$source)
            if ($line -cnotmatch "^mode=$mode .* mismatches=0$") {throw "Incomplete $mode"}
            $data=[ordered]@{pair=$n;order=$order;build=$key;mode=$mode}
            foreach($token in ($line.Split(' ') | Select-Object -Skip 1)) {
                $name,$value=$token.Split('=')
                $data[$name]=[long]$value
            }
            [pscustomobject]$data
        }
    }
}
if (@($rows.entries|Sort-Object -Unique).Count -ne 1 -or @($rows.bytes|Sort-Object -Unique).Count -ne 1) {throw 'Inconsistent sizes'}
if ((Get-FileHash -LiteralPath $source).Hash -cne $sampleHash) {throw 'Input image changed'}
# Cross-read only within the same cache generation. The upgrade test covers an invalid v1 producer.
foreach($key in 'baseline','candidate'){
    if((Get-FileHash -LiteralPath $images[$key]).Hash -cne $digests[$key]){throw 'Warm disk image changed'}
    $other=if($CandidateFormat -ne 1){$key}elseif($key -eq 'baseline'){'candidate'}else{'baseline'}
    $res=Invoke-VoxelMemoryRun "$root/store-1-$key" $other @('read',$source)
    if($res -cnotmatch '^mode=read .* mismatches=0$'){throw 'Cross-version check failed'}
    $log.Add("writer=$key reader=$other entries=$($rows[0].entries) mismatches=0")
}
$edge=New-VoxelMemoryRun 'edge'
foreach($key in 'candidate','candidate','baseline') {
    $res=Invoke-VoxelMemoryRun $edge $key @('edge')
    if ($res -cnotmatch '^edge_warm=(false|true) entries=20 mismatches=0$') {throw 'Missing edge results'}
    $log.Add("$key $res")
}
foreach($mode in 'checksum','foreign_header','raw_suffix','raw_duplicate','zip_suffix','zip_extra_output','zip_short_output','zip_cap','zip_trailer'){
    $case=New-VoxelMemoryRun $mode
    $res=Invoke-VoxelMemoryRun $case 'candidate' @('reject',"$edge/$file",$mode)
    if($res -cnotcontains "rejected=$mode stale=0"){throw "Missing rejection for $mode"}
    $log.Add("rejected=$mode stale=0")
}
foreach($limit in 'bytes','entries'){
    $case=New-VoxelMemoryRun "limit-$limit"
    foreach($stage in 'fill','keep','evict','refill'){
        $res=Invoke-VoxelMemoryRun $case 'candidate' @('budget',$limit,$stage)
        if($res -cnotmatch "^limit=$limit stage=$stage .* mismatches=0$"){throw "Missing budget test $limit $stage"}
        $log.Add($res)
        $digest=(Get-FileHash -LiteralPath "$case/$file").Hash
        if($stage -eq 'fill'){$initial=$digest}
        if($stage -eq 'keep' -and $initial -cne $digest){throw 'A fully reused image changed'}
        if($stage -eq 'evict' -and $initial -ceq $digest){throw 'Capacity eviction failed'}
    }
}
$res=Invoke-VoxelMemoryRun $edge 'candidate' @('late')
if($res -cne 'late_initialization disabled=true stale=0' -or
    !(Select-String -LiteralPath "$edge/stderr.txt" -SimpleMatch 'voxel cache disabled (IllegalStateException)' -Quiet)){
    throw 'Late initialization retained the image'
}
$log.Add($res)
$log | Set-Content -LiteralPath "$target/voxel-memory.txt" -Encoding utf8NoBOM
$rows | Export-Csv -LiteralPath "$target/voxel-memory.csv" -Encoding utf8NoBOM
$log
$rows | Format-Table pair,order,build,mode,entries,read_us,wall_us,cpu_us,allocated_B,retained_B,hit_pass_us
