$ErrorActionPreference = 'Stop'
$secretRoot = Join-Path $env:LOCALAPPDATA 'Supplyguard\staging-secrets\m6-s3'
$secretFile = Join-Path $secretRoot 'compose.env'
$values = @{}
Get-Content -LiteralPath $secretFile | ForEach-Object {
    $parts = $_ -split '=', 2
    if ($parts.Count -eq 2) { $values[$parts[0]] = $parts[1] }
}
$curlAuth = Join-Path $secretRoot 'curl-auth.conf'
"user = `"$($values['SUPPLYGUARD_S3_ACCESS_KEY']):$($values['SUPPLYGUARD_S3_SECRET_KEY'])`"" | Set-Content -LiteralPath $curlAuth -Encoding ascii
$identity = [System.Security.Principal.WindowsIdentity]::GetCurrent().Name
& icacls.exe $curlAuth /inheritance:r /grant:r "${identity}:F" | Out-Null
if ($LASTEXITCODE -ne 0) { throw 'Could not secure the temporary S3 verification credential file.' }

$artifacts = Join-Path (Get-Location) '.cache\m6-s3'
$null = New-Item -ItemType Directory -Path $artifacts -Force
$source = Join-Path $artifacts 'persistence-probe.txt'
$download = Join-Path $artifacts 'persistence-readback.txt'
$probeKey = 'persistence-probe-' + [guid]::NewGuid().ToString('N') + '.txt'
$url = "http://127.0.0.1:13900/supplyguard-verification/$probeKey"
$content = 'SUPPLYGUARD disposable Garage persistence probe'
[System.IO.File]::WriteAllText($source, $content, [System.Text.Encoding]::ASCII)
$docker = Join-Path $env:LOCALAPPDATA 'Programs\DockerDesktop\resources\bin\docker.exe'
$composeArgs = @('compose', '--project-name', 'supplyguard-m6-s3', '--env-file', $secretFile, '-f', 'infra/compose.s3-staging.yaml')
$objectCreated = $false
try {
    & curl.exe --config $curlAuth --aws-sigv4 'aws:amz:us-east-1:s3' --fail --silent --show-error --upload-file $source $url
    if ($LASTEXITCODE -ne 0) { throw 'Signed S3 probe upload failed.' }
    $objectCreated = $true
    $anonymousStatus = & curl.exe --silent --output NUL --write-out '%{http_code}' $url
    if ($LASTEXITCODE -ne 0 -or $anonymousStatus -ne '403') { throw "Anonymous S3 read returned HTTP $anonymousStatus, expected 403." }

    & $docker @composeArgs restart garage | Out-Null
    if ($LASTEXITCODE -ne 0) { throw 'The isolated Garage service restart failed.' }
    $deadline = (Get-Date).AddSeconds(90)
    do {
        Start-Sleep -Seconds 2
        $health = & $docker inspect --format '{{.State.Health.Status}}' supplyguard-m6-s3-garage-1 2>$null
    } while ($health -ne 'healthy' -and (Get-Date) -lt $deadline)
    if ($health -ne 'healthy') { throw 'Garage did not become healthy after its controlled restart.' }

    & curl.exe --config $curlAuth --aws-sigv4 'aws:amz:us-east-1:s3' --fail --silent --show-error --output $download $url
    if ($LASTEXITCODE -ne 0) { throw 'Signed S3 read after restart failed.' }
    if ((Get-FileHash -LiteralPath $source -Algorithm SHA256).Hash -ne (Get-FileHash -LiteralPath $download -Algorithm SHA256).Hash) {
        throw 'S3 persistence probe checksum changed across the restart.'
    }
    Write-Output 'PASS: anonymous read HTTP 403; signed object survived Garage restart; SHA-256 matched.'
}
finally {
    if ($objectCreated) {
        & curl.exe --config $curlAuth --aws-sigv4 'aws:amz:us-east-1:s3' --silent --show-error --request DELETE $url | Out-Null
    }
    Remove-Item -LiteralPath $curlAuth -Force -ErrorAction SilentlyContinue
    Remove-Item -LiteralPath $source, $download -Force -ErrorAction SilentlyContinue
}
