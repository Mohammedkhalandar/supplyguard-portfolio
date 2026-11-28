# Experimental streaming sampler. Runs ONLY against the isolated M6 QA Compose project.
# This does not replace Measure-M6LoadResources.ps1 until a Windows QA run passes.
[CmdletBinding()]
param(
    [ValidateRange(5,3600)][int]$DurationSeconds=30,
    [ValidateRange(1,60)][int]$SampleIntervalSeconds=1,
    [ValidateRange(1000,10000)][int]$MaxIntervalMilliseconds=1500,
    [ValidatePattern('^[A-Za-z_][A-Za-z0-9_]{0,62}$')][string]$DatabaseName='supplyguard_m6_qa_20261128',
    [ValidateRange(0,2147483647)][int]$ApiProcessId=0,
    [string]$OutputPath
)
$ErrorActionPreference='Stop'
. (Join-Path $PSScriptRoot 'M6DockerStatsParser.ps1')
$project='supplyguard-m6-loadtest'
$dockerExe=Join-Path $env:LOCALAPPDATA 'Programs\DockerDesktop\resources\bin\docker.exe'
if(-not (Test-Path -LiteralPath $dockerExe -PathType Leaf)) {
    $cmd=Get-Command docker.exe -ErrorAction SilentlyContinue
    if(-not $cmd){throw 'Docker CLI unavailable'}
    $dockerExe=$cmd.Source
}
$ids=@(& $dockerExe ps -q --filter "label=com.docker.compose.project=$project")
if($LASTEXITCODE -ne 0 -or $ids.Count -ne 3){throw 'Expected exactly three isolated running containers'}
$containers=@()
foreach($id in $ids){
    $line=@(& $dockerExe inspect --format '{{.Name}}|{{.State.Status}}|{{.State.Health.Status}}|{{json .Config.Labels}}' $id)
    if($LASTEXITCODE -ne 0 -or $line.Count -ne 1){throw 'Inspect failed'}
    $parts=$line[0].Split('|',4)
    if($parts.Count -ne 4 -or $parts[1] -ne 'running' -or $parts[2] -ne 'healthy'){throw 'Isolated container unhealthy'}
    $service=($parts[3]|ConvertFrom-Json).'com.docker.compose.service'
    if($service -notin @('postgres','garage','clamav')){throw 'Unexpected Compose service'}
    $containers+= [pscustomobject]@{Id=$id;Name=$parts[0].TrimStart('/');Service=$service}
}
if(@($containers.Service|Sort-Object -Unique).Count -ne 3){throw 'Missing isolated service'}
if(-not $env:PGPASSWORD){throw 'Load PGPASSWORD from protected local storage first'}
$psql=(Get-Command psql.exe -ErrorAction SilentlyContinue)
if(-not $psql){throw 'psql.exe not found on PATH'}
if($ApiProcessId -gt 0 -and (Get-Process -Id $ApiProcessId -ErrorAction Stop).ProcessName -notmatch '^java(w)?$'){throw 'API PID must be Java'}
if(-not $OutputPath){$OutputPath=Join-Path $env:TEMP ('sg-m6-stream-{0}.csv' -f (Get-Date -Format 'yyyyMMdd-HHmmss'))}
$OutputPath=[IO.Path]::GetFullPath($OutputPath)
$dir=[IO.Path]::GetDirectoryName($OutputPath)
if(-not (Test-Path -LiteralPath $dir -PathType Container)){throw 'Output directory does not exist'}
$stdout=Join-Path $dir ('sg-m6-docker-stream-{0}.jsonl' -f [guid]::NewGuid().ToString('N'))
$stderr="$stdout.err"
$rows=[Collections.Generic.List[object]]::new()
$timings=[Collections.Generic.List[double]]::new()
$missed=0;$invalid=0;$lastTimestamp=$null;$snapshot=0
$latest=@{};$fresh=@{}
$watch=[Diagnostics.Stopwatch]::StartNew()
$startUtc=[DateTime]::UtcNow
$proc=$null;$reader=$null
try{
    # Streaming Docker stats avoids the expensive new --no-stream command per sample.
    # Redirection files are transient; never include access credentials or bearer tokens.
    # Start-Process joins ArgumentList values; quote the format containing a space explicitly.
    $args=@('stats','--format="{{json .}}"') + @($ids)
    $proc=Start-Process -FilePath $dockerExe -ArgumentList $args -NoNewWindow -PassThru -RedirectStandardOutput $stdout -RedirectStandardError $stderr
    $readyDeadline=[DateTime]::UtcNow.AddSeconds(12)
    do{
        Start-Sleep -Milliseconds 200
        if($proc.HasExited){throw 'Docker stats stream exited early'}
        if((Test-Path -LiteralPath $stdout) -and (Get-Item -LiteralPath $stdout).Length -gt 0){break}
    }while([DateTime]::UtcNow -lt $readyDeadline)
    if(-not (Test-Path -LiteralPath $stdout)){throw 'Docker stats stream never produced output'}
    $file=[IO.File]::Open($stdout,[IO.FileMode]::Open,[IO.FileAccess]::Read,[IO.FileShare]::ReadWrite)
    $reader=[IO.StreamReader]::new($file)
    $query='SELECT numbackends,xact_commit,blks_read,deadlocks,pg_database_size(current_database()) FROM pg_stat_database WHERE datname=current_database();'
    $nextDue=$watch.Elapsed.TotalSeconds
    $finish=$nextDue+$DurationSeconds
    while($watch.Elapsed.TotalSeconds -lt $finish) {
        $remaining=$nextDue-$watch.Elapsed.TotalSeconds
        if($remaining -gt 0){Start-Sleep -Milliseconds ([int][Math]::Ceiling($remaining*1000))}
        $timestamp=[DateTime]::UtcNow
        while($true) {
            $line=$reader.ReadLine()
            if($null -eq $line){break}
            $data=ConvertFrom-M6DockerStatsRecord -Line $line
            if($null -eq $data){
                if(-not [string]::IsNullOrWhiteSpace((Remove-M6DockerTerminalControls -Line $line))){$invalid++}
                continue
            }
            if($data.Name -and @($containers.Name) -contains $data.Name){
                $latest[$data.Name]=$data
                $fresh[$data.Name]=$true
            }
        }
        $snapshot++
        # A complete fresh frame is required. Duplicate/stale Docker readings are never claimed.
        $complete=($containers | Where-Object {-not $fresh.ContainsKey($_.Name)}).Count -eq 0
        if(-not $complete){
            $missed++
        } else {
            $pg=@(& $psql.Source -X -w -h 127.0.0.1 -p 55448 -U supplyguard -d $DatabaseName -At -F ',' -c $query 2>$null)
            if($LASTEXITCODE -ne 0 -or $pg.Count -ne 1 -or $pg[0] -notmatch '^\d+,\d+,\d+,\d+,\d+$'){throw 'PostgreSQL metrics query failed'}
            $db=$pg[0].Split(',')
            $apiWorking='';$apiPrivate=''
            if($ApiProcessId -gt 0){
                $api=Get-Process -Id $ApiProcessId -ErrorAction Stop
                $apiWorking=$api.WorkingSet64;$apiPrivate=$api.PrivateMemorySize64
            }
            foreach($c in $containers){
                $m=$latest[$c.Name]
                if(-not $m){throw 'Missing Docker stats record'}
                $rows.Add([pscustomobject]@{
                    timestamp_utc=$timestamp.ToString('o',[Globalization.CultureInfo]::InvariantCulture)
                    snapshot=$snapshot;service=$c.Service;cpu_percent=$m.CPUPerc.TrimEnd('%')
                    memory_usage=$m.MemUsage;block_io=$m.BlockIO
                    pg_connections=[int]$db[0];pg_commits=[long]$db[1]
                    pg_reads=[long]$db[2];pg_deadlocks=[long]$db[3];pg_database_bytes=[long]$db[4]
                    api_working_set_bytes=$apiWorking;api_private_bytes=$apiPrivate
                })
            }
            if($null -ne $lastTimestamp){$timings.Add(($timestamp-$lastTimestamp).TotalMilliseconds)}
            $lastTimestamp=$timestamp
        }
        $fresh.Clear()
        $nextDue+=$SampleIntervalSeconds
        if($watch.Elapsed.TotalSeconds -gt $nextDue+$SampleIntervalSeconds){$nextDue=$watch.Elapsed.TotalSeconds;$missed++}
        if($proc.HasExited){throw 'Docker stats stream terminated during sampling'}
    }
    $health=@(& $dockerExe inspect --format '{{.State.Status}}|{{.State.Health.Status}}' $ids)
    if($LASTEXITCODE -ne 0 -or @($health | Where-Object {$_ -ne 'running|healthy'}).Count -ne 0){throw 'An isolated QA service became unhealthy'}
    $rows|Export-Csv -LiteralPath $OutputPath -NoTypeInformation -Encoding utf8
    if($rows.Count -lt 6){throw "Insufficient successful snapshots; rows=$($rows.Count); missed=$missed; invalid=$invalid; csv=$OutputPath"}
    $check=@(Import-Csv -LiteralPath $OutputPath)
    if($check.Count -ne $rows.Count -or $rows.Count%3 -ne 0){throw 'Invalid exported rows'}
    $sorted=@($timings|Sort-Object)
    $median=if($sorted.Count){[Math]::Round($sorted[[int][Math]::Floor(($sorted.Count-1)/2)],0)}else{0}
    $min=if($sorted.Count){[Math]::Round($sorted[0],0)}else{0}
    $max=if($sorted.Count){[Math]::Round($sorted[-1],0)}else{0}
    Write-Output "Sampler completed: snapshots=$($rows.Count/3); missed=$missed; invalid_stream_lines=$invalid; interval_ms_min_median_max=$min/$median/$max; csv=$OutputPath"
    # A valid CSV does not establish the mandated one-second cadence.
    # Fail closed when any observed sampling interval exceeds the allowed threshold.
    if($timings.Count -lt 2){throw 'Insufficient intervals to verify cadence'}
    if($max -gt $MaxIntervalMilliseconds){throw "Sampling cadence gate failed: observed maximum $max ms exceeds $MaxIntervalMilliseconds ms"}
    if($missed -gt 0 -or $invalid -gt 0){throw 'Sampling gaps or malformed readings: see summary'}
}catch{
    if($rows.Count -gt 0){$rows|Export-Csv -LiteralPath $OutputPath -NoTypeInformation -Encoding utf8}
    throw "$($_.Exception.Message); snapshots=$($rows.Count/3); missed=$missed; invalid=$invalid; csv=$OutputPath"
}finally{
    if($reader){$reader.Dispose()}
    if($proc -and -not $proc.HasExited){Stop-Process -Id $proc.Id -Force -ErrorAction SilentlyContinue}
    # Keep temporary stream artifacts only during execution; CSV is the retained report.
    Remove-Item -LiteralPath $stdout,$stderr -Force -ErrorAction SilentlyContinue
}
