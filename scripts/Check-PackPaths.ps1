# Verify the exact resource join using the two supported releases. No launches or changes to game files.
param(
    [Parameter(Mandatory)][string]$Libraries,
    [Parameter(Mandatory)][string]$Jdk21,
    [Parameter(Mandatory)][string]$Jdk25,
    [string]$ModJar="$PSScriptRoot/../build/libs/fastdfucodecs-0.1.10-experimental+1.21.1-neoforge.jar",
    [string]$Merged="$PSScriptRoot/../game-tests/build/1.21.1-neoforge/moddev/artifacts/neoforge-21.1.238-merged.jar"
)
$ErrorActionPreference='Stop'
$lib=(Get-Item -LiteralPath $Libraries).FullName
$modules=@("$lib/cpw/mods/securejarhandler/3.0.8/securejarhandler-3.0.8.jar",
    "$lib/org/ow2/asm/asm/9.10.1/asm-9.10.1.jar","$lib/org/ow2/asm/asm-tree/9.10.1/asm-tree-9.10.1.jar")
$guava="$lib/com/google/guava/guava/32.1.2-jre/guava-32.1.2-jre.jar"
$srg="$lib/net/minecraft/client/1.21.1-20240808.144430/client-1.21.1-20240808.144430-srg.jar"
foreach($file in ($modules+@($guava,$srg,$Merged,$ModJar))){
    if(!(Test-Path -LiteralPath $file -PathType Leaf)){throw 'Missing test dependency'}
}
$out=(New-Item -ItemType Directory -Path "$PSScriptRoot/../build/pack-path-$([guid]::NewGuid().ToString('N'))").FullName
$sep=[IO.Path]::PathSeparator
$mods=@('--module-path',($modules -join $sep),'--add-modules','cpw.mods.securejarhandler,org.objectweb.asm,org.objectweb.asm.tree')
$cp=($ModJar,$guava,$out -join $sep)
& "$Jdk21/bin/javac" -J-XX:ActiveProcessorCount=2 -proc:none -encoding UTF-8 @mods -cp $cp -d $out "$PSScriptRoot/CheckPackPaths.java"
if($LASTEXITCODE){throw 'Path check compilation failed'}
"mod_sha256=$((Get-FileHash -LiteralPath $ModJar).Hash)"
foreach($jdk in $Jdk21,$Jdk25){
    foreach($flags in 'fast','verify','off','global-off'){
        $opt=@('-Xmx256m','-XX:ActiveProcessorCount=2','-Dfastdfucodecs.diagnostics=true')
        # SecureJarHandler needs the same two opens as NeoForge's standard launch to create a real volume.
        $opt+=@('--add-opens','java.base/java.lang.invoke=cpw.mods.securejarhandler',
                '--add-opens','java.base/java.util.jar=cpw.mods.securejarhandler')
        if($flags -eq 'verify'){$opt+='-Dfastdfucodecs.verifyPackPaths=true'}
        if($flags -eq 'off'){$opt+='-Dfastdfucodecs.packPaths=false'}
        if($flags -eq 'global-off'){$opt+='-Dfastdfucodecs.enabled=false'}
        $result=& "$jdk/bin/java" @opt @mods -cp $cp CheckPackPaths $srg $Merged
        if($LASTEXITCODE -or $result -cnotmatch 'targets=2 rejected=\d+ checks=\d+ paths=\d+ hit=\d+ comparison=\d+ mismatches=0$'){
            throw "Unexpected result for $flags"
        }
        if(($result -cmatch 'enabled=true') -ne ($flags -in 'fast','verify') -or
           ($result -cmatch 'verify=true') -ne ($flags -eq 'verify')){throw 'Option mismatch'}
        "$flags $result"
    }
}
