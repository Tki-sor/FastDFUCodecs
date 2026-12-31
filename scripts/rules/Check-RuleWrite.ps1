# Isolated compatibility and scheduling test. Never launches the game.
param(
    [Parameter(Mandatory)][string]$Java21,
    [Parameter(Mandatory)][string]$Java25,
    [Parameter(Mandatory)][string]$Libraries,
    [Parameter(Mandatory)][string]$Mods,
    [Parameter(Mandatory)][string]$Merged,
    [Parameter(Mandatory)][string]$ModJar,
    [ValidatePattern('^[A-Za-z0-9_-]{1,32}$')][string]$Name=([guid]::NewGuid().ToString('N')),
    [switch]$Preflight
)
$ErrorActionPreference='Stop'
$lib=(Get-Item -LiteralPath $Libraries).FullName
$tf=(Get-Item -LiteralPath "$Mods/twilightforest-1.21.1-4.8.3345-universal.jar").FullName
$game=(Get-Item -LiteralPath "$lib/net/minecraft/client/1.21.1-20240808.144430/client-1.21.1-20240808.144430-srg.jar").FullName
$other=(Get-Item -LiteralPath $Merged).FullName
$mod=(Get-Item -LiteralPath $ModJar).FullName
$deps=@('asm','asm-tree','asm-commons')|ForEach-Object {"$lib/org/ow2/asm/$_/9.10.1/$_-9.10.1.jar"}
$deps+="$lib/com/google/guava/guava/32.1.2-jre/guava-32.1.2-jre.jar"
$hashes=@(
'ED825D10AB1399C8C0CB669E688CF0C8C82629B4C8399B58352B68E92CA10FCB',
'3DFB0D5B6A106CD40B5B250E39935FBF2F927F4477546A5369A3AC609CF0506B',
'6D0ABEFB7CBF972EA16EDB37EC14835372505063A45F976AB7EA889ED9497895',
'BC65DEA7CFD9E4DACF8419D8AF0E741655857D27885BB35D943D7187FC3A8FCE')
for($i=0;$i -lt $deps.Count;$i++){
    if((Get-FileHash -LiteralPath $deps[$i]).Hash -cne $hashes[$i]){throw "Test dependency $i changed"}
}
$root=(New-Item -ItemType Directory -Path "$PSScriptRoot/../../build/check-rules-$Name").FullName
$out=(New-Item -ItemType Directory -Path "$root/classes").FullName
$sep=[IO.Path]::PathSeparator
$plain=@($out,$mod)+$deps
$badGame=(New-Item -ItemType Directory -Path "$root/bad-game/net/minecraft/world/level").FullName
$badMod=(New-Item -ItemType Directory -Path "$root/bad-mod/twilightforest/init").FullName
[IO.File]::WriteAllBytes("$badGame/GameRules.class",[byte[]](1,2,3,4))
[IO.File]::WriteAllBytes("$badMod/TFGameRules.class",[byte[]](1,2,3,4))
$versions=@(@{java=$Java21;major=21},@{java=$Java25;major=25})
$cases=@(
    @{mode='srg';cp=@($game,$tf)},
    @{mode='merged';cp=@($other,$tf)},
    @{mode='no_tf';cp=@($game)},
    @{mode='no_game';cp=@($tf)},
    @{mode='bad_tf';cp=@("$root/bad-mod",$game,$tf)},
    @{mode='bad_game';cp=@("$root/bad-game",$game,$tf)},
    @{mode='disabled';cp=@($game,$tf);flag='-Dfastdfucodecs.enabled=false'},
    @{mode='rule_off';cp=@($game,$tf);flag='-Dfastdfucodecs.ruleWrites=false'}
)
if($Preflight){"Prepared $($cases.Count) cases with $($deps.Count) verified libraries";return}
& "$Java21/bin/javac" -J-XX:ActiveProcessorCount=2 -proc:none -encoding UTF-8 --release 21 -cp ($plain -join $sep) -d $out "$PSScriptRoot/CheckRuleWrite.java" "$PSScriptRoot/RuleTree.java" "$PSScriptRoot/CheckRuleTree.java" *> "$root/compile.log"
if($LASTEXITCODE){Get-Content -LiteralPath "$root/compile.log" -Tail 24; throw 'Failed isolated rule test compilation'}
$flags=@('-XX:ActiveProcessorCount=3','-Xmx192m','-XX:+UseSerialGC','-Xverify:all')
$opens=@('--add-opens','java.base/java.util=ALL-UNNAMED')
"mod_sha256=$((Get-FileHash -LiteralPath $mod).Hash)"
foreach($jvm in $versions){
    $java=(Get-Item -LiteralPath "$($jvm.java)/bin/java.exe").FullName
    $v=$jvm.major
    $vv=& $java --version | Select-Object -First 1
    if($vv -notmatch "\s$v[. ]"){throw "Wrong JDK $v"}
    & $java @flags -cp $out local.rules.CheckRuleTree closed
    if($LASTEXITCODE){throw 'Closed tree check failed'}
    & $java @flags @opens -cp $out local.rules.CheckRuleTree
    if($LASTEXITCODE){throw 'Bounded tree check failed'}
    foreach($case in $cases){
        $mode=$case.mode
        $file="$root/$v-$mode.txt"
        $cp=($plain+$case.cp) -join $sep
        $arg=if($mode -eq 'merged'){$other}else{$game}
        $settings=@($flags+$opens)
        if($case.flag){$settings+=$case.flag}
        & $java @settings -cp $cp dev.fastdfu.transform.CheckRuleWrite $mode $arg $tf *> $file
        if($LASTEXITCODE){Get-Content -LiteralPath $file -Tail 18;throw "JDK $v failed $mode"}
        $result=(Get-Content -LiteralPath $file -Raw).Trim()
        if($result -cnotmatch "^rule_write=$mode [0-9A-Za-z_ =]+$"){throw "Unexpected output $mode"}
        if($mode -in 'merged','srg' -and $result -cnotmatch 'negative_survivors=6 guarded_survivors=18 concurrent_unique=3072'){
            throw "Incomplete schedule $mode"
        }
        "jdk=$v $result"
    }
}
'All GameRules checks passed'
