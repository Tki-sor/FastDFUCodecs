# Windows PowerShell 7, JDK 21+. Bind only the new test process, never the game.
param(
    [string]$JavaHome=$env:JAVA_HOME,
    [ValidateSet(4,8,12,16,20,24,28,32,36,40)][int]$Blocks=12,
    [string]$OutputCsv
)
$ErrorActionPreference='Stop'
if(!$IsWindows){throw 'The affinity harness needs PowerShell 7 on Windows'}
$dir=(New-Item -ItemType Directory -Path "$PSScriptRoot/../build/scheduler/$([guid]::NewGuid().ToString('N'))").FullName
if($OutputCsv){
    $target=$ExecutionContext.SessionState.Path.GetUnresolvedProviderPathFromPSPath($OutputCsv)
    if((Test-Path -LiteralPath $target) -or [IO.Path]::GetExtension($target) -ne '.csv'){throw 'Choose a new CSV file'}
}
& "$JavaHome/bin/javac.exe" -J-XX:ActiveProcessorCount=1 --release 21 -proc:none -d $dir "$PSScriptRoot/Check-WorkerScheduling.java"
if($LASTEXITCODE){throw 'Compilation failed'}
$opts='-XX:ActiveProcessorCount=1','-Xms32m','-Xmx48m','-XX:+UseSerialGC','-cp','.','CheckWorkerScheduling',"$Blocks"
$proc=Start-Process -FilePath "$JavaHome/bin/java.exe" -ArgumentList $opts -WorkingDirectory $dir -PassThru -WindowStyle Hidden -RedirectStandardOutput "$dir/stdout" -RedirectStandardError "$dir/stderr"
try {
    $affinity=$proc.ProcessorAffinity.ToInt64()
    $one=$affinity -band (-$affinity)
    if($one -eq 0){throw 'No logical processor available'}
    $proc.ProcessorAffinity=[IntPtr]$one
    $proc.Refresh()
    if($proc.ProcessorAffinity.ToInt64() -ne $one){throw 'Cannot isolate a processor'}
    [IO.File]::WriteAllText("$dir/go",'1')
    $proc.WaitForExit()
    if($proc.ExitCode -ne 0){Get-Content -LiteralPath "$dir/stderr" -Tail 4; throw 'Worker test failed'}
} finally {$proc.Dispose()}
$rows=Import-Csv -LiteralPath "$dir/observations.csv"
if($rows.Count -ne $Blocks*4){throw 'Incomplete worker trials'}
if($OutputCsv){[IO.File]::Copy("$dir/observations.csv",$target,$false)}
$rows|Group-Object busy,priority|ForEach-Object {
    $n=($_.Group.completed_ms|ForEach-Object {[double]$_}|Measure-Object -Minimum -Maximum -Average)
    [pscustomobject]@{busy=$_.Group[0].busy;priority=$_.Group[0].priority;n=$n.Count;mean_ms=[math]::Round($n.Average,3);min_ms=$n.Minimum;max_ms=$n.Maximum}
}
