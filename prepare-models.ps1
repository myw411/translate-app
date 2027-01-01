$ErrorActionPreference = 'Stop'
$assets = Join-Path $PSScriptRoot 'app/src/main/assets'
New-Item -ItemType Directory -Force $assets | Out-Null
foreach ($model in @('vosk-model-small-en-us-0.15','vosk-model-small-ko-0.22')) {
    $archive = Join-Path $assets "$model.zip"
    if (Test-Path -LiteralPath $archive) { continue }
    curl.exe --fail --location --retry 3 --output "$archive.part" "https://alphacephei.com/vosk/models/$model.zip"
    if ($LASTEXITCODE -ne 0) { throw "Download failed for $model" }
    tar.exe -tf "$archive.part" | Out-Null
    if ($LASTEXITCODE -ne 0) { throw "Invalid archive for $model" }
    Move-Item -LiteralPath "$archive.part" -Destination $archive
}
