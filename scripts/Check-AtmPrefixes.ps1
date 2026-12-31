# Use the experiment's packaged agent. Tests run in separate JVMs without a client.
param(
    [Parameter(Mandatory)][string]$Libraries,
    [Parameter(Mandatory)][string]$Java21,
    [Parameter(Mandatory)][string]$Java25,
    [string]$Agent="$PSScriptRoot/../build/optional/fastdfu-prefixes-0.1.10-experimental.jar"
)
$ErrorActionPreference='Stop'
$agentFile=(Get-Item -LiteralPath $Agent).FullName
$libs=(Get-Item -LiteralPath $Libraries).FullName
$asm=@('asm','asm-tree','asm-analysis','asm-commons','asm-util')|ForEach-Object {
    (Get-Item -LiteralPath "$libs/org/ow2/asm/$_/9.10.1/$_-9.10.1.jar").FullName
}
$base=(New-Item -ItemType Directory -Path "$PSScriptRoot/../build/early-$([guid]::NewGuid().ToString('N'))").FullName
$mixin=(Get-Item -LiteralPath "$libs/net/fabricmc/sponge-mixin/0.16.4+mixin.0.8.7/sponge-mixin-0.16.4+mixin.0.8.7.jar").FullName
$cp=(@($agentFile)+$asm)-join [IO.Path]::PathSeparator
$hash=(Get-FileHash -LiteralPath $agentFile).Hash
"Results in $base"
& "$Java21/bin/javac" -J-XX:ActiveProcessorCount=1 -J-Xmx192m -proc:none --release 21 -encoding UTF-8 -cp $cp -d "$base/classes" "$PSScriptRoot/CheckPrefix.java" "$PSScriptRoot/CheckEarly.java" *> "$base/compile.log"
if($LASTEXITCODE){Get-Content "$base/compile.log" -Tail 12;throw 'Fixture compilation failed'}
$flags=@('-Xverify:all','-Xmx192m','-XX:ActiveProcessorCount=1','-XX:+UseSerialGC','-XX:TieredStopAtLevel=1')
foreach($ver in '21','25'){
    $jdk=if($ver -eq '21'){$Java21}else{$Java25}
    $java=(Get-Item -LiteralPath "$jdk/bin/java.exe").FullName
    $full=(@("$base/classes",$cp) -join [IO.Path]::PathSeparator)
    $trace="$base/$ver-compare.log"
    & $java @flags '-Datmtiming.observe=true' -cp $full dev.fastdfu.prefix.CheckPrefix $mixin *> $trace
    if($LASTEXITCODE){Get-Content -LiteralPath $trace -Tail 18;throw 'Differential failure'}
    $lines=Get-Content -LiteralPath $trace
    # Corruption is deliberate only in one snapshot of each layer. Both must
    # retain original behavior, report exactly two mismatches and reject no hit.
    $bad=@($lines -cmatch '\[fastdfu-(prefixes|targets)\] totals .* mismatches=[1-9]')
    if(!($lines -cmatch "^jdk=$ver .* mismatches=0 injected_mismatches_reported=2 target_injected=2 modified_definition=ok fallback=ok ") -or
       $bad.Count -ne 2 -or
       !($bad -cmatch '\[fastdfu-prefixes\] totals configs=2 scans=6 negative=4 mismatches=2\s*$') -or
       !($bad -cmatch '\[fastdfu-targets\] totals configs=2 checks=2 negative=2 mismatches=2 fallback=0\s*$') -or
       !($lines -cmatch '\[fastdfu-targets\] totals configs=\d+ checks=[1-9]\d* negative=[1-9]\d* mismatches=0') -or
       !($lines -cmatch 'totals configs=\d+ scans=\d+ negative=[1-9]\d* mismatches=0')){
        throw "Incomplete counters $ver"
    }
    $lines -cmatch '^jdk='
    foreach($case in 'no-core','no-tree','other-loader'){
        $file="$base/$ver-$case.log"
        $inputs=@("$base/classes",$agentFile)
        if($case -ne 'no-core'){$inputs+=$asm[0]}
        if($case -eq 'other-loader'){$inputs+=$asm[1]}
        $fixture=$inputs -join [IO.Path]::PathSeparator
        & $java @flags -cp $fixture dev.fastdfu.prefix.CheckEarly $mixin $case $asm[0] *> $file
        $reason=if($case -eq 'other-loader'){'asm-loader'}else{'unavailable'}
        if($LASTEXITCODE -or !(Select-String -LiteralPath $file -SimpleMatch "fallback=$case mismatches=0" -Quiet) -or
                !(Select-String -LiteralPath $file -SimpleMatch "unchanged reason=$reason" -Quiet)){
            Get-Content -LiteralPath $file -Tail 12
            throw "$ver $case fallback failed"
        }
        "$ver $case passed"
    }
    foreach($mode in 'filter','verify','disabled','noasm'){
        $file="$base/$ver-$mode.log"
        $opts=@("-javaagent:$agentFile")
        if($mode -eq 'verify'){$opts+=@('-Dfastdfucodecs.verifyPrefixes=true','-DconfigFirst=true')}
        if($mode -eq 'disabled'){$opts+='-Dfastdfucodecs.enabled=false'}
        if($mode -eq 'noasm'){
            & $java @flags @opts -version *> $file
        }else{
            & $java @flags @opts -cp $full dev.fastdfu.prefix.CheckEarly $mixin *> $file
        }
        if($LASTEXITCODE){Get-Content -LiteralPath $file -Tail 12;throw "$ver $mode failed"}
        $lines=Get-Content -LiteralPath $file
        if($mode -ne 'noasm' -and !($lines -cmatch "^jdk=$ver .* mismatches=0")){throw 'Unexpected assertion output'}
        if($mode -in 'filter','verify'){
            foreach($marker in @("[fastdfu-prefixes] transformed mode=$mode",
                                 "[fastdfu-targets] transformed role=reader mode=$mode",
                                 "[fastdfu-targets] transformed role=writer mode=$mode",
                                 '[fastdfu-opcodes] cached opcode names for Mixin 0.16.4+0.8.7')){
                if(@($lines -ceq $marker).Count -ne 1){throw "Missing or duplicate transform $marker"}
            }
            if($lines -cmatch '\[fastdfu-(targets|prefixes|opcodes)\] unchanged'){throw 'Unexpected fallback'}
        }
        if($mode -in 'disabled','noasm' -and ($lines -cmatch 'transformed mode|transformed role|cached opcode names')){throw 'Unexpected transform'}
        "$ver $mode passed"
    }
}
if((Get-FileHash -LiteralPath $agentFile).Hash -cne $hash){throw 'Agent changed'}
"Verified SHA256=$hash"
