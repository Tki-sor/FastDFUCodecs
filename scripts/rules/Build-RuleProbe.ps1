# Diagnostic launch environment only. This script never launches the game.
param(
    [Parameter(Mandatory)][string]$Java21,
    [Parameter(Mandatory)][string]$Java25,
    [Parameter(Mandatory)][string]$ModDev,
    [string]$ModJar,
    [string]$LegacyJar,
    [ValidatePattern('^[A-Za-z0-9_-]{1,32}$')][string]$Name='trial',
    [switch]$PrepareOnly
)
$ErrorActionPreference='Stop'
$utf=[Text.UTF8Encoding]::new($false)
function Replace-SingleRuleAnchor([string]$Source,[string]$Old,[string]$New){
    if([regex]::Matches($Source,[regex]::Escape($Old)).Count -ne 1){throw "Source layout changed at $Old"}
    return $Source.Replace($Old,$New)
}
function Write-NewRuleFile([string]$File,[string]$Body){
    if(Test-Path -LiteralPath $File){throw 'Target exists'}
    [IO.File]::WriteAllText($File,$Body,$utf)
}
$root=(Get-Item -LiteralPath "$PSScriptRoot/../..").FullName
$src="$root/scripts"
$parent=Join-Path $root "build/rule-probes"
[void][IO.Directory]::CreateDirectory($parent)
$work=(New-Item -Path "$parent/$Name" -ItemType Directory).FullName
foreach($sub in 'build/atm','build/libs','scripts','tree','tests'){
 [void][IO.Directory]::CreateDirectory("$work/$sub")
}
foreach($file in 'AtmMetrics.java','AtmModelCheck.java','AtmMerryCheck.java','AtmRecipeCheck.java'){
    [IO.File]::Copy("$src/$file","$work/scripts/$file",$false)
}
[IO.File]::Copy("$PSScriptRoot/AtmRuleCheck.java","$work/scripts/AtmRuleCheck.java",$false)
$probe=[IO.File]::ReadAllText("$src/AtmProbe.java")
$anchor='            if (Boolean.getBoolean("atmtiming.menuOnly")) { phase = -1; log("menu_only"); hooks(); mc.stop(); return; }'
$inspect=@'
            String rules = AtmRuleCheck.verify();
            log("rulescan " + rules);
            if (!rules.startsWith("status=ok ")) {
                log("failed rule_map");
                phase = -1;
                mc.stop();
                return;
            }
'@
Write-NewRuleFile "$work/scripts/AtmProbe.java" (Replace-SingleRuleAnchor $probe $anchor ($inspect+[Environment]::NewLine+$anchor))
$build=[IO.File]::ReadAllText("$src/Build-AtmProbe.ps1")
$build=Replace-SingleRuleAnchor $build '$sources = @($src)' '$sources = @($src, ''scripts/AtmRuleCheck.java'')'
Write-NewRuleFile "$work/scripts/Build-AtmProbe.ps1" $build
$runner=[IO.File]::ReadAllText("$src/Run-AtmSurvey.ps1")
$runner=Replace-SingleRuleAnchor $runner '    [switch]$LegacyTrio' '    [switch]$RuleWritesOff, [switch]$LegacyTrio'
$runner=Replace-SingleRuleAnchor $runner '$opts+=''@launch.args'',''--width'',''960'',''--height'',''540''' ([IO.File]::ReadAllText("$PSScriptRoot/RuleArgs.ps1"))
$anchor='if(@($logs -cmatch ''^\d+ menu$'').Count -ne 1'
$check=@'
$report=@($logs -cmatch '^\d+ rulescan ')
$report|Write-Host
if($report.Count -ne 1 -or $report[0] -cnotmatch '^\d+ rulescan status=ok entries=[1-9]\d* tf_mask=7 ids_sha256=[a-f0-9]{64}$'){
    throw 'Rejected before opening the save'
}
'@
$runner=Replace-SingleRuleAnchor $runner $anchor ($check+[Environment]::NewLine+$anchor)
Write-NewRuleFile "$work/scripts/Run.ps1" $runner
foreach($file in 'Build-AtmProbe.ps1','Run.ps1'){
    $tokens=$null;$errs=$null
    [void][System.Management.Automation.Language.Parser]::ParseFile("$work/scripts/$file",[ref]$tokens,[ref]$errs)
    if($errs.Count){throw "Script syntax $file"}
}
if($PrepareOnly){'Prepared isolated scripts only';return}
if($LegacyJar){
    $old=Get-Item -LiteralPath $LegacyJar
    if($old.Name -cne 'fastdfucodecs-0.1.9-experimental+1.21.1-neoforge.jar' -or
        (Get-FileHash -LiteralPath $old.FullName).Hash -cne '9D5892C59D90B2ED426FAB09F75CC2C37AE1297DF2DFA34271DC765ADE0F6DBC'){
        throw 'Changed 0.1.9'
    }
    [IO.File]::Copy($old.FullName,"$work/build/libs/$($old.Name)",$false)
}
if($ModJar){
    $jar=Get-Item -LiteralPath $ModJar
    if($jar.Name -cne 'fastdfucodecs-0.1.10-experimental+1.21.1-neoforge.jar'){throw 'Expected the 0.1.10 trial JAR'}
    [IO.File]::Copy($jar.FullName,"$work/build/libs/$($jar.Name)",$false)
    "candidate_sha256=$((Get-FileHash -LiteralPath $jar.FullName).Hash)"
}
& "$Java21/bin/javac" -J-XX:ActiveProcessorCount=2 -encoding UTF-8 -proc:none --release 21 -d "$work/tree" "$PSScriptRoot/module-info.java" "$PSScriptRoot/RuleTree.java"
if($LASTEXITCODE){throw 'Tree scan compilation'}
& "$Java21/bin/jar" --create --file "$work/rulescan.jar" --date=2025-01-01T00:00:00Z -C "$work/tree" .
if($LASTEXITCODE){throw 'Tree module'}
& "$Java21/bin/javac" -J-XX:ActiveProcessorCount=2 -encoding UTF-8 -proc:none --release 21 -d "$work/tests" "$PSScriptRoot/RuleTree.java" "$PSScriptRoot/CheckRuleTree.java"
if($LASTEXITCODE){throw 'Tree test compilation'}
foreach($jdk in $Java21,$Java25){
    & "$jdk/bin/java" -XX:ActiveProcessorCount=2 -Xmx96m -cp "$work/tests" local.rules.CheckRuleTree closed
    if($LASTEXITCODE){throw 'Tree public fallback check'}
    & "$jdk/bin/java" -XX:ActiveProcessorCount=2 -Xmx96m --add-opens java.base/java.util=ALL-UNNAMED -cp "$work/tests" local.rules.CheckRuleTree
    if($LASTEXITCODE){throw 'Tree graph check'}
}
& "$work/scripts/Build-AtmProbe.ps1" -JavaHome $Java21 -Survey -ModDev (Get-Item -LiteralPath $ModDev).FullName
if($LASTEXITCODE){throw 'Rule probe build failed'}
"probe_sha256=$((Get-FileHash "$work/build/atm/observe.jar").Hash)"
"helper_sha256=$((Get-FileHash "$work/rulescan.jar").Hash)"
