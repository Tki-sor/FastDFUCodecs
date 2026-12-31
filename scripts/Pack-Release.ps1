# Package the source, version-specific mod JARs, summaries and reproducible fixtures.
# An allowlist keeps launcher credentials, recordings, games and worlds out of the archive.
$ErrorActionPreference = 'Stop'
Push-Location (Join-Path $PSScriptRoot '..')
try {
    $root = (Get-Location).Path
    $out = Join-Path $root 'build/distributions'
    New-Item -ItemType Directory -Force $out | Out-Null
    $archive = Join-Path $out 'FastDFUCodecs-0.1.10-experimental.zip'
    $jars = @(Get-ChildItem -File -Path build/libs -Filter 'fastdfucodecs-0.1.10-experimental+*.jar')
    if ($jars.Count -ne 8) { throw 'Run the build matrix first' }
    $hashes = Get-Content 'docs/evidence/SHA256SUMS'
    foreach ($file in $jars) {
        $digest = (Get-FileHash $file.FullName -Algorithm SHA256).Hash
        if ($hashes -notcontains "$digest  $($file.Name)") { throw "Unverified artifact $file" }
    }
    $optional = Get-Item -LiteralPath 'build/optional/fastdfu-opcodes-0.1.10-experimental.jar'
    $digest = (Get-FileHash $optional.FullName -Algorithm SHA256).Hash
    if ((Get-Content 'docs/evidence/0.1.10/agent-sha256.txt' -Raw).Trim() -cne "$digest  $($optional.Name)") { throw 'Unverified opcode companion' }
    $files = @(
        Get-Item -Force -LiteralPath 'README.md','.gitignore','game-tests/.gitignore','.gitattributes','settings.gradle','build.gradle','gradlew','gradlew.bat'
        Get-ChildItem -Recurse -File -Path src,gradle/wrapper,docs,scripts
        Get-ChildItem -Recurse -File -Path game-tests/src,game-tests/evidence,fabric-tests/src,fabric-tests/packs,fabric-tests/packs-legacy
        Get-ChildItem -File -Path game-tests,fabric-tests | Where-Object { $_.Extension -in '.gradle','.md','.java','.ps1','.txt' }
        $jars
        $optional
    )
    $stream = [IO.File]::Create($archive)
    $zip = [IO.Compression.ZipArchive]::new($stream, [IO.Compression.ZipArchiveMode]::Create)
    try {
        foreach ($file in ($files | Sort-Object FullName -Unique)) {
            $entry = [IO.Path]::GetRelativePath($root, $file.FullName).Replace('\','/')
            if ($entry -match '(^|/)\.\.|\.(jfr|class|log|fdj|far|hprof)$|^build/(?!(?:libs|optional)/)' -or
                    $entry -match '(^|/)(recipe-ids\.txt|(link|recipe)-changes\.tsv|launch\.args|voxel-v[0-9]+\.bin)$') {
                throw "Unexpected path $entry"
            }
            $item = $zip.CreateEntry($entry)
            $item.LastWriteTime = [DateTimeOffset]::new(2000,1,1,0,0,0,[TimeSpan]::Zero)
            if ($entry -eq 'gradlew') { $item.ExternalAttributes = 0x01ed0000 }
            $source = $file.OpenRead()
            try {
                $target = $item.Open()
                try { $source.CopyTo($target) }
                finally { $target.Dispose() }
            } finally { $source.Dispose() }
        }
    } finally {
        $zip.Dispose()
        $stream.Dispose()
    }
    $check = [IO.Compression.ZipFile]::OpenRead($archive)
    try {
        if (($check.Entries | Where-Object FullName -like 'build/libs/*.jar').Count -ne 8) { throw 'Missing game target' }
        if (($check.Entries | Where-Object FullName -like 'build/optional/*.jar').Count -ne 1) { throw 'Missing companion' }
        foreach ($file in $files) {
            $key = [IO.Path]::GetRelativePath($root, $file.FullName).Replace('\','/')
            $item = $check.GetEntry($key)
            $stream = $item.Open()
            try {
                if ((Get-FileHash -Algorithm SHA256 -InputStream $stream).Hash -ne (Get-FileHash $file.FullName).Hash) {
                    throw "Corrupt archive entry $key"
                }
            } finally { $stream.Dispose() }
        }
        Write-Host "Verified $($check.Entries.Count) entries"
    } finally { $check.Dispose() }
    Get-FileHash -Algorithm SHA256 $archive
} finally {
    Pop-Location
}
