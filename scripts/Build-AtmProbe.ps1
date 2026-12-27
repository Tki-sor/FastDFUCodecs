param([Parameter(Mandatory)][string]$JavaHome, [switch]$Inventory, [switch]$Wrappers, [switch]$Survey)
$ErrorActionPreference='Stop'
Push-Location (Join-Path $PSScriptRoot '..')
try {
    $game = 'game-tests/build/1.21.1-neoforge/moddev'
    $cp = @("$game/artifacts/neoforge-21.1.238.jar", (Get-Content "$game/gameTestServerLegacyClasspath.txt" -Raw).Trim().Replace("`r","").Replace("`n",";")) -join ';'
    $out = if ($Inventory) { 'build/atm/inventory-probe' } else { 'build/atm/probe' }
    $src = if ($Inventory) { 'scripts/AtmInventory.java' } else { 'scripts/AtmProbe.java' }
    $jar = if ($Inventory) { 'build/atm/inventory.jar' } else { 'build/atm/timer.jar' }
    if ($Survey) {
        if ($Inventory -or $Wrappers) { throw 'Choose a single probe' }
        $out='build/atm/observe-probe'
        $jar='build/atm/observe.jar'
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
    if (!$Inventory) { $sources += 'scripts/AtmMetrics.java','scripts/AtmRecipeCheck.java' }
    if (!$Inventory) { $sources += 'scripts/AtmMerryCheck.java','scripts/AtmModelCheck.java' }
    if ($Wrappers) { $sources += 'scripts/AtmWrapperCheck.java' }
    & "$JavaHome/bin/javac.exe" -J-XX:ActiveProcessorCount=2 -proc:none -cp $cp -d $out @sources
    if ($LASTEXITCODE) {throw 'Failed to compile timer'}
    & "$JavaHome/bin/jar.exe" --create --file $jar --date=2025-01-01T00:00:00Z -C $out .
    if ($LASTEXITCODE) {throw 'Failed to pack timer'}
} finally { Pop-Location }
