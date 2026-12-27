# A fixed GameTest workload in new worlds, with the operating system file cache left warm.
param([int]$Rounds = 5, [string]$RunId = (Get-Date -Format 'yyyyMMdd-HHmmss'), [switch]$ReuseArtifacts)
$ErrorActionPreference = 'Stop'
if ($RunId -notmatch '^[A-Za-z0-9_-]+$' -or $Rounds -lt 1) { throw 'Invalid run id or number of rounds' }
Push-Location (Join-Path $PSScriptRoot '../game-tests')
try {
    $base = 'build/1.21.1-neoforge'
    $output = "$base/series/$RunId"
    New-Item -ItemType Directory -Path $output -Force | Out-Null
    $argsGradle = @('--max-workers=1','--console=plain','--project-cache-dir',"$base/gradle-cache",'-Pmc=1.21.1')
    if ($ReuseArtifacts) { $argsGradle += @('--offline','-x','createMinecraftArtifacts','-x','downloadAssets') }
    $java = Join-Path $env:JAVA_HOME 'bin/java.exe'
    & (Join-Path $env:JAVA_HOME 'bin/javac.exe') -d $output FlightSummary.java
    if ($LASTEXITCODE -ne 0) { throw 'FlightSummary compilation failed' }
    $names = @('baseline','merge','plan')
    # Rotate and reverse within consecutive triplets. Each invocation launches a new Java process.
    for ($i = 0; $i -lt $Rounds; $i++) {
        $order = 0..2 | ForEach-Object { $names[($i + $(if ($i % 2) { 2 - $_ } else { $_ })) % 3] }
        foreach ($mode in $order) {
            $key = "$RunId-$i-$mode"
            $run = "$base/series/$key"
            $log = "$output/$i-$mode.log"
            if (Test-Path "$output/$i-$mode.csv") { continue }
            if (Test-Path "$run/world") { throw "Existing trial world $run, use another RunId" }
            Write-Host "Starting $key"
            & '../gradlew.bat' @argsGradle "-Pprofile=$mode" "-Pseries=$key" runGameTestServer *> $log
            $status = $LASTEXITCODE
            $lines = Get-Content $log
            if ($status -ne 0 -or !($lines -match '\[probe\] reload=2') -or !($lines -match 'checked 384') -or
                ($mode -ne 'baseline' -and !($lines -match 'before explicit decodes .* MERGED=[1-9]')) -or
                ($mode -eq 'plan' -and !($lines -match 'before explicit decodes .* EXECUTED=[1-9]'))) {
                Get-Content $log -Tail 24
                throw "Missing required evidence, inspect $log"
            }
            $summary = & $java '-Xmx192m' '-XX:ActiveProcessorCount=2' -cp $output FlightSummary "$run/server.jfr"
            if ($LASTEXITCODE -ne 0) { throw "JFR summary failed $key" }
            $out = @("# trial=$i mode=$mode")
            $out += ($lines | Where-Object { $_ -match '\[probe\]|\[fastdfucodecs\] ap4 |Started game test server' } |
                ForEach-Object { "# $_" })
            $out += $summary
            $out | Set-Content -Encoding UTF8 "$output/$i-$mode.csv"
            $out | Select-String 'observation_ms|before explicit decodes|reload=' | ForEach-Object Line
        }
    }
    Write-Host "Results in $output"
} finally {
    Pop-Location
}
