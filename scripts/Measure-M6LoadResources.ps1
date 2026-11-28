[CmdletBinding()]
param(
    [ValidateRange(1,3600)][int]$DurationSeconds=600,
    [ValidateRange(1,60)][int]$SampleIntervalSeconds=1,
    [ValidateRange(0,2147483647)][int]$ApiProcessId=0,
    [string]$OutputPath,
    [ValidatePattern('^[A-Za-z_][A-Za-z0-9_]{0,62}$')][string]$DatabaseName='supplyguard_m6_qa_20261128'
)
$ErrorActionPreference='Stop'
$project='supplyguard-m6-loadtest'
$dockerExe=Join-Path $env:LOCALAPPDATA 'Programs\DockerDesktop\resources\bin\docker.exe'
if(-not(Test-Path -LiteralPath $dockerExe -PathType Leaf)){$docker=Get-Command docker.exe -ErrorAction SilentlyContinue;if($docker){$dockerExe=$docker.Source}}
if(-not(Test-Path -LiteralPath $dockerExe -PathType Leaf)){throw 'Docker CLI is unavailable.'}
$ids=@(& $dockerExe ps -q --filter "label=com.docker.compose.project=$project")
if($LASTEXITCODE -ne 0 -or $ids.Count -ne 3){throw "Expected exactly three running containers in $project; refusing to sample other projects."}
$containers=@()
foreach($id in $ids){
    $inspect=@(& $dockerExe inspect --format '{{.Name}}|{{.State.Status}}|{{.State.Health.Status}}|{{json .Config.Labels}}' $id)
    if($LASTEXITCODE -ne 0){throw 'Docker inspect failed.'}
    $p=$inspect[0].Split('|',4)
    if($p.Count -ne 4 -or $p[1] -ne 'running' -or $p[2] -ne 'healthy'){throw 'An isolated QA container is not healthy.'}
    $service=($p[3]|ConvertFrom-Json).'com.docker.compose.service'
    if($service -notin @('postgres','garage','clamav')){throw 'Unexpected service in isolated project.'}
    $containers += [pscustomobject]@{Id=$id;Name=$p[0].TrimStart('/');Service=$service}
}
if(@($containers.Service|Sort-Object -Unique).Count -ne 3){throw 'Expected one PostgreSQL, Garage, and ClamAV container.'}
if(-not $env:PGPASSWORD){throw 'PGPASSWORD must be set from protected local storage for database metrics.'}
$psql=(Get-Command psql.exe -ErrorAction SilentlyContinue).Source
if(-not $psql){$candidate='C:\Program Files\PostgreSQL\16\bin\psql.exe';if(Test-Path $candidate){$psql=$candidate}else{throw 'Host psql.exe not found.'}}
if($ApiProcessId -gt 0 -and (Get-Process -Id $ApiProcessId -ErrorAction Stop).ProcessName -notmatch '^java(w)?$'){throw 'API PID must identify a Java process.'}
if(-not $OutputPath){$OutputPath=Join-Path $env:TEMP ("sg-m6-resources-{0}.csv" -f (Get-Date -Format 'yyyyMMdd-HHmmss'))}
$OutputPath=[IO.Path]::GetFullPath($OutputPath)
function Get-Bytes([string]$value){
    if($value -notmatch '^\s*([0-9]+(?:\.[0-9]+)?)\s*([A-Za-z]+)'){return 0L}
    $n=[double]::Parse($Matches[1],[Globalization.CultureInfo]::InvariantCulture);$u=$Matches[2]
    $factor=switch -Regex ($u){'^B$'{1};'^kB$'{1000};'^MB$'{1000000};'^GB$'{1000000000};'^TB$'{1000000000000};'^KiB$'{1024};'^MiB$'{1048576};'^GiB$'{1073741824};'^TiB$'{1099511627776};default{0}}
    return [long]($n*$factor)
}
$rows=[Collections.Generic.List[object]]::new();$errors=[Collections.Generic.List[string]]::new();$intervals=[Collections.Generic.List[double]]::new();$lastTimestamp=$null;$missedDeadlines=0;$snapshotNumber=0;$nextDue=[DateTime]::UtcNow;$endAt=$nextDue.AddSeconds($DurationSeconds);$firstDbBytes=$null;$lastDbBytes=$null;$firstGarageWrite=$null;$lastGarageWrite=$null
while([DateTime]::UtcNow -lt $endAt){
    $start=[DateTime]::UtcNow
    if($start -lt $nextDue){Start-Sleep -Milliseconds ([int][Math]::Max(0,($nextDue-$start).TotalMilliseconds));$start=[DateTime]::UtcNow}
    $snapshotNumber++
    $raw=@(& $dockerExe stats --no-stream --format '{{json .}}' $ids 2>$null)
    $dockerExit=$LASTEXITCODE
    $completed=[DateTime]::UtcNow
    if($dockerExit -ne 0){$errors.Add("snapshot_$snapshotNumber`:docker_exit_$dockerExit");throw 'Docker stats snapshot failed.'}
    $byName=@{}
    foreach($line in $raw){try{$item=$line|ConvertFrom-Json;if($item.Name){$byName[$item.Name]=$item}}catch{$errors.Add("snapshot_$snapshotNumber`:invalid_json")}}
    if($byName.Count -ne 3){$errors.Add("snapshot_$snapshotNumber`:expected_3_services_got_$($byName.Count)");throw 'Docker stats response did not contain all isolated services.'}
    $dbLine=$null;$query='SELECT numbackends,xact_commit,blks_read,deadlocks,pg_database_size(current_database()) FROM pg_stat_database WHERE datname=current_database();'
    $pg=@(& $psql -X -w -h 127.0.0.1 -p 55448 -U supplyguard -d $DatabaseName -At -F ',' -c $query 2>$null);$pgExit=$LASTEXITCODE
    if($pgExit -ne 0 -or $pg.Count -ne 1 -or $pg[0] -notmatch '^\d+,\d+,\d+,\d+,\d+$'){$errors.Add("snapshot_$snapshotNumber`:postgres_metrics_error");throw 'PostgreSQL metrics query failed or was malformed.'}
    $db=$pg[0].Split(',');$dbLine=$pg[0];$dbBytes=[long]$db[4];if($null -eq $firstDbBytes){$firstDbBytes=$dbBytes};$lastDbBytes=$dbBytes
    $apiWorking='';$apiPrivate='';$apiCpu=''
    if($ApiProcessId -gt 0){$api=Get-Process -Id $ApiProcessId -ErrorAction Stop;$apiWorking=[long]$api.WorkingSet64;$apiPrivate=[long]$api.PrivateMemorySize64;$apiCpu=([double]$api.CPU).ToString('0.000',[Globalization.CultureInfo]::InvariantCulture)}
    $garage=$byName[$containers.Where({$_.Service -eq 'garage'}).Name]
    if($garage){$garageWrite=Get-Bytes (($garage.BlockIO -split '/',2)[-1]);if($null -eq $firstGarageWrite){$firstGarageWrite=$garageWrite};$lastGarageWrite=$garageWrite}
    $timestamp=$completed.ToString('o',[Globalization.CultureInfo]::InvariantCulture)
    if($null -ne $lastTimestamp){$delta=($completed-$lastTimestamp).TotalMilliseconds;$intervals.Add($delta)}
    $lastTimestamp=$completed
    foreach($container in $containers){
        $m=$byName[$container.Name]
        if(-not $m){$errors.Add("snapshot_$snapshotNumber`:missing_$($container.Service)");continue}
        $memValue=(($m.MemUsage -split '/',2)[0]).Trim();$io=$m.BlockIO -split '/',2
        $rows.Add([pscustomobject]@{timestamp_utc=$timestamp;snapshot=$snapshotNumber;service=$container.Service;collection_ms=[long]($completed-$start).TotalMilliseconds;cpu_percent=$m.CPUPerc.TrimEnd('%');memory_usage=$m.MemUsage;memory_bytes=(Get-Bytes $memValue);block_io_read_bytes=(Get-Bytes $io[0].Trim());block_io_write_bytes=(Get-Bytes $io[1].Trim());pg_connections=[int]$db[0];pg_commits=[long]$db[1];pg_reads=[long]$db[2];pg_deadlocks=[long]$db[3];pg_database_bytes=$dbBytes;api_working_set_bytes=$apiWorking;api_private_bytes=$apiPrivate;api_cpu_seconds=$apiCpu})
    }
    $health=@(& $dockerExe inspect --format '{{.State.Status}}|{{.State.Health.Status}}' $ids)
    if($LASTEXITCODE -ne 0 -or @($health|Where-Object {$_ -ne 'running|healthy'}).Count){throw 'An isolated QA service became unhealthy; sampler stopped.'}
    $nextDue=$nextDue.AddSeconds($SampleIntervalSeconds)
    if([DateTime]::UtcNow -gt $nextDue){$nextDue=[DateTime]::UtcNow;$missedDeadlines++}
}
if($rows.Count -eq 0){throw 'Sampler produced no valid service rows.'}
$rows|Export-Csv -LiteralPath $OutputPath -NoTypeInformation -Encoding utf8
$check=Import-Csv -LiteralPath $OutputPath
if($check.Count -ne $rows.Count -or @($check|Where-Object {$_.timestamp_utc -notmatch '^\d{4}-\d\d-\d\dT.*Z$' -or $_.service -notin @('postgres','garage','clamav')}).Count){throw 'Sampler CSV validation failed.'}
$sorted=@($intervals|Sort-Object);$median=if($sorted.Count){[Math]::Round($sorted[[int][Math]::Floor(($sorted.Count-1)/2)],0)}else{0};$min=if($sorted.Count){[Math]::Round($sorted[0],0)}else{0};$max=if($sorted.Count){[Math]::Round($sorted[-1],0)}else{0}
$groups=@($check|Select-Object -ExpandProperty snapshot -Unique).Count;$expectedRows=$groups*3;$missingRows=$expectedRows-$check.Count
Write-Output "Sampler success: snapshots=$groups; rows=$($check.Count); missing_service_rows=$missingRows; missed_deadlines=$missedDeadlines; interval_ms_min_median_max=$min/$median/$max; postgres_database_bytes_delta=$($lastDbBytes-$firstDbBytes); garage_block_io_write_bytes_delta=$($lastGarageWrite-$firstGarageWrite); errors=$($errors.Count); csv=$OutputPath"
