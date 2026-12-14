param(
    [Parameter(Mandatory=$true)][string]$Output,
    [int]$DurationSeconds = 259200,
    [int]$IntervalSeconds = 15
)
$ErrorActionPreference = 'Stop'
if ($DurationSeconds -lt 1 -or $IntervalSeconds -lt 1) { throw 'Durations must be positive' }
$outputDirectory = [IO.Path]::GetFullPath($Output)
New-Item -ItemType Directory -Force -Path $outputDirectory | Out-Null
$statusPath = Join-Path $outputDirectory 'status.json'
$recordsPath = Join-Path $outputDirectory 'snapshots.jsonl'
$stopPath = Join-Path $outputDirectory 'STOP'
if (Test-Path -LiteralPath $stopPath) { throw 'STOP exists; choose a new recording directory' }
$clock = [Diagnostics.Stopwatch]::StartNew()
$started = [DateTimeOffset]::Now.ToOffset([TimeSpan]::FromHours(7))
$startEpoch = $started.ToUnixTimeMilliseconds()
$state = [ordered]@{pid=$PID;startedAt=$started.ToString('o');durationSeconds=$DurationSeconds;state='RUNNING';snapshots=0;sqlErrors=0;updatedAt=$started.ToString('o')}
function Read-AuditRows($Connection, [string]$Query, $Parameters=@{}) {
    $command=$Connection.CreateCommand(); $command.CommandText=$Query; $command.CommandTimeout=5
    foreach ($key in $Parameters.Keys) { [void]$command.Parameters.AddWithValue($key,$Parameters[$key]) }
    try {
        $reader=$command.ExecuteReader()
        try {
            while ($reader.Read()) {
                $row=[ordered]@{}
                for ($i=0;$i -lt $reader.FieldCount;$i++) { $row[$reader.GetName($i)]=if ($reader.IsDBNull($i)) {$null} else {$reader.GetValue($i)} }
                [pscustomobject]$row
            }
        } finally { $reader.Dispose() }
    } finally { $command.Dispose() }
}
try {
    while ($clock.Elapsed.TotalSeconds -lt $DurationSeconds -and !(Test-Path -LiteralPath $stopPath)) {
        $at=[DateTimeOffset]::Now.ToOffset([TimeSpan]::FromHours(7))
        $snapshot=[ordered]@{at=$at.ToString('o');elapsedSeconds=[int]$clock.Elapsed.TotalSeconds}
        $connection=New-Object System.Data.SqlClient.SqlConnection 'Server=localhost;Database=TemperatureMonitor;Integrated Security=true;TrustServerCertificate=true;Connection Timeout=5'
        try {
            $connection.Open()
            $snapshot.sqlStage='devices'
            $snapshot.devices=@(Read-AuditRows $connection 'SELECT id,firmware_version,ip_address,telemetry_transport,telemetry_network,last_seen_at,last_sampled_at,report_interval_seconds FROM devices WHERE status=''APPROVED''')
            $snapshot.sqlStage='outbox'
            $snapshot.outbox=@(Read-AuditRows $connection 'SELECT consumer,COUNT(*) AS pending,MIN(created_at) AS oldest_pending_at FROM telemetry_outbox WHERE completed_at IS NULL GROUP BY consumer')
            $snapshot.sqlStage='coverage'
            $snapshot.coverage=@(Read-AuditRows $connection 'SELECT device_id,COUNT(*) AS live_samples,COUNT(DISTINCT received_at/60000) AS minutes_with_live,MIN(received_at) AS first_received_at,MAX(received_at) AS last_received_at FROM telemetry_receipts WHERE accepted_live=1 AND completed=1 AND received_at>=@start GROUP BY device_id' @{'@start'=$startEpoch})
            $snapshot.sql='OK'
        } catch {
            $sqlError=$_.Exception.GetBaseException()
            $snapshot.sql='ERROR';$snapshot.sqlError=$sqlError.GetType().Name
            if ($sqlError -is [System.Data.SqlClient.SqlException]) { $snapshot.sqlNumber=$sqlError.Number }
            $state.sqlErrors++
        }
        finally { $connection.Dispose() }
        $client=[Net.Http.HttpClient]::new();$client.Timeout=[TimeSpan]::FromSeconds(3)
        try { $response=$client.GetAsync('http://127.0.0.1:8080/').GetAwaiter().GetResult();$snapshot.httpStatus=[int]$response.StatusCode;$response.Dispose() }
        catch { $snapshot.httpStatus=$null;$snapshot.httpError=$_.Exception.GetType().Name }
        finally { $client.Dispose() }
        $snapshot | ConvertTo-Json -Depth 7 -Compress | Add-Content -LiteralPath $recordsPath -Encoding utf8
        $state.snapshots++;$state.updatedAt=$at.ToString('o');$state.elapsedSeconds=[int]$clock.Elapsed.TotalSeconds
        $temporary=Join-Path $outputDirectory 'status.tmp'
        $state | ConvertTo-Json | Set-Content -LiteralPath $temporary -Encoding utf8
        for ($statusAttempt=0;$statusAttempt -lt 4;$statusAttempt++) {
            try { Move-Item -LiteralPath $temporary -Destination $statusPath -Force -ErrorAction Stop; break }
            catch [IO.IOException], [UnauthorizedAccessException] {
                if ($statusAttempt -eq 3) { Write-Warning 'Status replacement blocked; SQL recording continues.' }
                else { Start-Sleep -Milliseconds 50 }
            }
        }
        # Short sleeps allow STOP to release the monitor promptly.
        for ($i=0;$i -lt $IntervalSeconds -and !(Test-Path -LiteralPath $stopPath);$i++) { Start-Sleep -Seconds 1 }
    }
    $state.state=if (Test-Path -LiteralPath $stopPath) {'STOPPED'} else {'COMPLETED'}
} finally {
    $state.updatedAt=[DateTimeOffset]::Now.ToOffset([TimeSpan]::FromHours(7)).ToString('o')
    $state.elapsedSeconds=[int]$clock.Elapsed.TotalSeconds
    $state | ConvertTo-Json | Set-Content -LiteralPath $statusPath -Encoding utf8
}
