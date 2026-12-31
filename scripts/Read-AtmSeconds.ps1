# One row per version and block, in seconds. Only completed two-launch
# surveys with world entry and reload have the necessary endpoints.
param([Parameter(Mandatory)][string]$Report)
$ErrorActionPreference='Stop'
Set-StrictMode -Version Latest
$culture=[Globalization.CultureInfo]::InvariantCulture
function ConvertTo-AtmSeconds([string]$Milliseconds) {
    if($Milliseconds -cnotmatch '^[0-9]+(?:[.][0-9]{1,3})?$'){throw 'Missing or invalid millisecond endpoint'}
    $x=[decimal]::Parse($Milliseconds,$culture)
    if($x -le 0){throw 'Expected a positive duration'}
    return $x/1000D
}

$all=@(Import-Csv -LiteralPath (Join-Path $Report 'trials.csv'))
if(!$all.Count){throw 'Empty survey'}
$byKey=@{}
foreach($r in $all){
    if($r.block -cnotmatch '^[1-9][0-9]*$' -or $r.round -cnotmatch '^[12]$' -or
        $r.version -cnotmatch '^(?:none|0[.]1[.][1-9][0-9]?)$'){throw 'Unexpected block, round, or version'}
    $key="$($r.block)/$($r.version)/$($r.round)"
    if($byKey.ContainsKey($key)){throw "Duplicate trial $key"}
    $byKey[$key]=$r
}
$versions=@($all.version | Sort-Object -Unique -Property {if($_ -eq 'none'){-1}else{[int]$_.Split('.')[-1]}})
$blocks=@($all.block | Sort-Object -Unique -Property {[int]$_})
$rows=foreach($block in $blocks){
    foreach($version in $versions){
        $a=$byKey["$block/$version/1"]
        $b=$byKey["$block/$version/2"]
        if(!$a -or !$b){throw "Incomplete trial pair in block $block for $version"}
        $first=ConvertTo-AtmSeconds $a.menu_ms
        $second=ConvertTo-AtmSeconds $b.menu_ms
        $visible=ConvertTo-AtmSeconds $b.world_present_ms
        $ready=ConvertTo-AtmSeconds $b.entered_ms
        $server=ConvertTo-AtmSeconds $b.reload_server_ms
        $client=ConvertTo-AtmSeconds $b.reload_client_ms
        if($visible -gt $ready -or $server -gt $client){throw 'Stage exceeds enclosing duration'}
        [pscustomobject]@{
            block=$block
            version=$version
            first_menu_s=$first.ToString('F6',$culture)
            second_menu_s=$second.ToString('F6',$culture)
            world_visible_s=$visible.ToString('F6',$culture)
            entry_ready_s=$ready.ToString('F6',$culture)
            server_reload_s=$server.ToString('F6',$culture)
            client_reload_s=$client.ToString('F6',$culture)
            second_plus_entry_s=($second+$ready).ToString('F6',$culture)
            second_plus_entry_plus_reload_s=($second+$ready+$client).ToString('F6',$culture)
        }
    }
}
$rows
