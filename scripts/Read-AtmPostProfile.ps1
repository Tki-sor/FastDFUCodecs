# Run after timed experiments. Raw recordings, game data and full class lists stay local.
param([Parameter(Mandatory)][string]$Root,[Parameter(Mandatory)][string]$JavaHome,
    [ValidateSet(5,6)][int]$NewPatch=5,
    [string]$OutputDirectory=(Join-Path $PSScriptRoot "../docs/evidence/0.1.$NewPatch"))
$ErrorActionPreference='Stop'
$local=New-Item -ItemType Directory -Force -Path "$PSScriptRoot/../build/atm01$NewPatch/analysis"
New-Item -ItemType Directory -Force -Path $OutputDirectory | Out-Null
$symbols=@('TOTAL','net.minecraft.resources.ResourceLocation.validPathChar',
    'org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable',
    'net.minecraft.world.phys.shapes.Shapes.joinUnoptimized','net.minecraft.world.phys.shapes.VoxelShape.optimize',
    'net.minecraft.world.phys.shapes.BitSetDiscreteVoxelShape.fastdfu$join',
    'com.mamailes.merrymaking.util.MMHShapes.combineShapes','dev.fastdfu.ShapeBatch.combine',
    'net.neoforged.neoforge.registries.GameData.postRegisterEvents',
    'cpw.mods.modlauncher.ClassTransformer.transform','org.spongepowered.asm.util.Bytecode.getOpcodeName',
    'org.spongepowered.asm.mixin.transformer.MixinConfig.hasMixinsFor','org.objectweb.asm.ClassReader.readCode',
    'net.neoforged.neoforge.client.ClientHooks.onModifyBakingResult',
    'net.minecraft.client.resources.model.ModelManager.loadModels',
    'org.embeddedt.modernfix.neoforge.dynresources.ModelBakeEventHelper.<init>',
    'org.embeddedt.modernfix.neoforge.dynresources.ModelBakeEventHelper$DynamicModelEntrySet$1.next',
    'org.embeddedt.modernfix.neoforge.dynresources.ModelLocationBuilder.generateForBlock',
    'net.minecraft.server.packs.PathPackResources.listPath','net.caffeinemc.mods.sodium.client.util.color.ColorSRGB.linearToSrgb',
    'cpw.mods.niofs.union.UnionFileSystem.byteChannel','jdk.GCPhasePause')
$events=@()
$stages=@()
$geometry=$null
$rows=foreach ($v in ($NewPatch-1)..$NewPatch) {
    $d="$Root/diag$v"
    $manifest=Get-Content "$d/manifest.txt"
    $log=Get-Content "$d/probe.txt"
    $sha=(Get-FileHash "$PSScriptRoot/../build/libs/fastdfucodecs-0.1.$v-experimental+1.21.1-neoforge.jar").Hash
    if($manifest -cnotcontains "mod_sha256=$sha" -or $manifest -cnotcontains 'record=True menu_only=True reloads=1'){throw 'Not a diagnostic copy'}
    $test=@(($log -match '^\d+ merry ')-replace '^\d+ ','')
    if($test.Count -ne 1 -or $test[0] -notmatch 'orderChanges=0 sharedShapes=0 sharedAxisArrays=0 sharedGrids=0 cells=\d+ sha256=[0-9a-f]{64}$'){throw 'Geometry not fully checked'}
    if($geometry -and $geometry -cne $test[0]){throw 'Mismatched geometry'}
    $geometry=$test[0]
    $events+="version=0.1.$v jar_sha256=$sha jfr_sha256=$((Get-FileHash "$d/client.jfr").Hash)"
    $events+=@($log -match '^\d+ (merry |model |menu$|cache |stats )')
    $stage=& "$PSScriptRoot/Atm-PostStages.ps1" -Log "$d/logs/latest.log"
    $stages+=($stage | Select-Object @{name='version';expression={"0.1.$v"}},*)
    $result=& "$JavaHome/bin/java.exe" '-Xmx1024m' '-XX:ActiveProcessorCount=3' "$PSScriptRoot/AtmPostProfile.java" "$d/client.jfr" "$d/logs/latest.log" "$local/diag$v.csv"
    if ($LASTEXITCODE -or $result -ne "post_ms=$($stage.post_bootstrap_ms)") {throw "Profile error $v"}
    Import-Csv "$local/diag$v.csv" | Where-Object { $_.metric -in 'cpu','alloc_B','path_object_B','wait_ms' -and $_.method -cin $symbols } |
        Select-Object @{name='version';expression={"0.1.$v"}},thread,metric,method,value
}
$stages|Export-Csv "$OutputDirectory/profile-stages.csv" -Encoding utf8NoBOM
$events|Set-Content "$OutputDirectory/diagnostics.txt" -Encoding utf8NoBOM
$rows|Export-Csv "$OutputDirectory/profile.csv" -Encoding utf8NoBOM
$rows|Where-Object {$_.metric -eq 'path_object_B' -or ($_.metric -eq 'cpu' -and $_.method -match 'MMHShapes|ShapeBatch')}
