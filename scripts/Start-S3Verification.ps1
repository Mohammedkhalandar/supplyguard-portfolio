$ErrorActionPreference = 'Stop'

$secretRoot = Join-Path $env:LOCALAPPDATA 'Supplyguard\staging-secrets\m6-s3'
$null = New-Item -ItemType Directory -Path $secretRoot -Force
$secretFile = Join-Path $secretRoot 'compose.env'
$garageConfig = Join-Path $secretRoot 'garage.toml'
$identity = [System.Security.Principal.WindowsIdentity]::GetCurrent().Name

function New-HexSecret([int] $bytes) {
    $buffer = [byte[]]::new($bytes)
    $rng = [System.Security.Cryptography.RandomNumberGenerator]::Create()
    try { $rng.GetBytes($buffer) } finally { $rng.Dispose() }
    return [BitConverter]::ToString($buffer).Replace('-', '').ToLowerInvariant()
}

function Set-PrivateAcl([string] $path, [bool] $directory) {
    $grant = if ($directory) { "${identity}:(OI)(CI)F" } else { "${identity}:F" }
    & icacls.exe $path /inheritance:r /grant:r $grant | Out-Null
    if ($LASTEXITCODE -ne 0) { throw 'Could not restrict the staging credential ACL to the current Windows user.' }
}

Set-PrivateAcl $secretRoot $true
if (-not (Test-Path -LiteralPath $secretFile)) {
    $accessKey = 'GK' + (New-HexSecret 16)
    $secretKey = New-HexSecret 32
    $rpcSecret = New-HexSecret 32
    $adminToken = New-HexSecret 32
    $dbPassword = New-HexSecret 32
    $configPath = $garageConfig.Replace('\', '/')
    @(
        "SUPPLYGUARD_S3_ACCESS_KEY=$accessKey"
        "SUPPLYGUARD_S3_SECRET_KEY=$secretKey"
        "SUPPLYGUARD_S3_DB_PASSWORD=$dbPassword"
        "SUPPLYGUARD_GARAGE_CONFIG=$configPath"
    ) | Set-Content -LiteralPath $secretFile -Encoding ascii
    @"
metadata_dir = "/var/lib/garage/meta"
data_dir = "/var/lib/garage/data"
db_engine = "sqlite"
replication_factor = 1
rpc_bind_addr = "[::]:3901"
rpc_public_addr = "127.0.0.1:3901"
rpc_secret = "$rpcSecret"

[s3_api]
s3_region = "us-east-1"
api_bind_addr = "[::]:3900"
root_domain = ".s3.localhost"

[admin]
api_bind_addr = "127.0.0.1:3903"
admin_token = "$adminToken"
metrics_token = "$(New-HexSecret 32)"
metrics_require_token = true
"@ | Set-Content -LiteralPath $garageConfig -Encoding ascii
    Set-PrivateAcl $secretFile $false
    Set-PrivateAcl $garageConfig $false
}

$docker = Join-Path $env:LOCALAPPDATA 'Programs\DockerDesktop\resources\bin\docker.exe'
if (-not (Test-Path -LiteralPath $docker)) { throw 'Docker Desktop CLI was not found in its standard per-user installation path.' }
$composeArgs = @('compose', '--project-name', 'supplyguard-m6-s3', '--env-file', $secretFile, '-f', 'infra/compose.s3-staging.yaml')
& $docker @composeArgs config --quiet
if ($LASTEXITCODE -ne 0) { throw 'S3 staging Compose validation failed.' }
& $docker @composeArgs up -d
if ($LASTEXITCODE -ne 0) { throw 'S3 staging services did not start.' }
Write-Output 'S3 verification stack started with isolated named volumes and loopback-only ports.'
