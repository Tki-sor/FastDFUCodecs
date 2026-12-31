# Run after publishing a survey. Read the final, post-exit image, independent of game and mod code.
param(
    [Parameter(Mandatory)][string]$Root,
    [Parameter(Mandatory)][string]$Report,
    [string]$JavaHome=$env:JAVA_HOME
)
$ErrorActionPreference='Stop'
$folder=(Get-Item -LiteralPath $Root).FullName
$output=(Get-Item -LiteralPath $Report).FullName
$trials=Import-Csv -LiteralPath "$output/trials.csv"
$work=New-Item -ItemType Directory -Path "$PSScriptRoot/../build/voxel-audit/$([guid]::NewGuid().ToString('N'))"
$flags=@('-XX:ActiveProcessorCount=2','-Xmx384m','-XX:+UseSerialGC')
& "$JavaHome/bin/javac" -J-XX:ActiveProcessorCount=2 -J-Xmx160m -proc:none --release 21 -d $work.FullName "$PSScriptRoot/Verify-VoxelImage.java"
if($LASTEXITCODE){throw 'Could not build the independent voxel checker'}
$seen=@{}
$images=@{}
$rows=foreach($t in $trials | Where-Object round -eq 2){
    if($t.block -cnotmatch '^[1-9][0-9]?$' -or $t.version -cnotmatch '^(none|0\.1\.(?:[6789]|10)|opcodes|prefixes)$'){
        throw 'Unknown survey participant'
    }
    $arm="$($t.block)-$($t.version)"
    if($seen[$arm]){throw "Repeated $arm"}
    $seen[$arm]=$true
    $dir="$folder/$arm"
    if(!(Test-Path -LiteralPath "$dir/trials/2/complete" -PathType Leaf)){throw "Incomplete $arm"}
    $store="$dir/config/fastdfucodecs"
    $files=@(foreach($version in 1,2){
        if(Test-Path -LiteralPath "$store/voxel-v$version.bin"){Get-Item -LiteralPath "$store/voxel-v$version.bin"}
    })
    if($t.version -eq 'none'){
        if($files.Count -or [long]$t.cache_after_bytes){throw 'Unmodded run created a voxel file'}
        continue
    }
    $expected=if($t.version -in '0.1.9','0.1.10'){2}else{1}
    if($files.Count -ne 1 -or $files[0].Name -cne "voxel-v$expected.bin" -or
            ($files[0].Attributes -band [IO.FileAttributes]::ReparsePoint) -or $files[0].Length -ne [long]$t.cache_after_bytes){
        throw "Wrong image for $arm"
    }
    $file=$files[0].FullName
    $sha=(Get-FileHash -LiteralPath $file).Hash
    if($sha -cne $t.cache_after_sha256){throw "Changed image in $arm"}
    $key="$expected/$sha"
    if(!$images.ContainsKey($key)){
        $result=& "$JavaHome/bin/java" @flags -cp $work.FullName VerifyVoxelImage $file --records
        if($LASTEXITCODE -or $result -cnotmatch "^FDVX-v$expected crc32c=ok entries=([1-9]\d*) voxels=([1-9]\d*) duplicates=0 bitErrors=0 boundErrors=0 records_sha256=([0-9A-F]{64}) errors=0$"){
            throw "Independent recomputation failed for $arm. $result"
        }
        $images[$key]=@([long]$Matches[1],[long]$Matches[2],$Matches[3])
        if((Get-FileHash -LiteralPath $file).Hash -cne $sha){throw "Changed during audit in $arm"}
    }
    [pscustomobject]@{block=$t.block;version=$t.version;format=$expected;sha256=$sha;
        entries=$images[$key][0];voxels=$images[$key][1];records_sha256=$images[$key][2];bit_errors=0;bound_errors=0;duplicates=0}
}
if(!$images.Count -or $trials.Count -ne 2*$seen.Count){throw 'Missing final images or incomplete survey'}
$rows|Export-Csv -LiteralPath "$output/voxel-checks.csv" -Encoding utf8NoBOM
"Verified $(@($rows).Count) images across $($images.Count) distinct SHA-256 digests. All cells and bounds matched."
