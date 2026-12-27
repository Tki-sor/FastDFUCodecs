# Always run in a fresh game directory. Launcher files, credentials and unrelated worlds are excluded.
param(
    [Parameter(Mandatory)][string]$Instance,
    [Parameter(Mandatory)][string]$Destination,
    [string]$Save,
    [switch]$MenuOnly
)
$ErrorActionPreference='Stop'
$source = (Get-Item -LiteralPath $Instance).FullName
$game = [IO.Path]::GetFullPath($Destination)
if ((Test-Path -LiteralPath $game) -or $game.StartsWith("$source\",[StringComparison]::OrdinalIgnoreCase)) {
    throw 'Use a new directory outside the original game'
}
if (!$MenuOnly) {
$worlds = @(Get-ChildItem -LiteralPath "$source/saves" -Directory | Where-Object {
    (!$Save -or $_.Name -ceq $Save) -and (Test-Path -LiteralPath "$($_.FullName)/level.dat")
})
if ($worlds.Count -ne 1) { throw 'Specify a single world directory name with -Save' }
$world = $worlds[0]
}
$dirs = @('mods','config','defaultconfigs','datapacks','kubejs','moonlight-global-datapacks',
          'resourcepacks','shaderpacks','dynamic-data-pack-cache','dynamic-resource-pack-cache',
          'fancymenu_data','libraries-integratedscripting','local','moddata','patchouli_books','ESM',
          'blueprints','little_big_redstone','justzoom_instance_data')
New-Item -ItemType Directory -Path $game | Out-Null
function Copy-AtmFolder([string]$from,[string]$to) {
    if (!(Test-Path -LiteralPath $from)) { return }
    $inputDir = Get-Item -LiteralPath $from
    if ($inputDir.LinkType -or (Get-ChildItem -LiteralPath $from -Attributes ReparsePoint -Recurse -Force | Select-Object -First 1)) {
        throw 'Refusing links inside copied data'
    }
    & robocopy.exe $from $to /E /MT:4 /R:1 /W:1 /XJ /NFL /NDL /NJH /NJS /NP /XF session.lock | Out-Null
    if ($LASTEXITCODE -ge 8) { throw "Copy failed for $from" }
}
foreach ($dir in $dirs) { Copy-AtmFolder "$source/$dir" "$game/$dir" }
if ($MenuOnly) {
    'menu only' | Set-Content -LiteralPath "$game/.fastdfu-menu" -Encoding ascii
} else {
Copy-AtmFolder $world.FullName "$game/saves/benchmark"
if ((Get-FileHash -LiteralPath "$($world.FullName)/level.dat").Hash -ne
    (Get-FileHash -LiteralPath "$game/saves/benchmark/level.dat").Hash) { throw 'World copy mismatch' }
}
if (Get-ChildItem -LiteralPath "$game/mods" -Filter '*fastdfucodecs*.jar') {throw 'The source already has a FastDFU version'}
$options = Get-Content -LiteralPath "$source/options.txt" -Encoding utf8
$options = $options -replace '^pauseOnLostFocus:.*','pauseOnLostFocus:false' -replace '^fullscreen:.*','fullscreen:false' -replace '^soundCategory_master:.*','soundCategory_master:0.0'
$options | Set-Content -LiteralPath "$game/options.txt" -Encoding utf8NoBOM
'fastdfu benchmark' | Set-Content -LiteralPath "$game/.fastdfu-test" -Encoding ascii
"Copied $(@(Get-ChildItem -LiteralPath "$game/mods" -Filter '*.jar').Count) top-level JARs, menu-only=$MenuOnly"
