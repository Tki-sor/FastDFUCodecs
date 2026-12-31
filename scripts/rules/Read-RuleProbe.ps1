# Export only validated configuration flags, counts and digests of completed diagnostic probes.
param([Parameter(Mandatory)][string[]]$Trial)
$ErrorActionPreference='Stop'
$reference=$null
foreach($path in $Trial){
    $meta=ConvertFrom-StringData (Get-Content -LiteralPath "$path/manifest.txt" -Raw)
    $log=Get-Content -LiteralPath "$path/probe.txt"
    if((Get-Content -LiteralPath "$path/complete" -Raw) -cne 'complete' -or
        $meta.exit_code -cne '0' -or $meta.round -cne '1' -or $meta.private_rulescan -cne 'True' -or
        $meta.version -cnotin 'none','0.1.9','0.1.10' -or $meta.mod_sha256 -cnotmatch '^(none|[A-F0-9]{64})$' -or
        (($meta.version -ceq 'none') -ne ($meta.mod_sha256 -ceq 'none')) -or
        $meta.probe_sha256 -cnotmatch '^[A-F0-9]{64}$' -or $meta.rulescan_sha256 -cnotmatch '^[A-F0-9]{64}$' -or
        $meta.record -cnotin 'False','True' -or $meta.world -cnotin 'False','True' -or
        $meta.rules_off -cnotin 'False','True'){throw 'Expected a complete diagnostic rulescan'}
    $scan=@($log -cmatch '^\d+ rulescan ')
    if($scan.Count -ne 1 -or $scan[0] -cnotmatch '^\d+ rulescan status=ok entries=([1-9]\d{0,3}) tf_mask=7 ids_sha256=([0-9a-f]{64})$'){
        throw 'Missing tree validation or Twilight Forest rules'
    }
    $n=[int]$Matches[1]
    $digest=$Matches[2]
    if($n -lt 3 -or $n -gt 4096){throw 'Invalid rulescan size'}
    $key="$n-$digest-$($meta.rulescan_sha256)-$($meta.probe_sha256)"
    if($reference -and $reference -cne $key){throw 'Rules, order or probe changed between runs'}
    $reference=$key
    $writes=$null
    $counts=@(foreach($line in $log){
        if($line -cmatch '^\d+ stats \[fastdfucodecs\] .*\bRULE_WRITE=(\d+)(?: |$)'){[long]$Matches[1]}
    })
    if($meta.version -ceq '0.1.10'){
        $phases=if($meta.world -ceq 'True'){3}else{1}
        if($counts.Count -ne $phases -or @($counts|Sort-Object -Unique).Count -ne 1){throw 'Missing or changing counter'}
        $writes=$counts[0]
        if($meta.rules_off -ceq 'True' -and $writes -ne 0){throw 'Disabled path was used'}
    }elseif($counts.Count){throw 'Unexpected counter in a control'}
    [pscustomobject][ordered]@{
        version=$meta.version
        mod_sha256=$meta.mod_sha256
        record=$meta.record
        world=$meta.world
        disabled=$meta.rules_off
        entries=$n
        tf_mask=7
        ids_sha256=$digest
        guarded_puts=$writes
        probe_sha256=$meta.probe_sha256
        rulescan_sha256=$meta.rulescan_sha256
    }
}
