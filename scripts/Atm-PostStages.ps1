# One ATM10 startup log per invocation. Run on a complete latest.log after the client has exited.
# The ten intervals boot_to_neo_ms through title_to_done_ms add up to post_bootstrap_ms.
# They are wall-clock windows between markers, sometimes on different threads. They do not
# measure the named mod's own time. Subsequent fields are nested, concurrent or after "Game took".
param([Parameter(Mandatory)][string]$Log,[switch]$UntilMenu,[switch]$IncludeClock)
$ErrorActionPreference = 'Stop'
$markers = [ordered]@{
    boot      = 'Vanilla bootstrap took '
    neo       = 'NeoForge mod loading, version'
    sync      = 'Executing enqueued MI hook tasks for tesseract_api'
    client    = 'Registering material pack for CLIENT_RESOURCES'
    reload    = 'Reloading ResourceManager:'
    models    = 'Dynamic model bakery loading finished,'
    bake      = 'Dynamic model bakery initial baking finished,'
    blocks    = 'minecraft:textures/atlas/blocks.png-atlas'
    particles = 'minecraft:textures/atlas/particles.png-atlas'
    title     = 'screen net.minecraft.client.gui.screens.TitleScreen'
    done      = 'Game took '
}
$detail = [ordered]@{
    cake      = 'CAKE BLOCK CONSTRUCTOR LOADED'
    blocksets = 'Initialized block sets in '
    config    = "Config 'livingthings.json' was successfully loaded."
}
$patterns = @($markers.Values) + @($detail.Values) + @('FastDfuTest ', 'Posting dynamic ModelEvent.ModifyBakingResult',
    '[ModernFix/]:    ', "Mod 'journeymap' took ", 'Embeddings done in ')
$filter = ($patterns | ForEach-Object { [regex]::Escape($_) }) -join '|'
$lines = [IO.File]::ReadAllLines((Get-Item -LiteralPath $Log).FullName) -cmatch $filter
if($UntilMenu){
    $lines=@(foreach($line in $lines){$line;if($line -cmatch 'FastDfuTest \d+ menu$'){break}})
}
$culture = [Globalization.CultureInfo]::InvariantCulture
function Read-AtmPostStamp([string]$Pattern) {
    $hits = @($lines -cmatch $Pattern)
    if ($hits.Count -ne 1 -or $hits[0] -notmatch '(\d\d:\d\d:\d\d\.\d{3})\]') {
        throw "Expected one timestamp for $Pattern in $Log. Check for a rotated or incomplete log."
    }
    [int][TimeSpan]::Parse($Matches[1], $culture).TotalMilliseconds
}
$clock = @{}
foreach ($group in $markers,$detail) {
    foreach ($entry in $group.GetEnumerator()) {
        $clock[$entry.Key] = Read-AtmPostStamp ([regex]::Escape($entry.Value))
    }
}
function Get-AtmPostSpan([string]$Left, [string]$Right) {
    $ms = ($clock[$Right] - $clock[$Left] + 86400000) % 86400000
    if ($ms -gt 3600000) { throw "Unexpected marker order or interval $Left to $Right in $Log" }
    $ms
}
$data = [ordered]@{ post_bootstrap_ms = Get-AtmPostSpan boot done }
$previous = 'boot'
$sum = 0
foreach ($key in $markers.Keys) {
    if ($key -eq 'boot') { continue }
    $duration = Get-AtmPostSpan $previous $key
    $data["$($previous)_to_$($key)_ms"] = $duration
    $sum += $duration
    $previous = $key
}
if ($sum -ne $data.post_bootstrap_ms) { throw "Inconsistent boot-to-menu chronology in $Log" }
$clock.menu = Read-AtmPostStamp 'FastDfuTest \d+ menu$'
if($IncludeClock){$data.menu_local_ms=$clock.menu}
$data.done_to_menu_ms = Get-AtmPostSpan done menu
# These four windows subdivide sync_to_client_ms. Log messages only bracket the work.
$data.sync_to_cake_ms = Get-AtmPostSpan sync cake
$data.cake_to_blocksets_ms = Get-AtmPostSpan cake blocksets
$data.blocksets_to_config_ms = Get-AtmPostSpan blocksets config
$data.config_to_client_ms = Get-AtmPostSpan config client

# Optional per-mod timers. Warnings can disappear below a threshold, hence null rather than zero.
# JourneyMap may post multiple slow task warnings on a fresh game copy.
function Read-AtmPostTimer([string]$Pattern) {
    $values = foreach ($line in $lines) {
        if ($line -cmatch $Pattern) {
            $ms = [double]::Parse($Matches[1], $culture)
            if ($Matches[2] -ceq 's') { $ms *= 1000 }
            $ms
        }
    }
    if ($null -ne $values) { [math]::Round(($values | Measure-Object -Sum).Sum, 3) }
}
$units = '([0-9]+(?:\.[0-9]+)?) (ms|s)\b'
$data.modify_event_ms = Read-AtmPostTimer ('Posting dynamic ModelEvent\.ModifyBakingResult to mods took ' + $units)
foreach ($id in 'modernfix','framedblocks','sfm','create') {
    $data["modify_$($id)_ms"] = Read-AtmPostTimer ("\[ModernFix/\]:\s+$id" + ': ' + $units)
}
$data.journeymap_warned_ms = Read-AtmPostTimer ("Mod 'journeymap' took " + $units + ' to run a deferred task')
$data.embeddings_ms = Read-AtmPostTimer ('Embeddings done in ' + $units)
[pscustomobject]$data
