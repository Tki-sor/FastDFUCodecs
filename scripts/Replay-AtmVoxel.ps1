# Replay real cached joins offline. Only the input image is copied into a fresh working directory.
# Use JDK 21+ and the same 1.21.1 NeoForge JAR that created the image. Requires no game installation.
param(
    [Parameter(Mandatory)][string]$Image,
    [Parameter(Mandatory)][string]$ModJar,
    [Parameter(Mandatory)][string]$JavaHome,
    [string]$OutputCsv,
    [ValidateRange(0,32)][int]$Pairs=0,
    [ValidateRange(0,2)][int]$ImageFormat=0,
    [switch]$GridRuns
)
$ErrorActionPreference='Stop'
$source=Get-Item -LiteralPath $Image
$mod=Get-Item -LiteralPath $ModJar
$java=(Get-Item -LiteralPath "$JavaHome/bin/java.exe").FullName
$javac=(Get-Item -LiteralPath "$JavaHome/bin/javac.exe").FullName
if ($source.PSIsContainer -or $source.Length -lt 16 -or $source.Length -gt 64MB) { throw 'Expected a 16 B to 64 MiB cache image' }
if ($OutputCsv) {
    $target=$ExecutionContext.SessionState.Path.GetUnresolvedProviderPathFromPSPath($OutputCsv)
    if ([IO.Path]::GetExtension($target) -ne '.csv' -or (Test-Path -LiteralPath $target)) { throw 'Choose a new .csv path' }
}
$root=Join-Path $PSScriptRoot "../build/atm014/replay/$([guid]::NewGuid().ToString('N'))"
$work=(New-Item -ItemType Directory -Path $root).FullName
New-Item -ItemType Directory -Path "$work/config/fastdfucodecs" | Out-Null
if(!$ImageFormat){$ImageFormat=if($source.Name -eq 'voxel-v2.bin'){2}else{1}}
$copy="$work/config/fastdfucodecs/voxel-v$ImageFormat.bin"
$inputHash=(Get-FileHash -LiteralPath $source.FullName).Hash
$modHash=(Get-FileHash -LiteralPath $mod.FullName).Hash
Copy-Item -LiteralPath $source.FullName -Destination $copy
if ((Get-FileHash -LiteralPath $copy).Hash -cne $inputHash) { throw 'Copy differs from source' }
Push-Location -LiteralPath $work
try {
    $sources=@("$PSScriptRoot/Replay-AtmVoxel.java")
    $main='ReplayAtmVoxel'
    if($GridRuns){
        $sources+="$PSScriptRoot/Replay-GridRuns.java"
        $main='ReplayGridRuns'
        if(!$Pairs){$Pairs=4}
    }
    & $javac -J-XX:ActiveProcessorCount=2 -J-Xmx192m -proc:none -cp $mod.FullName -d classes @sources
    if ($LASTEXITCODE) { throw 'Replay compilation failed' }
    $results=& $java -XX:ActiveProcessorCount=2 -Xms128m -Xmx512m "-Dreplay.format=$ImageFormat" -cp "classes;$($mod.FullName)" $main $Pairs
    if ($LASTEXITCODE) { throw 'Replay or validation failed' }
    $rows=@(Import-Csv -LiteralPath 'pairs.csv')
    if (($Pairs -and $rows.Count -ne 2*$Pairs) -or (!$Pairs -and $rows.Count -notin 2,4,6,8) -or
        !($results -match 'mismatches=0$')) { throw 'Incomplete replay' }
    if ((Get-FileHash -LiteralPath $source.FullName).Hash -cne $inputHash -or
        (Get-FileHash -LiteralPath $copy).Hash -cne $inputHash -or
        (Get-FileHash -LiteralPath $mod.FullName).Hash -cne $modHash) { throw 'Changed archive or image' }
    if ($OutputCsv) {
        [void][IO.Directory]::CreateDirectory([IO.Path]::GetDirectoryName($target))
        [IO.File]::Copy("$work/pairs.csv",$target,$false)
    }
    $summary=@(
        "jvm=$((Get-Item -LiteralPath $java).VersionInfo.ProductVersion) jar_sha256=$modHash"
        "image_bytes=$($source.Length) image_sha256=$inputHash"
        if($GridRuns){'One pass visits every stored key once. Cold traversal vs. runs with fallback. Image I/O, reset and verification excluded.'}
        else{'One pass visits every stored key once. Post-mapping loop and hit path only. Image I/O, reset and verification excluded.'}
        $results
    )
    $summary | Set-Content -LiteralPath 'summary.txt' -Encoding utf8NoBOM
} finally { Pop-Location }
# Restore the caller's directory before downstream commands resolve relative paths.
$summary
if (!$OutputCsv) { Get-Content -LiteralPath "$work/pairs.csv" }
