# Synthetic only. Accept interleaved complete pairs and reject partial or mixed-mode runs.
$ErrorActionPreference='Stop'
$root=(New-Item -ItemType Directory -Path "$PSScriptRoot/../build/prefix-probe-$([guid]::NewGuid().ToString('N'))").FullName
$basic='[fastdfu-opcodes] cached opcode names for Mixin 0.16.4+0.8.7'
$p='[fastdfu-prefixes] totals configs=453 scans=68714 negative=67200 mismatches=0'
$t='[fastdfu-targets] totals configs=453 checks=67110 negative=65900 mismatches=0 fallback=2'
$ok=0
$negative=0
foreach($mode in 'filter','verify'){
    $v=$mode -eq 'verify'
    $other=if($v){'filter'}else{'verify'}
    $pr="[fastdfu-prefixes] registered mode=$mode"
    $pt="[fastdfu-prefixes] transformed mode=$mode"
    $tr="[fastdfu-targets] registered mode=$mode"
    $reader="[fastdfu-targets] transformed role=reader mode=$mode"
    $writer="[fastdfu-targets] transformed role=writer mode=$mode"
    $headers=@($basic,$pr,$tr,$pt,$writer,$reader)
    $pass=$headers+@($p,$t)
    $samples=@{}
    $samples.good=$pass
    $samples.pair=$headers+@($p,$p.Replace('453','480'),$t,$t.Replace('453','480'))
    $samples.reverse=$headers+@($t,$p)
    $samples.sameCount=$pass+@($t,$p)
    $samples.wrong=$pass+$pt.Replace($mode,$other)
    $samples.register=$pass+$pr.Replace($mode,$other)
    $samples.repeat=$pass+$pt
    $samples.duplicateOpcode=$pass+$basic
    $samples.mix=$pass+'[fastdfu-prefixes] unchanged reason=module'
    $samples.opcodeRejected=$pass+'[fastdfu-opcodes] unchanged: unrecognized Mixin code'
    $samples.writerRejected=$pass+'[fastdfu-targets] unchanged reason=config'
    $samples.mismatch=$headers+@($p.Replace('mismatches=0','mismatches=1'),$t)
    $samples.targetMismatch=$headers+@($p,$t.Replace('mismatches=0','mismatches=1'))
    $samples.empty=$headers
    $samples.noPrefix=$headers+$t
    $samples.noTarget=$headers+$p
    $samples.extraGroup=$pass+$t
    $samples.badGroup=$headers+@($p,$t.Replace('453','480'))
    $samples.malformed=$headers+@($p.Replace('scans=68714','scans=-1'),$t)
    $samples.badFallback=$headers+@($p,$t.Replace('fallback=2','fallback=-2'))
    $samples.toomany=$headers+@($p.Replace('scans=68714','scans=67199'),$t)
    $samples.toomanyTargets=$headers+@($p,$t.Replace('checks=67110','checks=65899'))
    $samples.excessChecks=$headers+@($p,$t.Replace('checks=67110','checks=68715'))
    $samples.zero=$headers+@($p.Replace('negative=67200','negative=0'),$t)
    $samples.targetZero=$headers+@($p,$t.Replace('negative=65900','negative=0'))
    $samples.partial=$pass+'[fastdfu-targets] total'
    foreach($i in 0..5){
        $samples["missing$i"]=@($pass | Where-Object {$_ -cne $headers[$i]})
    }
    foreach($i in 1..5){
        $samples["mixedMode$i"]=@($pass | ForEach-Object {
            if($_ -ceq $headers[$i]){$_.Replace($mode,$other)}else{$_}
        })
    }
    foreach($k in $samples.Keys){
        $d=(New-Item -ItemType Directory -Path "$root/$mode-$k").FullName
        $samples[$k] | Set-Content -LiteralPath "$d/stderr.log"
        '' | Set-Content -LiteralPath "$d/console.log"
        $bad=$false
        try{$result=& "$PSScriptRoot/Read-AtmPrefixes.ps1" -Trial $d -Verify:$v}catch{$bad=$true}
        if($k -in 'good','pair','reverse','sameCount'){
            $g=if($k -in 'pair','sameCount'){2}else{1}
            $pskip=if($v){0}else{67200*$g}
            $tskip=if($v){0}else{65900*$g}
            if($bad -or $result.mode -cne $mode -or $result.snapshots -ne $g -or
                    $result.scans -ne 68714*$g -or $result.negatives -ne 67200*$g -or
                    $result.skipped -ne $pskip -or $result.targets -ne 67110*$g -or
                    $result.targetNegatives -ne 65900*$g -or $result.targetSkipped -ne $tskip -or
                    $result.targetFallback -ne 2*$g){throw "Incorrect $mode $k"}
            $ok++
        }elseif(!$bad){throw "Allowed $mode $k"}else{$negative++}
    }
}
"good=$ok rejected=$negative"
