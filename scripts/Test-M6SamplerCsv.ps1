# Validate measured M6 sampler cadence and per-snapshot service coverage.
# Independent of Docker and secrets; suitable for CI and offline QA evidence review.
[CmdletBinding()]
param(
    [Parameter(Mandatory=$true)][string]$CsvPath,
    [ValidateRange(1,60)][int]$SampleIntervalSeconds=1,
    [ValidateRange(0,10000)][int]$ToleranceMilliseconds=500,
    [ValidateRange(2,100000)][int]$MinimumSnapshots=3
)
$ErrorActionPreference='Stop'
if(-not (Test-Path -LiteralPath $CsvPath -PathType Leaf)){throw 'CSV file not found'}
$rows=@(Import-Csv -LiteralPath $CsvPath)
if($rows.Count -lt $MinimumSnapshots*3){throw 'Too few service rows'}
$required=@('timestamp_utc','snapshot','service')
foreach($column in $required){
    if(-not ($rows[0].PSObject.Properties.Name -contains $column)){throw "Missing CSV column: $column"}
}
$services=@('postgres','garage','clamav')
$grouped=@($rows | Group-Object -Property snapshot)
if($grouped.Count -lt $MinimumSnapshots){throw 'Insufficient sample groups'}
$intervals=[Collections.Generic.List[double]]::new()
$previousTime=$null
$previousNumber=$null
foreach($group in @($grouped | Sort-Object {[int]$_.Name})){
    if($group.Count -ne 3){throw "Snapshot $($group.Name) does not contain three service rows"}
    $names=@($group.Group | ForEach-Object {$_.service} | Sort-Object)
    if(($names -join ',') -ne 'clamav,garage,postgres'){throw "Snapshot $($group.Name) has duplicate or unexpected services"}
    $number=0
    if(-not [int]::TryParse($group.Name,[ref]$number) -or $number -le 0){throw 'Invalid snapshot number'}
    if($null -ne $previousNumber -and $number -ne $previousNumber+1){throw "Missing snapshot number before $number"}
    $previousNumber=$number
    $timestamps=@($group.Group | Select-Object -ExpandProperty timestamp_utc -Unique)
    if($timestamps.Count -ne 1){throw "Snapshot $number has inconsistent timestamps"}
    $stamp=[DateTimeOffset]::MinValue
    if(-not [DateTimeOffset]::TryParse($timestamps[0],[Globalization.CultureInfo]::InvariantCulture,[Globalization.DateTimeStyles]::RoundtripKind,[ref]$stamp)){throw "Snapshot $number has an invalid timestamp"}
    if($stamp.Offset -ne [TimeSpan]::Zero){throw "Snapshot $number timestamp must be UTC"}
    if($null -ne $previousTime){
        $gap=($stamp-$previousTime).TotalMilliseconds
        if($gap -le 0){throw 'Snapshot timestamps are not strictly increasing'}
        $intervals.Add($gap)
    }
    $previousTime=$stamp
}
$sorted=@($intervals | Sort-Object)
if($sorted.Count -lt 1){throw 'No intervals to validate'}
$min=[Math]::Round($sorted[0],1)
$median=[Math]::Round($sorted[[int][Math]::Floor(($sorted.Count-1)/2)],1)
$max=[Math]::Round($sorted[-1],1)
$expectedMs=$SampleIntervalSeconds*1000
$allowedMax=$expectedMs+$ToleranceMilliseconds
Write-Output "M6 CSV verified: snapshots=$($grouped.Count) rows=$($rows.Count) interval_ms_min_median_max=$min/$median/$max allowed_max_ms=$allowedMax"
if($max -gt $allowedMax){throw "Cadence failed: maximum measured interval $max ms exceeds $allowedMax ms"}
