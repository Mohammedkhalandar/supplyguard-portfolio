function Remove-M6DockerTerminalControls {
    [CmdletBinding()]
    param([Parameter(Mandatory=$true)][AllowEmptyString()][string]$Line)
    $escape=[string][char]27
    $clean=[regex]::Replace($Line,"$escape\[[0-?]*[ -/]*[@-~]",'')
    return ([regex]::Replace($clean,'[\x00-\x08\x0B-\x1F\x7F]','').Trim())
}

function ConvertFrom-M6DockerStatsRecord {
    [CmdletBinding()]
    param([Parameter(Mandatory=$true)][AllowEmptyString()][string]$Line)
    $clean=Remove-M6DockerTerminalControls -Line $Line
    if([string]::IsNullOrWhiteSpace($clean)){return $null}
    $match=[regex]::Match($clean,'\{[^{}]*\}')
    if(-not $match.Success){return $null}
    try {$record=ConvertFrom-Json -InputObject $match.Value -ErrorAction Stop}
    catch {return $null}
    if($null -eq $record -or [string]::IsNullOrWhiteSpace([string]$record.Name)){return $null}
    return $record
}