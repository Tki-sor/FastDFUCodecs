# Offline compatibility tests for the 1.21.1 NeoForge JAR. Never start the launcher.
param(
    [Parameter(Mandatory)][string]$Mods,
    [Parameter(Mandatory)][string]$Libraries,
    [Parameter(Mandatory)][string]$Java21,
    [Parameter(Mandatory)][string]$Java25,
    [string]$ModDev="$PSScriptRoot/../game-tests/build/1.21.1-neoforge/moddev",
    [string]$ModJar="$PSScriptRoot/../build/libs/fastdfucodecs-0.1.10-experimental+1.21.1-neoforge.jar",
    [string]$LegacyJar,
    [ValidateSet('grid','slot','menu','inventory','map','jei','factory','gems','arena','models')][string[]]$Cases=@('grid','slot','menu','inventory','map','jei','factory','gems','arena','models')
)
$ErrorActionPreference='Stop'
$game=(Get-Item -LiteralPath $ModDev).FullName
$modsRoot=(Get-Item -LiteralPath $Mods).FullName
$libs=(Get-Item -LiteralPath $Libraries).FullName
$core=(Get-Item -LiteralPath $ModJar).FullName
$work=(New-Item -ItemType Directory -Path "$PSScriptRoot/../build/compat-$([guid]::NewGuid().ToString('N'))").FullName
"Results in $work"
$main=@('asm','asm-tree','asm-util','asm-commons','asm-analysis')|ForEach-Object {"$libs/org/ow2/asm/$_/9.10.1/$_-9.10.1.jar"}
$mix="$libs/net/fabricmc/sponge-mixin/0.16.4+mixin.0.8.7/sponge-mixin-0.16.4+mixin.0.8.7.jar"
$guava="$libs/com/google/guava/guava/32.1.2-jre/guava-32.1.2-jre.jar"
$fu="$libs/it/unimi/dsi/fastutil/8.5.12/fastutil-8.5.12.jar"
$client="$libs/net/neoforged/neoforge/21.1.259/neoforge-21.1.259-client.jar"
$srg="$libs/net/minecraft/client/1.21.1-20240808.144430/client-1.21.1-20240808.144430-srg.jar"
$merged="$game/artifacts/neoforge-21.1.238-merged.jar"
$legacy=@(Get-Content -LiteralPath "$game/gameTestServerLegacyClasspath.txt"|Where-Object {$_ -and
    (Split-Path -Leaf $_) -notmatch '^(asm(-tree|-commons|-util|-analysis)?-|sponge-mixin-|guava-|fastutil-)'})
$moon="$modsRoot/moonlight-1.21.1-3.7.2-neoforge.jar"
$iron="$modsRoot/irons_spellbooks-1.21.1-3.16.3.jar"
$curios="$modsRoot/curios-neoforge-9.5.1+1.21.1.jar"
$astral="$modsRoot/AstralSorcery-2.0.2.39.jar"
$ferrite="$modsRoot/ferritecore-7.0.3-neoforge.jar"
$starlight="$modsRoot/eternalstarlight-0.9.1+1.21.1+neoforge.jar"
$adAstra="$modsRoot/adastra-1.21.1-1.16.26-neoforge.jar"
$handcrafted="$modsRoot/handcrafted-neoforge-1.21.1-4.0.3.jar"
$resourceful="$modsRoot/resourcefullib-neoforge-1.21-3.0.12.jar"
$neo259="$libs/net/neoforged/neoforge/21.1.259/neoforge-21.1.259-universal.jar"
$apotheosis="$modsRoot/Apotheosis-1.21.1-8.9.0.jar"
$fettle="$modsRoot/fettle-1.21.1-0.1.0.jar"
$modern="$modsRoot/modernfix-neoforge-5.27.26+mc1.21.1.jar"
$files=@($core,$mix,$guava,$fu,$client,$srg,$merged)+$main+$legacy
if($LegacyJar){
    $oldCore=(Get-Item -LiteralPath $LegacyJar).FullName
    if((Get-FileHash -LiteralPath $oldCore).Hash -cne 'B61D0EC0CE5B0E3D38D0F96F5B9D96AE219AA0A03F5B634DC90A9FB0866E64E0'){
        throw 'Expected the 0.1.8 release for the cross-version test'
    }
}
if($Cases -contains 'slot'){$files+=@($moon,$iron,$curios,$astral)}
if($Cases -contains 'map' -or $Cases -contains 'grid'){$files+=$ferrite}
if($Cases -contains 'factory'){$files+=@($starlight,$adAstra,$handcrafted,$resourceful,$neo259)}
if($Cases -contains 'gems'){$files+=$apotheosis}
if($Cases -contains 'arena'){$files+=$fettle}
if($Cases -contains 'models'){$files+=$modern}
if($Cases -contains 'map' -or $Cases -contains 'grid'){
    $lithium=@(Get-ChildItem -LiteralPath $modsRoot -File|Where-Object {$_.Name.EndsWith('lithium-neoforge-0.15.4+mc1.21.1.jar')})
    if($lithium.Count -ne 1){throw 'Expected Lithium 0.15.4'}
    $li=$lithium[0].FullName
}
foreach($file in $files){if(!(Test-Path -LiteralPath $file -PathType Leaf)){throw "Missing $file"}}
$hash=(Get-FileHash -LiteralPath $core).Hash
$pathsep=[IO.Path]::PathSeparator
$apis=@($core,$mix)+$main
$common=$apis+@($fu,$guava)+$legacy
if($Cases -contains 'jei'){
    $ini=Get-Item -LiteralPath "$modsRoot/../config/jei/client/recipe-category-sort-order.ini"
    $archive=[IO.Compression.ZipFile]::OpenRead("$modsRoot/mezz_config-1.21.1-neoforge-0.6.8-standalone.jar")
    $mezz="$work/mezz.jar"
    try{
        $entry=$archive.GetEntry('META-INF/jarjar/mezz_config-1.21.1-neoforge-0.6.8.jar')
        if(!$entry -or $entry.Length -gt 1048576){throw 'Unexpected MezzConfig dependency'}
        [IO.Compression.ZipFileExtensions]::ExtractToFile($entry,$mezz)
    }finally{$archive.Dispose()}
    $common+=$mezz
}
$games=@{'238'=@($merged);'259'=@($client,$srg)}
$sourceFiles=@('Check-Join','CheckGuard','GridStress','Check-Tooltips','Check-Slots','Check-Inventory','Check-MenuCopies','CheckEmptyMap','CheckEmptyMapGate') |
    ForEach-Object {"$PSScriptRoot/$_.java"}
if($Cases -contains 'jei'){$sourceFiles+="$PSScriptRoot/Check-JeiFilter.java"}
if($Cases -contains 'factory'){$sourceFiles+=@("$PSScriptRoot/Check-FactoryLink.java","$PSScriptRoot/CheckStarlight.java","$PSScriptRoot/CheckResourceful.java")}
if($Cases -contains 'gems'){$sourceFiles+="$PSScriptRoot/CheckEmptyGems.java"}
if($Cases -contains 'arena'){$sourceFiles+="$PSScriptRoot/CheckRecipeArena.java"}
if($Cases -contains 'models'){$sourceFiles+=@("$PSScriptRoot/Check-ModelVariants.java","$PSScriptRoot/Check-ModelSet.java")}
if($Cases -contains 'grid'){$sourceFiles+="$PSScriptRoot/CheckBorrowedGrid.java"}
if($LegacyJar -and $Cases -contains 'grid'){$sourceFiles+="$PSScriptRoot/CheckLegacyGrid.java"}
$compile=(New-Item -ItemType Directory "$work/classes").FullName
$jc=@('-J-XX:ActiveProcessorCount=1','-J-XX:+UseSerialGC','-J-XX:TieredStopAtLevel=1','-J-Xmx256m','-proc:none','--release','21','-encoding','UTF-8')
& "$Java21/bin/javac" @jc -cp (($common+@($merged)) -join $pathsep) -d $compile @sourceFiles *> "$work/compile.log"
if($LASTEXITCODE){Get-Content -LiteralPath "$work/compile.log" -Tail 24;throw 'Compatibility harness compilation failed'}
$flags=@('-Xverify:all','-Xmx256m','-XX:+UseSerialGC','-XX:ActiveProcessorCount=1','-XX:TieredStopAtLevel=1')
$diagnostics=@('-Dfastdfucodecs.diagnostics=true')
$prefix='dev.fastdfu.transform'
function Invoke-CompatibilityTest {
    param([string]$Name,[string]$MainClass,[string[]]$Classpath,[string[]]$Options=@(),[string[]]$Arguments=@(),[string]$GridImage)
    $folder=(New-Item -ItemType Directory -Path "$work/$ver-$Name").FullName
    if($GridImage){
        $cache=New-Item -ItemType Directory -Path "$folder/config/fastdfucodecs" -Force
        Copy-Item -LiteralPath $GridImage -Destination "$cache/voxel-v2.bin"
    }
    $cp=(@($compile)+$Classpath) -join $pathsep
    Push-Location -LiteralPath $folder
    try{
        & "$jdk/bin/java" @flags @Options -cp $cp $MainClass @Arguments *> result.log
        if($LASTEXITCODE){Get-Content -LiteralPath result.log -Tail 20;throw "$ver $Name failed"}
        $digest=(Get-FileHash -LiteralPath result.log).Hash
        "$ver $Name passed $digest"
    }finally{Pop-Location}
}
function New-InvalidFixture([string]$Name,[string]$Class){
    $base="$work/$Name"
    $path="$base/$Class.class"
    New-Item -ItemType Directory -Path (Split-Path -Parent $path) -Force|Out-Null
    [IO.File]::WriteAllText($path,'invalid test-only fixture')
    return $base
}
$badGame=New-InvalidFixture 'game' 'net/minecraft/core/component/PatchedDataComponentMap'
$badMap=New-InvalidFixture 'map' 'it/unimi/dsi/fastutil/objects/Reference2ObjectArrayMap'
$badTag=New-InvalidFixture 'tag' 'net/minecraft/tags/TagKey'
$badGems=New-InvalidFixture 'gems' 'dev/shadowsoffire/apotheosis/socket/SocketedGems'
$badAccessor=New-InvalidFixture 'accessor' 'malte0811/ferritecore/mixin/accessors/DiscreteVSAccess'
$badIndex=New-InvalidFixture 'fettle-index' 'com/tkisor/fettle/recipe/RecipeIndex'
$badType=New-InvalidFixture 'fettle-type' 'com/tkisor/fettle/recipe/RecipeIndex$TypeIndex'
$badProvider=New-InvalidFixture 'provider' 'cn/leolezury/eternalstarlight/neoforge/platform/ESNeoPlatform$NeoForgeRegistrationProvider'
$badChild=New-InvalidFixture 'child' 'com/teamresourceful/resourcefullib/common/registry/ResourcefulRegistryChild'
$badRoot=New-InvalidFixture 'root' 'com/teamresourceful/resourcefullib/common/registry/neoforge/NeoForgeResourcefulRegistry'
$badDeferred=New-InvalidFixture 'deferred' 'net/neoforged/neoforge/registries/DeferredRegister'
foreach($ver in '21','25'){
    $jdk=if($ver -eq '21'){$Java21}else{$Java25}
    $actual=& "$jdk/bin/java" '-XshowSettings:properties' -version 2>&1|Out-String
    if($actual -notmatch "java.specification.version = $ver\b"){throw "Expected Java $ver"}
    if($Cases -contains 'factory'){
        $factoryCp=$apis+@($starlight,$adAstra,$handcrafted,$resourceful,$neo259)
        Invoke-CompatibilityTest 'starlight' "$prefix.CheckStarlight" $factoryCp @() $starlight
        Invoke-CompatibilityTest 'starlight-absent' "$prefix.CheckStarlight" $apis @() 'unavailable'
        Invoke-CompatibilityTest 'starlight-damaged' "$prefix.CheckStarlight" (@($badProvider)+$factoryCp) @() 'unavailable'
        $resourcefulTest="$prefix.CheckResourceful"
        Invoke-CompatibilityTest 'resourceful' $resourcefulTest $factoryCp @() $modsRoot
        Invoke-CompatibilityTest 'resourceful-absent' $resourcefulTest ($apis+@($adAstra,$handcrafted,$neo259)) @() 'unavailable'
        Invoke-CompatibilityTest 'resourceful-child' $resourcefulTest (@($badChild)+$factoryCp) @() 'unavailable'
        Invoke-CompatibilityTest 'resourceful-root' $resourcefulTest (@($badRoot)+$factoryCp) @() 'unavailable'
        Invoke-CompatibilityTest 'resourceful-deferred' $resourcefulTest (@($badDeferred)+$factoryCp) @() 'unavailable'
        Invoke-CompatibilityTest 'resourceful-off' $resourcefulTest $factoryCp @('-Dfastdfucodecs.resourcefulFactories=false') 'unavailable'
        Invoke-CompatibilityTest 'resourceful-factories-off' $resourcefulTest $factoryCp @('-Dfastdfucodecs.registryFactories=false') 'unavailable'
        Invoke-CompatibilityTest 'factories' CheckFactoryLink $factoryCp @() $modsRoot
    }
    if($Cases -contains 'models'){
        Invoke-CompatibilityTest 'model-variants' CheckModelVariants ($common+@($modern)) $diagnostics
        Invoke-CompatibilityTest 'model-set' CheckModelSet ($common+@($modern)) $diagnostics
    }
    if($Cases -contains 'arena'){
        $arenaTest="$prefix.CheckRecipeArena"
        $arenaCp=$apis+@($fettle)
        Invoke-CompatibilityTest 'arena' $arenaTest $arenaCp $diagnostics
        Invoke-CompatibilityTest 'arena-verify' $arenaTest $arenaCp ($diagnostics+'-Dfastdfucodecs.verifyRecipeArena=true') 'verify'
        Invoke-CompatibilityTest 'arena-missing' $arenaTest $apis @() 'missing'
        Invoke-CompatibilityTest 'arena-bad-index' $arenaTest (@($badIndex)+$arenaCp) @() 'missing'
        Invoke-CompatibilityTest 'arena-bad-type' $arenaTest (@($badType)+$arenaCp) @() 'missing'
    }
    if($Cases -contains 'gems'){
        $gemTest="$prefix.CheckEmptyGems"
        $gemBase=$apis+@($guava)
        $gemCp=$gemBase+@($apotheosis)
        Invoke-CompatibilityTest 'gems' $gemTest $gemCp @() 'measure'
        Invoke-CompatibilityTest 'gems-check' $gemTest $gemCp $diagnostics
        Invoke-CompatibilityTest 'gems-absent' $gemTest $gemBase @() 'absent'
        Invoke-CompatibilityTest 'gems-damaged' $gemTest (@($badGems)+$gemCp) @() 'absent'
        foreach($off in 'enabled=false','emptyGems=false'){
            Invoke-CompatibilityTest "gems-$off" $gemTest $gemCp "-Dfastdfucodecs.$off" 'absent'
        }
    }
    if($Cases -contains 'jei'){
        Invoke-CompatibilityTest 'jei' CheckJeiFilter $common $diagnostics $ini.FullName
        Invoke-CompatibilityTest 'jei-scalar' CheckJeiFilter $common ($diagnostics+'-Dfastdfucodecs.jeiGroups=false') $ini.FullName
    }
    foreach($v in '238','259'){
        $target=$games[$v]
        if($Cases -contains 'grid'){
            Invoke-CompatibilityTest "guard-$v" "$prefix.CheckGuard" ($apis+$target)
            Invoke-CompatibilityTest "guard-ferrite-$v" "$prefix.CheckGuard" ($apis+@($ferrite)+$target) '-Dcheck.ferrite=true'
            Invoke-CompatibilityTest "guard-bad-accessor-$v" "$prefix.CheckGuard" ($apis+@($badAccessor,$ferrite)+$target)
        }
        if($Cases -contains 'menu'){
            Invoke-CompatibilityTest "menu-$v" "$prefix.CheckMenuCopies" ($apis+@($guava)+$target)
        }
        if($Cases -contains 'inventory'){
            $withoutGuava=$apis+$legacy+$target
            Invoke-CompatibilityTest "inventory-$v" "$prefix.CheckInventory" $withoutGuava @('--module-path',$guava,'--add-modules','com.google.common')
        }
        if($Cases -contains 'slot'){
            $modsCp=@($curios,$astral)
            $withSlot=$common+$modsCp+$target
            $extras=@("-Dfixtures.iron=$iron","-Dfixtures.moonlight=$moon",'-Dfastdfucodecs.plan=false','-Dfastdfucodecs.merge=false','-Dfastdfucodecs.criteria=false')
            Invoke-CompatibilityTest "slot-$v" "$prefix.CheckSlots" $withSlot $extras 'true'
            Invoke-CompatibilityTest "tooltip-$v" CheckTooltips $withSlot $diagnostics
            Invoke-CompatibilityTest "verify-$v" CheckTooltips $withSlot ($diagnostics+'-Dfastdfucodecs.verifyTooltips=true')
            Invoke-CompatibilityTest "verify-slots-$v" CheckTooltips $withSlot ($diagnostics+@('-Dfastdfucodecs.verifyTooltips=true','-Dfastdfucodecs.componentTooltips=false'))
        }
        if($Cases -contains 'map'){
            $strict=if($v -eq '238'){'-Dfastdfucodecs.strict=true'}else{'-Dfastdfucodecs.strict=false'}
            Invoke-CompatibilityTest "map-$v" "$prefix.CheckEmptyMap" ($apis+@($fu,$li,$ferrite)+$target) $strict 'measure'
            Invoke-CompatibilityTest "map-debug-$v" "$prefix.CheckEmptyMap" ($apis+@($fu,$li,$ferrite)+$target) ($diagnostics+$strict)
            $restoreCp=$apis+@($fu,$li,$ferrite)+$target
            Invoke-CompatibilityTest "restore-$v" "$prefix.CheckEmptyMap" $restoreCp @() 'restore'
            Invoke-CompatibilityTest "restore-debug-$v" "$prefix.CheckEmptyMap" $restoreCp $diagnostics 'restore'
            foreach($switch in 'emptyRestore','emptyMap','enabled'){
                Invoke-CompatibilityTest "restore-$switch-off-$v" "$prefix.CheckEmptyMap" $restoreCp @("-Dfastdfucodecs.$switch=false") 'off'
            }
        }
    }
    if($Cases -contains 'inventory'){
        Invoke-CompatibilityTest 'inventory-bench' "$prefix.CheckInventory" ($common+$games['259']) @() 'bench'
    }
    if($Cases -contains 'grid'){
        Invoke-CompatibilityTest 'random' GridStress @($core)
        Invoke-CompatibilityTest 'borrowed' CheckBorrowedGrid @($core)
        $join='net.minecraft.world.phys.shapes.CheckJoin'
        $joinCp=$common+@($merged,$li)
        Invoke-CompatibilityTest 'join' $join $joinCp ($diagnostics+'-Dcheck.requireGridRuns=true')
        $image="$work/$ver-join/config/fastdfucodecs/voxel-v2.bin"
        $imgHash=(Get-FileHash -LiteralPath $image).Hash
        $off=$diagnostics+'-Dfastdfucodecs.gridRuns=false'
        Invoke-CompatibilityTest 'join-off' $join $joinCp ($off+'-Dcheck.requireStores=true')
        Invoke-CompatibilityTest 'join-warm' $join $joinCp ($off+'-Dcheck.requireRestore=true') -GridImage $image
        Invoke-CompatibilityTest 'join-no-cache' $join $joinCp ($diagnostics+'-Dfastdfucodecs.voxelCache=false')
        $unknown=$diagnostics+'-Dcheck.unknownGrid=true'
        Invoke-CompatibilityTest 'join-unknown' $join $joinCp $unknown
        Invoke-CompatibilityTest 'join-unknown-disabled' $join $joinCp ($unknown+'-Dfastdfucodecs.voxelCache=false')
        Invoke-CompatibilityTest 'join-unknown-warm' $join $joinCp $unknown -GridImage $image
        if((Test-Path -LiteralPath "$work/$ver-join-unknown/config/fastdfucodecs/voxel-v2.bin") -or
            (Test-Path -LiteralPath "$work/$ver-join-no-cache/config/fastdfucodecs/voxel-v2.bin") -or
            (Get-FileHash -LiteralPath "$work/$ver-join-unknown-warm/config/fastdfucodecs/voxel-v2.bin").Hash -cne $imgHash){
            throw 'Unexpected voxel file change'
        }
        if($LegacyJar){
            $testRoot=(New-Item -ItemType Directory -Path "$work/$ver-upgrade").FullName
            Push-Location -LiteralPath $testRoot
            try{
                $v1='config/fastdfucodecs/voxel-v1.bin'
                $v2='config/fastdfucodecs/voxel-v2.bin'
                foreach($step in 'seed','upgrade','warm','rollback'){
                    $chosen=if($step -in 'seed','rollback'){$oldCore}else{$core}
                    $cp=(@($compile,$chosen)+@($joinCp|Where-Object {$_ -ne $core})) -join $pathsep
                    & "$jdk/bin/java" @flags @diagnostics -cp $cp net.minecraft.world.phys.shapes.CheckLegacyGrid $step *> "$step.log"
                    if($LASTEXITCODE){Get-Content -LiteralPath "$step.log" -Tail 15;throw "$ver cache upgrade failed"}
                    if($step -eq 'seed'){
                        $oldHash=(Get-FileHash -LiteralPath $v1).Hash
                        if(Test-Path -LiteralPath $v2){throw 'Legacy run wrote v2'}
                    }elseif($step -eq 'upgrade'){$newHash=(Get-FileHash -LiteralPath $v2).Hash}
                }
                if((Get-FileHash -LiteralPath $v1).Hash -cne $oldHash -or (Get-FileHash -LiteralPath $v2).Hash -cne $newHash){
                    throw 'Foreign or warm image changed'
                }
                "$ver v1 isolated, v2 warm replay, v1 rollback passed"
            }finally{Pop-Location}
        }
    }
    if($Cases -contains 'slot'){
        $test="$prefix.CheckSlots"
        $all=$common+$modsCp+$games['259']
        foreach($off in 'enabled=false','slotTags=false','strict=true'){
            Invoke-CompatibilityTest "slot-$off" $test $all ($extras+"-Dfastdfucodecs.$off") 'false'
        }
        Invoke-CompatibilityTest 'slot-missing' $test ($common+$games['259']) $extras 'false'
        Invoke-CompatibilityTest 'slot-damaged' $test (@($badTag)+$all) $extras 'false'
        Invoke-CompatibilityTest 'slot-no-srg' $test ($common+$modsCp+@($client)) $extras 'false'
        Invoke-CompatibilityTest 'slot-no-neo' $test ($common+$modsCp+@($srg)) $extras 'false'
    }
    if($Cases -contains 'map'){
        $gate="$prefix.CheckEmptyMapGate"
        $full=$apis+@($fu,$client)
        foreach($off in 'enabled=false','emptyMap=false'){
            Invoke-CompatibilityTest "map-$off" $gate $full "-Dfastdfucodecs.$off" 'false'
        }
        Invoke-CompatibilityTest 'map-missing-game' $gate ($apis+@($fu)) @() 'false'
        Invoke-CompatibilityTest 'map-missing-map' $gate ($apis+@($client)) @() 'false'
        Invoke-CompatibilityTest 'map-damaged-game' $gate (@($badGame)+$full) @() 'false'
        Invoke-CompatibilityTest 'map-damaged-map' $gate (@($badMap)+$full) @() 'false'
        Invoke-CompatibilityTest 'map-no-neo' $gate ($apis+@($fu,$srg)) @() 'false'
    }
}
if((Get-FileHash -LiteralPath $core).Hash -cne $hash){throw 'Artifact changed'}
"Validated JAR SHA256=$hash"
