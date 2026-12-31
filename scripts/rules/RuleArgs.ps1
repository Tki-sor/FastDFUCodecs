# Private additional diagnostic, only for round 1 and never reused as a timed sample.
if($Round -ne 1 -or $AfterGc -or $agent -or $LegacyTrio -or
   $Version -notin 'none','0.1.9','0.1.10'){throw 'Standalone rule audit only'}
$treeJar=(Get-Item -LiteralPath "$PSScriptRoot/../rulescan.jar").FullName
$javaArgs=Join-Path $dir 'rulescan.args'
$localJar=Join-Path $dir 'rulescan.jar'
if((Test-Path -LiteralPath $javaArgs) -or (Test-Path -LiteralPath $localJar)){throw 'Use a fresh instance'}
$pIndex=[Array]::IndexOf($lines,'"-p"')
if($pIndex -lt 0 -or $lines[$pIndex+1] -cnotmatch '^".+"$' -or
        $lines[$pIndex+2] -cne '"--add-modules"' -or $lines[$pIndex+3] -cne '"ALL-MODULE-PATH"'){
    throw 'Unexpected module settings'
}
$lines[$pIndex+1]=$lines[$pIndex+1].TrimEnd('"')+';rulescan.jar"'
[IO.File]::Copy($treeJar,$localJar,$false)
$codePage=[Text.Encoding]::GetEncoding($cp,[Text.EncoderFallback]::ExceptionFallback,[Text.DecoderFallback]::ExceptionFallback)
$result=$codePage.GetBytes(($lines -join [Environment]::NewLine)+[Environment]::NewLine)
$fs=[IO.File]::Open($javaArgs,[IO.FileMode]::CreateNew,[IO.FileAccess]::Write)
try{$fs.Write($result,0,$result.Length)}finally{$fs.Dispose()}
$identity+=@('private_rulescan=True',"rulescan_sha256=$(Get-AtmSurveyHash $treeJar)","ruleargs_sha256=$(Get-AtmSurveyHash $javaArgs)","rules_off=$RuleWritesOff")
$opts+='--add-opens','java.base/java.util=fastdfu.rulescan'
if(!$Record){$opts+='-Dfastdfucodecs.diagnostics=true'}
if($RuleWritesOff){$opts+='-Dfastdfucodecs.ruleWrites=false'}
$opts+='@rulescan.args','--width','960','--height','540'
