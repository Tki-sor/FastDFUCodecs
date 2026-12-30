param(
    [Parameter(Mandatory)][string]$JavaHome,
    [switch]$Inventory, [switch]$Wrappers, [switch]$Survey, [switch]$AfterGc,
    [string]$ModDev="$PSScriptRoot/../game-tests/build/1.21.1-neoforge/moddev"
)
$ErrorActionPreference='Stop'
Push-Location (Join-Path $PSScriptRoot '..')
try {
    $game = (Get-Item -LiteralPath $ModDev).FullName
    $cp = @("$game/artifacts/neoforge-21.1.238.jar", (Get-Content "$game/gameTestServerLegacyClasspath.txt" -Raw).Trim().Replace("`r","").Replace("`n",";")) -join ';'
    $out = if ($Inventory) { 'build/atm/inventory-probe' } else { 'build/atm/probe' }
    $src = if ($Inventory) { 'scripts/AtmInventory.java' } else { 'scripts/AtmProbe.java' }
    $jar = if ($Inventory) { 'build/atm/inventory.jar' } else { 'build/atm/timer.jar' }
    if ($Survey) {
        if ($Inventory -or $Wrappers) { throw 'Choose a single probe' }
        $out='build/atm/observe-probe'
        $jar='build/atm/observe.jar'
    }
    if ($AfterGc) {
        if (!$Survey) {throw 'Use -Survey -AfterGc for the post-check observer'}
        $out='build/atm/aftergc-probe'
        $jar='build/atm/aftergc.jar'
        $staged=New-Item -ItemType Directory -Force -Path 'build/atm/aftergc-src'
        $body=Get-Content -LiteralPath $src -Encoding utf8 -Raw
        $src="$staged/AtmProbe.java"
        $anchor='hooks(); mc.stop(); return;'
        if([regex]::Matches($body,[regex]::Escape($anchor)).Count -ne 2){throw 'Expected the two final exit points'}
        $body.Replace($anchor,'hooks(); log(AtmAfterGc.capture()); mc.stop(); return;') |
            Set-Content -LiteralPath $src -Encoding utf8NoBOM
    }
    if ($Wrappers) {
        if ($Inventory) {throw 'Choose only one diagnostic'}
        $out='build/atm/wrapper-probe'
        $jar='build/atm/wrapper.jar'
        $staged=New-Item -ItemType Directory -Force -Path 'build/atm/wrapper-src'
        $body=Get-Content -LiteralPath $src -Encoding utf8 -Raw
        $src="$staged/AtmProbe.java"
        $body.Replace('log("model " + AtmModelCheck.verify())','log("wrappers " + AtmWrapperCheck.verify())') |
            Set-Content -LiteralPath $src -Encoding utf8NoBOM
    }
    New-Item -ItemType Directory -Force "$out/META-INF" | Out-Null
    @'
modLoader="javafml"
loaderVersion="[4,)"
license="All Rights Reserved"
[[mods]]
modId="fastdfuatmprobe"
version="1.0.0"
displayName="Fast DFU Client Timer"
'@ | Set-Content "$out/META-INF/neoforge.mods.toml" -Encoding ascii
    $sources = @($src)
    if (!$Inventory) {
        $sources += 'scripts/AtmMetrics.java'
        if ($AfterGc) {
            & ./scripts/crafting/Write-CraftingCheck.ps1 -OutputDirectory $staged.FullName
            $sources += "$staged/AtmRecipeCheck.java",'scripts/crafting/CraftingTrace.java'
        } else {
            $sources += 'scripts/AtmRecipeCheck.java'
        }
    }
    if (!$Inventory) { $sources += 'scripts/AtmMerryCheck.java','scripts/AtmModelCheck.java' }
    if ($Wrappers) { $sources += 'scripts/AtmWrapperCheck.java' }
    if ($AfterGc) { $sources += 'scripts/AtmAfterGc.java' }
    & "$JavaHome/bin/javac.exe" -J-XX:ActiveProcessorCount=2 -proc:none -cp $cp -d $out @sources
    if ($LASTEXITCODE) {throw 'Failed to compile timer'}
    & "$JavaHome/bin/jar.exe" --create --file $jar --date=2025-01-01T00:00:00Z -C $out .
    if ($LASTEXITCODE) {throw 'Failed to pack timer'}
} finally { Pop-Location }
