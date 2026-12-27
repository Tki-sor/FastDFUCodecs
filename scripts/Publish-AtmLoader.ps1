# Publish only location-free data after all clients have exited.
param(
    [Parameter(Mandatory)][string]$Root,
    [ValidateRange(1,16)][int]$Pairs=6,
    [string]$OutputDirectory=(Join-Path $PSScriptRoot '../docs')
)
$ErrorActionPreference='Stop'
$out=Join-Path $OutputDirectory 'evidence/0.1.6'
New-Item -ItemType Directory -Path $out -Force|Out-Null
$dirs=@()
$probe=(Get-FileHash -LiteralPath "$PSScriptRoot/../build/atm/timer.jar").Hash
$probeRows=@()
$rows=foreach($pair in 1..$Pairs){
  foreach($version in '0.1.5','0.1.6'){
    $jar="$PSScriptRoot/../build/libs/fastdfucodecs-$version-experimental+1.21.1-neoforge.jar"
    $digest=(Get-FileHash -LiteralPath $jar).Hash
    $dir=Join-Path $Root "$pair-$version"
    $dirs+=$dir
    $before=0
    $identity=$null
    foreach($round in 1,2){
        $trial="$dir/trials/$round"
        $s=Import-Csv -LiteralPath "$trial/summary.csv"
        $m=Get-Content -LiteralPath "$trial/manifest.txt"
        $log=Get-Content -LiteralPath "$trial/probe.txt"
        $argsHash=($m -like 'args_sha256=*') -join ''
        if (!$identity){$identity=$argsHash}
        if ($m -cnotcontains 'exit_code=0' -or $m -cnotcontains 'record=False menu_only=True reloads=1' -or
            $m -cnotcontains "mod_sha256=$digest" -or $m -cnotcontains "probe_sha256=$probe" -or
            !$identity -or $argsHash -cne $identity -or $s.mod_sha256 -cne $digest -or $s.probe_sha256 -cne $probe -or
            $s.round -ne $round -or $log -cnotcontains "$($s.menu_ms) menu" -or [int]$s.hooks -ne 8 -or
            [long]$s.cache_before_bytes -ne $before -or [long]$s.cache_after_bytes -lt 16 -or
            ($log -match '^\d+ (stats|failed|open|merry)\b')){throw "Inconsistent trial $version $round"}
        $model=@($log -match '^\d+ model ')
        if($model.Count -ne 1 -or $m -notcontains 'post_menu_inventory=True' -or
           !(Test-Path -LiteralPath "$trial/model-types.gz") -or [int]$model[0].Split(' ')[0] -le [int]$s.menu_ms){
            throw 'Missing post-menu model inventory'
        }
        $item=[ordered]@{pair=$pair;round=$round;version=$version}
        foreach($token in ($model[0].Split(' ') | Select-Object -Skip 2)){
            $key,$value=$token.Split('=')
            if($key -cnotmatch '^[a-zA-Z]+$' -or $value -cnotmatch '^[a-f0-9]+$'){throw 'Unexpected model field'}
            $item[$key]=$value
        }
        if ([int]$item.generated -le 0 -or $item.generated -ne $item.states -or $item.stateCountDifferences -ne '0'){throw 'Invalid model counts'}
        $probeRows+=[pscustomobject]$item
        $before=[long]$s.cache_after_bytes
        $counter=@($log -match '^\d+ cache ')
        if ($counter.Count -ne 1){throw 'Missing cache details'}
        $fields=[ordered]@{pair=$pair;round=$round;version=$version;start=$s.start;java=$s.java;mod_sha256=$digest;probe_sha256=$probe}
        foreach($key in 'menu_ms','loader_ms','pre_bootstrap_ms','bootstrap_ms','probe_constructor_ms','hooks','cache_before_bytes','cache_after_bytes') {
            $fields[$key]=[long]$s.$key
        }
        $fields.cache_after_sha256=$s.cache_after_sha256
        foreach($key in 'loaded','stored','disk','memory','misses','diskCells','memoryCells','readUs') {
            if($counter[0] -notmatch " $key=(\d+)\b"){throw "Missing cache counter $key"}
            $fields[$key]=[long]$Matches[1]
        }
        if (($round -eq 1 -and ($fields.loaded -or $fields.disk -or !$fields.stored)) -or
            ($round -gt 1 -and (!$fields.loaded -or !$fields.disk))){throw "Unexpected cache state $trial"}
        $post=& "$PSScriptRoot/Atm-PostStages.ps1" -Log "$trial/latest.log"
        if($post.post_bootstrap_ms -ne [long]$s.post_bootstrap_ms){throw "Phase discrepancy $trial"}
        foreach ($prop in $post.PSObject.Properties){ $fields[$prop.Name]=$prop.Value }
        [pscustomobject]$fields
    }
    if((Get-FileHash -LiteralPath "$dir/config/fastdfucodecs/voxel-v1.bin").Hash -cne $s.cache_after_sha256){throw 'Cache changed'}
  }
}
$rows=@($rows|Sort-Object {[DateTimeOffset]$_.start})
if(@($rows.java|Sort-Object -Unique).Count -ne 1){throw 'Different Java versions'}
$idx=0
$diff=foreach($pair in 1..$Pairs){
  foreach($round in 1,2) {
    $two=@($rows | Where-Object {$_.pair -eq $pair -and $_.round -eq $round})
    $expected=if(($pair+$round)%2 -eq 0){'0.1.5'}else{'0.1.6'}
    if($two.Count -ne 2 -or $two[0].version -ne $expected -or $two[0].start -ne $rows[$idx].start -or $two[1].start -ne $rows[$idx+1].start){
        throw "Unexpected order $pair $round"
    }
    $idx+=2
    $a,$b=($two | Sort-Object version)
    $fields=[ordered]@{pair=$pair;round=$round;first=$expected}
    foreach ($key in $a.PSObject.Properties.Name | Where-Object {$_ -like '*_ms'}){
        $fields[$key]=if ($null -ne $a.$key -and $null -ne $b.$key) {[math]::Round($a.$key-$b.$key,3)}
    }
    [pscustomobject]$fields
  }
}
& "$PSScriptRoot/Check-AtmPack.ps1" -GameDir $dirs -Csv "$out/packs.csv"|Out-Null
$rows|Export-Csv -LiteralPath "$out/trials.csv" -Encoding utf8NoBOM
$diff|Export-Csv -LiteralPath "$out/pairs.csv" -Encoding utf8NoBOM
$probeRows|Export-Csv -LiteralPath "$out/models.csv" -Encoding utf8NoBOM
foreach ($key in $probeRows[0].PSObject.Properties.Name | Where-Object {$_ -notin 'pair','round','version'}) {
    $unique=@($probeRows.$key|Sort-Object -Unique).Count
    if ($unique -ne 1){Write-Warning "Inspect $key with $unique distinct results"}
}
$tpl=Get-Content -LiteralPath "$PSScriptRoot/AtmLoaderReport.html" -Raw -Encoding utf8
$json=($rows|ConvertTo-Json -AsArray -Depth 3 -Compress).Replace('<','\u003c')
$tpl.Replace('__LOADER_DATA__',$json)|Set-Content -LiteralPath "$OutputDirectory/atm-loader.html" -Encoding utf8NoBOM
$diff|Format-Table pair,round,first,menu_ms,post_bootstrap_ms,neo_to_sync_ms,bake_to_blocks_ms
