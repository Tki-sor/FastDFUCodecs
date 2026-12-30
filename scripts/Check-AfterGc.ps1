# Run only the standalone test, in a new and limited JVM for each option.
param([Parameter(Mandatory)][string]$Java21,[Parameter(Mandatory)][string]$Java25)
$ErrorActionPreference='Stop'
$dir=New-Item -ItemType Directory -Path "$PSScriptRoot/../build/post-gc-$([guid]::NewGuid().ToString('N'))"
& "$Java21/bin/javac" -J-XX:ActiveProcessorCount=1 -proc:none --release 21 -encoding UTF-8 -d $dir.FullName "$PSScriptRoot/AtmAfterGc.java" "$PSScriptRoot/Check-AfterGc.java"
if($LASTEXITCODE){throw 'Post-check observer test compilation failed'}
foreach($jdk in $Java21,$Java25){
    foreach($mode in 'ordinary','DisableExplicitGC','ExplicitGCInvokesConcurrent'){
        $argsList=@('-Xmx96m','-XX:+UseG1GC','-XX:ActiveProcessorCount=2','-XX:TieredStopAtLevel=1')
        if($mode -ne 'ordinary'){$argsList+="-XX:+$mode"}
        & "$jdk/bin/java" @argsList -cp $dir.FullName fastdfuprobe.atm.CheckAfterGc ($mode -eq 'ordinary')
        if($LASTEXITCODE){throw "$mode did not meet collection expectations"}
    }
}
