param(
    [Parameter(ValueFromRemainingArguments = $true)]
    [string[]] $GradleArgs
)

$ErrorActionPreference = 'Stop'
$project = (Resolve-Path (Join-Path $PSScriptRoot '..')).Path
$capture = Join-Path $project ('build/capture-audio/' + [Guid]::NewGuid().ToString('N'))
$null = New-Item -ItemType Directory -Path $capture -Force
$configuration = Join-Path $capture 'alsoft.ini'
$wave = Join-Path $capture 'minecraft.wav'
@'
[general]
frequency = 48000
channels = stereo
sample-type = int16
period_size = 256

[wave]
file = ${FEMME_CAPTURE_WAVE}
'@ | Set-Content -LiteralPath $configuration -Encoding ASCII

$variables = @{
    ALSOFT_CONF = $configuration
    ALSOFT_DRIVERS = 'wave'
    FEMME_CAPTURE_WAVE = $wave
}
$saved = @{}
foreach ($name in $variables.Keys) {
    $saved[$name] = [Environment]::GetEnvironmentVariable($name, 'Process')
}

Push-Location -LiteralPath $project
try {
    foreach ($name in $variables.Keys) {
        [Environment]::SetEnvironmentVariable($name, $variables[$name], 'Process')
    }
    Write-Output "Minecraft-only OpenAL mix will be saved to $wave"
    & (Join-Path $project 'gradlew.bat') runClientGameTest @GradleArgs
    if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }
    if (-not (Test-Path -LiteralPath $wave -PathType Leaf) -or (Get-Item -LiteralPath $wave).Length -le 68) {
        throw "Minecraft did not write an OpenAL mixer recording at $wave"
    }
} finally {
    Pop-Location
    foreach ($name in $saved.Keys) {
        [Environment]::SetEnvironmentVariable($name, $saved[$name], 'Process')
    }
}
