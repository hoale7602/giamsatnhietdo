param(
    [Parameter(Mandatory=$true)][string]$SerialJsonl,
    [Parameter(Mandatory=$true)][guid]$DeviceId,
    [Parameter(Mandatory=$true)][DateTimeOffset]$StartedAt,
    [Parameter(Mandatory=$true)][DateTimeOffset]$FinishedAt,
    [ValidateRange(0,720)][int]$MinimumHours=72
)
$ErrorActionPreference='Stop'
if ($FinishedAt -le $StartedAt) { throw 'The pilot interval must be positive' }
$start=$StartedAt.ToUnixTimeMilliseconds()
$finish=$FinishedAt.ToUnixTimeMilliseconds()
$firstMinute=[long][Math]::Ceiling($start/60000)
$endMinute=[long][Math]::Floor($finish/60000)
$ackIds=[Collections.Generic.HashSet[string]]::new([StringComparer]::Ordinal)
$lastSerialAt=$StartedAt
$serialGaps=0
$reboots=0
$replay=$false
$serialFile=[IO.File]::Open((Resolve-Path -LiteralPath $SerialJsonl).Path,[IO.FileMode]::Open,[IO.FileAccess]::Read,[IO.FileShare]::ReadWrite)
$serialReader=[IO.StreamReader]::new($serialFile)
try {
    while ($null -ne ($line=$serialReader.ReadLine())) {
        try { $row=ConvertFrom-Json -InputObject $line -AsHashtable -DateKind String }
        catch { if ($serialReader.EndOfStream) { break } else { throw } }
        if ($row.category -ne 'serial') { continue }
        if ($row.text -match '^LOG_BEGIN(?:$|:)') { $replay=$true; continue }
        if ($row.text -eq 'LOG_END') { $replay=$false; continue }
        $reset=$row.text -match '^(rst:|ESP-ROM:)'
        if ($reset) { $replay=$false }
        if ($replay) { continue }
        $at=[DateTimeOffset]$row.at
        if ($at -lt $StartedAt) { continue }
        if ($at -gt $FinishedAt) { break }
        if (($at-$lastSerialAt).TotalSeconds -gt 30) { $serialGaps++ }
        $lastSerialAt=$at
        if ($reset) { $reboots++ }
        if ($row.text -match '\[DELIVERY\] id=([a-f0-9]{32}-\d+) code=200 ') { [void]$ackIds.Add($Matches[1]) }
    }
} finally { $serialReader.Dispose() }
$ackCount=$ackIds.Count

$conn=[System.Data.SqlClient.SqlConnection]::new('Server=localhost;Database=TemperatureMonitor;Integrated Security=true;TrustServerCertificate=true;Connection Timeout=5')
$liveCount=0
$gapCount=0
$maxGap=0L
$previous=$start
$historyCount=0
$historyReceivedByFinish=0
try {
    $conn.Open()
    $cmd=$conn.CreateCommand()
    $cmd.CommandTimeout=20
    $cmd.Parameters.Add('@device',[System.Data.SqlDbType]::VarChar,36).Value=$DeviceId.ToString()
    $cmd.Parameters.Add('@start',[System.Data.SqlDbType]::BigInt).Value=$start-30000
    # An ACK in the serial window may refer to a recent receipt committed just before the window.
    $cmd.Parameters.Add('@finish',[System.Data.SqlDbType]::BigInt).Value=$finish
    $cmd.CommandText='SELECT sample_id,received_at,accepted_live FROM telemetry_receipts WHERE device_id=@device AND completed=1 AND received_at BETWEEN @start AND @finish ORDER BY received_at'
    $reader=$cmd.ExecuteReader()
    try {
        while ($reader.Read()) {
            [void]$ackIds.Remove($reader.GetString(0))
            $receiptAt=$reader.GetInt64(1)
            if (!$reader.GetBoolean(2) -or $receiptAt -lt $start) { continue }
            $gap=$receiptAt-$previous
            if ($gap -gt 30000) { $gapCount++ }
            $maxGap=[Math]::Max($maxGap,$gap)
            $previous=$receiptAt
            $liveCount++
        }
    } finally { $reader.Dispose() }
    $gap=$finish-$previous
    if ($gap -gt 30000) { $gapCount++ }
    $maxGap=[Math]::Max($maxGap,$gap)
    $cmd.Parameters.Add('@firstMinute',[System.Data.SqlDbType]::BigInt).Value=$firstMinute
    $cmd.Parameters.Add('@endMinute',[System.Data.SqlDbType]::BigInt).Value=$endMinute
    # A late backfill can replace the representative row for a minute. Count coverage at the audit snapshot.
    $cmd.CommandText='SELECT COUNT(*), COALESCE(SUM(CASE WHEN received_at<=@finish THEN 1 ELSE 0 END),0) FROM telemetry_history WHERE device_id=@device AND utc_minute>=@firstMinute AND utc_minute<@endMinute'
    $reader=$cmd.ExecuteReader()
    try {
        if ($reader.Read()) { $historyCount=$reader.GetInt32(0); $historyReceivedByFinish=$reader.GetInt32(1) }
    } finally { $reader.Dispose() }
} finally { $conn.Dispose() }
$hours=($FinishedAt-$StartedAt).TotalHours
$expectedMinutes=[Math]::Max(0,$endMinute-$firstMinute)
$serialCurrent=($FinishedAt-$lastSerialAt).TotalSeconds -le 30 -and !$serialGaps
$passed=$hours -ge $MinimumHours -and $serialCurrent -and $ackCount -gt 0 -and $liveCount -gt 0 -and !$gapCount -and !$reboots -and !$ackIds.Count -and $historyCount -eq $expectedMinutes
[ordered]@{
    passed=$passed; startedAt=$StartedAt.ToString('o'); finishedAt=$FinishedAt.ToString('o'); hours=$hours
    liveReceipts=$liveCount; gapsOver30s=$gapCount; maxLiveGapMs=$maxGap; reboots=$reboots
    historyMinutes=$historyCount; expectedHistoryMinutes=$expectedMinutes; currentHistoryRowsReceivedByFinish=$historyReceivedByFinish
    auditedAt=[DateTimeOffset]::Now.ToString('o'); serialCurrent=$serialCurrent; serialGapsOver30s=$serialGaps
    acknowledged=$ackCount
    acknowledgedWithoutReceipt=@($ackIds)
} | ConvertTo-Json -Depth 4
if (!$passed) { exit 1 }
