param(
    [Parameter(Mandatory)] [string] $Mc,
    [Parameter(Mandatory)] [ValidateSet('dry','packs','disabled','packs-off')] [string] $Mode,
    [Parameter(Mandatory)] [string] $Log
)
$ErrorActionPreference = 'Stop'
$lines = Get-Content -LiteralPath $Log
if (!($lines -match 'Initialized ') -or ($Mode -ne 'disabled' -and !($lines -match '\[fabric-probe\] PASS'))) {
    throw "Missing initialization or probe result in $Log"
}
if ($Mode -in 'disabled','packs-off') {
    if (!($lines -match 'enabled=false merge=false plan=false threshold=256') -or
            ($lines -match '\[fastdfucodecs\] (transformed|adapter=|hot |recognized|bypass|ap4 .*\b[A-Z_]+=[1-9])')) {
        throw "Unexpected activity while disabled in $Log"
    }
    $summary = @($lines -match '\[fastdfucodecs\] ap4 ') | Select-Object -Last 1
    foreach ($name in 'JSON_READER','JSON_COMPACT','CRI_HIT','CRI_MISS','CRI_SKIP','SUPPORT_GRID','SUPPORT_FALLBACK') {
        if (!$summary -or $summary -notmatch " $name=0\b") { throw "Missing disabled $name in $Log" }
    }
    return
}

# Dry runs load DFU and the shape classes. The pack loader brings in JSON and criteria.
$expected = @(
    'com.mojang.serialization.Codec'
    'com.mojang.serialization.codecs.RecordCodecBuilder'
    'com.mojang.serialization.codecs.RecordCodecBuilder$Instance'
    'com.mojang.serialization.codecs.RecordCodecBuilder$Instance$7'
)
if ($Mc -eq '1.21.1') {
    $game = @('class_249','class_263','class_5431$2','class_5431$3')
    if ($Mode -eq 'packs') { $game += 'class_3298','class_4309','class_3503','class_7655','class_175' }
} else {
    $game = @('world.phys.shapes.CubeVoxelShape','world.phys.shapes.SliceShape',
        'world.level.block.SupportType$2','world.level.block.SupportType$3')
    if ($Mode -eq 'packs') {
        $game += 'server.packs.resources.Resource','tags.TagLoader'
        if ($Mc -eq '26.1.2') {
            $game += 'server.packs.resources.SimpleJsonResourceReloadListener','advancements.Criterion'
        } else {
            # In 26.4 the pack fixture loads TagLoader but never loads SimpleJsonResourceReloadListener.
            $game += 'advancements.triggers.Criterion'
        }
    }
}
$expected += $game | ForEach-Object { "net.minecraft.$_" }
$actual = @($lines -match '\[fastdfucodecs\] transformed ' -replace '^.*\[fastdfucodecs\] transformed ', '')
if ($actual.Count -ne $expected.Count -or (Compare-Object $expected $actual -CaseSensitive)) {
    throw "Unexpected transform set in $Log. Found $($actual -join ', ')"
}
if (!($lines -match 'enabled=true merge=true plan=true threshold=256') -or ($lines -match '\[fastdfucodecs\] bypass') -or
        !($lines -match ' hot net\.minecraft\.') -or !($lines -match ' EXECUTED=[1-9]') -or
        !($lines -match ' MERGED=[1-9]') -or !($lines -match ' LINK_FAILED=0 ') -or
        !($lines -match ' SUPPORT_GRID=[1-9]') -or !($lines -match ' SUPPORT_FALLBACK=[1-9]')) {
    throw "Missing optimizer activity in $Log"
}
if ($Mode -eq 'packs') {
    $previous = @{ JSON_READER = 0; CRI_HIT = 0; SUPPORT_GRID = 0 }
    foreach ($phase in 'after-load-before-lookup','resource-reload-1','resource-reload-2') {
        $snapshot = @($lines -match "\[packs\] $phase ")
        if ($snapshot.Count -ne 1) { throw "Missing or duplicate $phase in $Log" }
        foreach ($name in 'JSON_READER','CRI_HIT','SUPPORT_GRID') {
            $mustGrow = $phase -eq 'after-load-before-lookup' -or $name -eq 'CRI_HIT' -or
                $Mc -eq '1.21.1' -or ($Mc -eq '26.1.2' -and $name -eq 'JSON_READER')
            if ($snapshot[0] -notmatch " $name=(\d+)" -or [long]$Matches[1] -lt $previous[$name] -or
                    ($mustGrow -and [long]$Matches[1] -eq $previous[$name])) {
                throw "Unexpected $name count at $phase in $Log"
            }
            $previous[$name] = [long]$Matches[1]
        }
    }
}
