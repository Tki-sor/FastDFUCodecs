# Cumulative counters for explicit diagnostic processes. Does not publish log messages or file paths.
param(
    [Parameter(Mandatory)][string]$Trial,
    [Parameter(Mandatory)][ValidateSet('baseline','before-arena','full-check','release',
        'prefix-check','prefix-active','variant-check')][string]$Label
)
$ErrorActionPreference='Stop'
$m=ConvertFrom-StringData (Get-Content -LiteralPath "$Trial/manifest.txt" -Raw)
if($m.version -notin '0.1.8','0.1.9','0.1.10','prefixes' -or $m.record -cne 'True' -or $m.exit_code -ne '0' -or
        $m.mod_sha256 -cnotmatch '^[A-F0-9]{64}$' -or $m.probe_sha256 -cnotmatch '^[A-F0-9]{64}$' -or
        $m.agent_sha256 -cnotmatch '^(none|[A-F0-9]{64})$' -or $m.world -cnotin 'False','True' -or
        (Get-Content -LiteralPath "$Trial/complete" -Raw) -cne 'complete'){throw 'Expected a completed instrumented client'}
$log=Get-Content -LiteralPath "$Trial/probe.txt"
[string[]]$phases=if($m.world -ceq 'True'){'menu','ready','reload_client'}else{'menu'}
$columns=('JSON_READER JSON_COMPACT SUPPORT_GRID JOIN_OR JOIN_DISK_HIT JOIN_MEMORY_HIT JOIN_STORED MERRY_BUILD '+
    'MERRY_COPY MODEL_REUSE MODEL_BUILD REGISTRY_FACTORY REGISTRY_INVOKE JEI_RECIPE_ROWS JEI_RECIPE_KEYS '+
    'JEI_STRING_FAST GRID_RUNS INVENTORY_INDEX INVENTORY_FALLBACK MENU_SLOT EMPTY_MAP EMPTY_RESTORE EMPTY_GEMS JEI_GROUPS '+
    'RECIPE_TABLES RECIPE_DENSE_WORDS RECIPE_PAGES RECIPE_PAGE_WORDS RECIPE_MARK_CHECK RECIPE_READ_CHECK '+
    'RECIPE_MISMATCH SLOT_HIT SLOT_STORE SLOT_VERIFIED SLOT_MISMATCH TOOLTIP_VERIFIED TOOLTIP_MISMATCH '+
    'MIP_CHECKED MIP_MISMATCH RULE_WRITE PACK_PATH PACK_PATH_FALLBACK PACK_PATH_CHECK PACK_PATH_MISMATCH').Split(' ')
$at=0
$phase=$null
$last=$null
$rows=foreach($line in $log){
    if($line -cmatch '^\d+ (menu|ready|reload_client)( |$)'){
        if($phase -or $at -ge $phases.Count -or $phases[$at] -cne $Matches[1]){throw 'Unexpected stage order'}
        $phase=$Matches[1]
    }elseif($line -cmatch '^\d+ stats \[fastdfucodecs\] ap4 (.*)$'){
        if(!$phase){throw 'Counters outside a checkpoint'}
        $numbers=@{}
        foreach($pair in $Matches[1].Split(' ')){
            if($pair -cnotmatch '^([A-Z0-9_]+)=(\d+)$' -or $numbers.ContainsKey($Matches[1])){throw 'Unexpected counter'}
            $numbers[$Matches[1]]=[long]$Matches[2]
        }
        $row=[ordered]@{label=$Label;version=$m.version;phase=$phase;mod_sha256=$m.mod_sha256;
            agent_sha256=$m.agent_sha256;probe_sha256=$m.probe_sha256}
        foreach($name in $columns){
            $n=$numbers[$name]
            if($null -ne $n){
                if(($name.EndsWith('_MISMATCH') -and $n) -or ($last -and $n -lt $last[$name])){
                    throw "Mismatch or backwards counter $name"
                }
            }
            $row[$name]=$n
        }
        $last=$numbers
        $phase=$null
        $at++
        [pscustomobject]$row
    }elseif($line -cmatch '^\d+ (inventory_error|failed|diagnostics) '){throw 'Failed client verification'}
}
if($at -ne $phases.Count -or $phase -or !$last.JOIN_OR -or !$last.JOIN_STORED -or
    !($log -cmatch ' hook BitSetDiscreteVoxelShape fastdfu\$join=true$')){throw 'Incomplete recorded stages'}
if($m.verify_models -ceq 'True' -and (!$last.MIP_CHECKED -or
    !($log -cmatch ' model_set .* missing=0 extra=0 differentPositions=0 beforeAssets=0$'))){throw 'Failed model checks'}
if($m.verify -ceq 'True' -and (!$last.TOOLTIP_VERIFIED -or ($m.version -in '0.1.9','0.1.10' -and
    (!$last.SLOT_VERIFIED -or $last.SLOT_VERIFIED -ne $last.SLOT_HIT)))){throw 'Missing tooltip or slot checks'}
if($m.verify_pack_paths -ceq 'True' -and (!$last.PACK_PATH -or $last.PACK_PATH -ne $last.PACK_PATH_CHECK -or
    !$last.ContainsKey('PACK_PATH_MISMATCH') -or $last.PACK_PATH_MISMATCH)){throw 'Resource path checks incomplete'}
if($m.verify_arena -ceq 'True' -and (!$last.RECIPE_TABLES -or !$last.RECIPE_MARK_CHECK)){throw 'Missing arena check'}
$rows
