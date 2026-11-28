$ErrorActionPreference = 'Stop'
$secretFile = Join-Path $env:LOCALAPPDATA 'Supplyguard\staging-secrets\m6-s3\compose.env'
if (-not (Test-Path -LiteralPath $secretFile)) { throw 'Run scripts/Start-S3Verification.ps1 first.' }
$values = @{}
Get-Content -LiteralPath $secretFile | ForEach-Object {
    $parts = $_ -split '=', 2
    if ($parts.Count -eq 2) { $values[$parts[0]] = $parts[1] }
}
$env:SUPPLYGUARD_TEST_DB_URL = 'jdbc:postgresql://127.0.0.1:55437/supplyguard_m6_s3'
$env:POSTGRES_USER = 'supplyguard'
$env:POSTGRES_PASSWORD = $values['SUPPLYGUARD_S3_DB_PASSWORD']
$env:SUPPLYGUARD_TEST_S3_ENDPOINT = 'http://127.0.0.1:13900'
$env:SUPPLYGUARD_DOCUMENT_STORAGE = 's3'
$env:SUPPLYGUARD_DOCUMENT_S3_ENDPOINT = $env:SUPPLYGUARD_TEST_S3_ENDPOINT
$env:SUPPLYGUARD_DOCUMENT_S3_BUCKET = 'supplyguard-verification'
$env:SUPPLYGUARD_DOCUMENT_S3_REGION = 'us-east-1'
$env:AWS_ACCESS_KEY_ID = $values['SUPPLYGUARD_S3_ACCESS_KEY']
$env:AWS_SECRET_ACCESS_KEY = $values['SUPPLYGUARD_S3_SECRET_KEY']
$env:SUPPLYGUARD_DOCUMENT_SCANNER = 'clamd'
$env:SUPPLYGUARD_CLAMD_HOST = '127.0.0.1'
$env:SUPPLYGUARD_CLAMD_PORT = '13310'
$env:SUPPLYGUARD_TEST_DOCKER_CLI = Join-Path $env:LOCALAPPDATA 'Programs\DockerDesktop\resources\bin\docker.exe'
$env:TZ = 'Asia/Kolkata'

$log = Join-Path (Get-Location) '.cache\m6-s3-maven-verify.log'
$verifyRoot = Join-Path $env:TEMP ('supplyguard-m6-s3-verify-' + [guid]::NewGuid().ToString('N'))
$verifyBackend = Join-Path $verifyRoot 'backend'
$null = New-Item -ItemType Directory -Path $verifyBackend -Force
Copy-Item -LiteralPath 'backend\pom.xml' -Destination $verifyBackend
Copy-Item -LiteralPath 'backend\src' -Destination $verifyBackend -Recurse
$previousErrorAction = $ErrorActionPreference
$ErrorActionPreference = 'Continue'
Push-Location $verifyRoot
try { mvn --batch-mode '-Duser.timezone=UTC' -f backend/pom.xml verify *> $log }
finally { Pop-Location }
$exitCode = $LASTEXITCODE
$ErrorActionPreference = $previousErrorAction
Select-String -Path $log -Pattern '^\[INFO\] Tests run:|^\[ERROR\] Tests run:|BUILD (SUCCESS|FAILURE)|Total time:' | Select-Object -Last 18
if ($exitCode -ne 0) { throw "Maven verification failed with exit code $exitCode. Full log: $log" }
