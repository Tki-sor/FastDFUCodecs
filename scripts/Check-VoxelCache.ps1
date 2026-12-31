# JDK 21. Prepare game-tests 1.21.1 first. Only loads named classes, no game client or server.
param(
    [string]$JavaHome=$env:JAVA_HOME_21,
    [string]$ModDev="$PSScriptRoot/../game-tests/build/1.21.1-neoforge/moddev",
    [string]$ModJar='build/libs/fastdfucodecs-0.1.10-experimental+1.21.1-neoforge.jar',
    [switch]$BaselineOnly,
    [switch]$ConcurrentWriters
)
$ErrorActionPreference='Stop'
Push-Location (Join-Path $PSScriptRoot '..')
try {
    $mod=(Get-Item -LiteralPath $ModJar).FullName
    $game=(Get-Item -LiteralPath $ModDev).FullName
    $runRoot=(New-Item -ItemType Directory -Path "build/voxel-check/$([guid]::NewGuid().ToString('N'))").FullName
    $jars=@($mod, "$game/artifacts/neoforge-21.1.238.jar") + (Get-Content "$game/gameTestServerLegacyClasspath.txt")
    $cp=($jars -join ';')
    $sha=(Get-FileHash -LiteralPath $mod).Hash
    "jar=$([IO.Path]::GetFileName($mod)) sha256=$sha"
    & "$JavaHome/bin/javac.exe" -J-XX:ActiveProcessorCount=2 -J-Xmx256m -proc:none -cp $cp -d "$runRoot/classes" scripts/Measure-Join.java scripts/Check-VoxelCache.java
    if($LASTEXITCODE){throw 'Fixture compilation failed'}

    function Invoke-VoxelCheck([string]$Mode, [string]$Folder) {
        $flags=@('-XX:ActiveProcessorCount=2','-Xmx256m','-Dfastdfucodecs.diagnostics=true')
        if ($Mode -eq 'off') { $flags+='-Dfastdfucodecs.voxelCache=false' }
        Push-Location -LiteralPath $Folder
        try {
            $line=& "$JavaHome/bin/java.exe" @flags -cp "$runRoot/classes;$cp" net.minecraft.world.phys.shapes.CheckVoxelCache $Mode 2> "$runRoot/$Mode.err"
            if ($LASTEXITCODE) {
                Get-Content "$runRoot/$Mode.err" | Write-Host
                throw "Failure in $Mode"
            }
            $result=@($line | Where-Object {$_ -like "case=$Mode *"})
            if ($result.Count -ne 1 -or $result[0] -notmatch 'mismatches=0 .*sha256=([0-9a-f]{64})$') {
                throw "Missing output for $Mode"
            }
            if ($Mode -notin 'cold','changed','baseline' -and $Matches[1] -ne $script:reference) {
                throw "Grid digests differ in $Mode"
            }
            if ($Mode -eq 'cold') { $script:reference=$Matches[1] }
            $result[0]
        } finally {Pop-Location}
    }

    $regular=(New-Item -ItemType Directory -Path "$runRoot/regular").FullName
    if($BaselineOnly) {
        Invoke-VoxelCheck 'baseline' $regular
        return
    }
    $file='config/fastdfucodecs/voxel-v2.bin'
    Invoke-VoxelCheck 'cold' $regular
    $image=[IO.File]::ReadAllBytes("$regular/$file")
    if ($image.Length -lt 64) {throw 'Missing cache payload'}
    $coldHash=(Get-FileHash -LiteralPath "$regular/$file").Hash
    "cold_bytes=$($image.Length) cold_sha256=$coldHash"
    Invoke-VoxelCheck 'warm' $regular
    $before=(Get-FileHash -LiteralPath "$regular/$file").Hash
    Invoke-VoxelCheck 'off' $regular
    if ((Get-FileHash -LiteralPath "$regular/$file").Hash -ne $before) {throw 'Cache changed when disabled'}
    foreach ($mode in 'changed','corrupt','truncated','blocked') {
        $root=(New-Item -ItemType Directory -Path "$runRoot/$mode").FullName
        if ($mode -eq 'blocked') {
            # Occupy a directory component with a regular file.
            [IO.File]::WriteAllText("$root/config",'unchanged')
        } else {
            New-Item -ItemType Directory -Path "$root/config/fastdfucodecs" | Out-Null
            $bytes=$image.Clone()
            if ($mode -eq 'corrupt') {
                $mid=[int]($bytes.Length/2)
                $bytes[$mid]=$bytes[$mid] -bxor 0x80
            }
            if ($mode -eq 'truncated') { $bytes=[byte[]]$bytes[0..30] }
            [IO.File]::WriteAllBytes("$root/$file",$bytes)
        }
        Invoke-VoxelCheck $mode $root
        if ($mode -eq 'blocked' -and [IO.File]::ReadAllText("$root/config") -cne 'unchanged') {
            throw 'Cache modified a blocking file'
        }
    }
    if ($ConcurrentWriters) {
        # Two JVMs share a working directory. A third one must read the resulting file successfully.
        $shared=(New-Item -ItemType Directory -Path "$runRoot/parallel-writes").FullName
        $flags=@('-XX:ActiveProcessorCount=1','-Xmx256m','-Dfastdfucodecs.diagnostics=true','-cp',
            ('"'+$runRoot+'/classes;'+$cp+'"'),'net.minecraft.world.phys.shapes.CheckVoxelCache','writer')
        $jobs=foreach ($index in 1,2) {
            Start-Process -FilePath "$JavaHome/bin/java.exe" -WindowStyle Hidden -WorkingDirectory $shared -ArgumentList $flags -RedirectStandardError "$runRoot/writer-$index.err" -RedirectStandardOutput "$runRoot/writer-$index.log" -PassThru
        }
        foreach ($job in $jobs) {
            $job.WaitForExit()
            if ($job.ExitCode) { throw 'Concurrent writer failed' }
        }
        $outputs=@(Get-Content "$runRoot/writer-1.log","$runRoot/writer-2.log" | Where-Object {$_ -like 'case=writer *'})
        if ($outputs.Count -ne 2 -or ($outputs -notlike "*mismatches=0 *sha256=$script:reference")) { throw 'Check parallel grids' }
        if (Get-ChildItem -LiteralPath "$shared/config/fastdfucodecs" -Filter '*.tmp') {throw 'Temporary files remain'}
        $outputs
        $written=Get-Item -LiteralPath "$shared/$file"
        "output_bytes=$($written.Length) output_sha256=$((Get-FileHash -LiteralPath $written.FullName).Hash) no_stale_temp=true"
        Invoke-VoxelCheck 'warm' $shared
    }
    if ((Get-FileHash -LiteralPath $mod).Hash -ne $sha) { throw 'Mod JAR changed' }
} finally { Pop-Location }
