# Compare the two 1.21.1 NeoForge jars on JDK 21 in separate JVMs. Run from the project root
# after .\gradlew.bat build, with the previous release JAR extracted to a separate directory.
# .\scripts\Compare-Costs.ps1 -JavaHome $env:JAVA_HOME_21 -OldJar 'build/previous-012/fastdfucodecs-0.1.2-experimental+1.21.1-neoforge.jar'
# The link probe uses the same instrumented DFU classes from patchDfu8Plan in both tests.
# This measures JVM-local setup costs only. It does not run a Minecraft session.
param(
    [Parameter(Mandatory)][string]$OldJar,
    [string]$NewJar='build/libs/fastdfucodecs-0.1.3-experimental+1.21.1-neoforge.jar',
    [string]$OutputCsv='build/startup013/startup-cost-final.csv',
    [string]$JavaHome=$env:JAVA_HOME,
    [string]$GradleHome=$env:GRADLE_USER_HOME
)
$ErrorActionPreference='Stop'
$test='build/startup013'
$java=Join-Path $JavaHome 'bin/java.exe'
$javac=Join-Path $JavaHome 'bin/javac.exe'
if (!$GradleHome) { $GradleHome=Join-Path $HOME '.gradle' }
$cache=Join-Path $GradleHome 'caches/modules-2/files-2.1'
$dependencies=@(
    'com.mojang/datafixerupper/8.0.16','com.google.code.gson/gson/2.10.1',
    'com.google.guava/guava/32.1.2-jre','it.unimi.dsi/fastutil/8.5.12',
    'org.slf4j/slf4j-api/2.0.9','com.google.guava/failureaccess/1.0.1',
    'net.fabricmc/sponge-mixin/0.15.2+mixin.0.8.7','org.ow2.asm/asm/9.8','org.ow2.asm/asm-tree/9.8'
)
$depLibs=foreach ($id in $dependencies) {
    $n=$id.Split('/')
    $file=Get-ChildItem -Path "$cache/$id" -Recurse -Filter "$($n[1])-$($n[2]).jar" | Select-Object -First 1
    if (!$file) { throw "Missing dependency $id" }
    $file.FullName
}
$patch='build/patched/8.0.16/plan'
if (!(Test-Path -LiteralPath "$patch/com/mojang/serialization/Codec.class")) { throw 'Run the build including patchDfu8Plan first' }
$new=(Get-Item -LiteralPath $NewJar).FullName
$old=(Get-Item -LiteralPath $OldJar).FullName
$newHash=(Get-FileHash -LiteralPath $new).Hash
$oldHash=(Get-FileHash -LiteralPath $old).Hash
$cp=(@($new) + $depLibs) -join ';'
New-Item -ItemType Directory -Force -Path $test | Out-Null
& $javac -proc:none -cp $cp -d "$test/probe" src/test/java/dev/fastdfu/test/StartupCosts.java
if ($LASTEXITCODE) { throw 'Error compiling probe' }
$results=foreach ($pair in 0..5) {
    foreach ($mode in 'clean','overlap','link') {
        $order=0
        foreach ($label in @("old new","new old")[$pair % 2].Split(' ')) {
            $order++
            $mod=if ($label -eq 'new') { $new } else { $old }
            $runCp="$test/probe;$mod;" + ($depLibs -join ';')
            $flags=@('-XX:ActiveProcessorCount=2','-Xmx192m')
            if ($mode -eq 'link') {
                $runCp="$patch;$runCp"
                $flags+='-Dfastdfucodecs.diagnostics=true'
            }
            $line=& $java @flags -cp $runCp dev.fastdfu.test.StartupCosts $mode $label 2> "$test/cost-run.log"
            if ($LASTEXITCODE -ne 0 -or $line -notmatch "^$mode,$label(,\d+){5}$") {
                Get-Content "$test/cost-run.log" | Write-Host
                throw "Failure $mode $label"
            }
            "$pair,$order,$line"
        }
    }
}
if ($results.Count -ne 36 -or (Get-FileHash -LiteralPath $new).Hash -ne $newHash -or
        (Get-FileHash -LiteralPath $old).Hash -ne $oldHash) { throw 'Incomplete series or changed artifacts' }
@('pair,order,mode,label,elapsed_ns,allocated_B,classes,anchors,link_ns') + $results |
    Set-Content -LiteralPath $OutputCsv -Encoding ascii
$rows=Import-Csv -LiteralPath $OutputCsv
foreach ($group in $rows | Group-Object mode,label) {
    $obj=[ordered]@{case=$group.Name}
    foreach ($f in ('elapsed_ns','allocated_B','classes','anchors','link_ns')) {
        $values=@($group.Group | ForEach-Object { [long]$_.$f } | Sort-Object)
        $n=$values.Count
        $obj[$f]=($values[$n/2-1]+$values[$n/2])/2
    }
    $obj | ConvertTo-Json -Compress
}
"old=$oldHash"
"new=$newHash"
