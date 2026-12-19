param(
    [int]$BackendPort = 18081,
    [int]$FrontendPort = 5173,
    [string]$DataDir = "",
    [switch]$KeepAlive
)

$ErrorActionPreference = "Stop"
$root = Split-Path -Parent $PSScriptRoot
if ([string]::IsNullOrWhiteSpace($DataDir)) {
    $DataDir = Join-Path $root ".tmp\dev-live-data"
}
$DataDir = [IO.Path]::GetFullPath($DataDir)
$logDir = if ($BackendPort -eq 18081 -and $FrontendPort -eq 5173) {
    Join-Path $root ".tmp\dev-live-logs"
} else {
    Join-Path $root ".tmp\dev-logs-$BackendPort"
}
$tmpDir = Join-Path $DataDir "tmp"
New-Item -ItemType Directory -Force -Path $logDir, $tmpDir | Out-Null

function Get-ListenerPid([int]$Port) {
    $conn = Get-NetTCPConnection -State Listen -ErrorAction SilentlyContinue |
        Where-Object { $_.LocalPort -eq $Port } | Select-Object -First 1
    if ($conn) { return [int]$conn.OwningProcess }
    return $null
}

foreach ($port in @($BackendPort, $FrontendPort)) {
    $ownerPid = Get-ListenerPid $port
    if ($ownerPid) { throw "Port $port is already in use by PID $ownerPid" }
}

$java = Join-Path $root ".tmp\package-stage\runtime\bin\java.exe"
if (-not (Test-Path $java)) {
    $javaCmd = Get-Command java -ErrorAction SilentlyContinue
    if (-not $javaCmd) { throw "Java runtime not found" }
    $java = $javaCmd.Source
}
$jar = Join-Path $root "backend\target\superstar-api-0.0.1-SNAPSHOT.jar"
if (-not (Test-Path $jar)) { throw "Backend jar not found: $jar" }
$node = (Get-Command node -ErrorAction Stop).Source
$preview = Join-Path $root "scripts\preview.mjs"

$env:SUPERSTAR_DATA_DIR = $DataDir
$env:SUPERSTAR_PYTHON = "python"
$env:SUPERSTAR_WORKER_SCRIPT = Join-Path $root "service\worker.py"
$env:TEMP = $tmpDir
$env:TMP = $tmpDir

$beOut = Join-Path $logDir "backend.run.log"
$beErr = Join-Path $logDir "backend.err.log"
$be = Start-Process -FilePath $java -ArgumentList @(
    "-jar", $jar,
    "--server.address=127.0.0.1",
    "--server.port=$BackendPort",
    "--superstar.exit-on-idle=true"
) -WorkingDirectory (Join-Path $root "backend") -RedirectStandardOutput $beOut -RedirectStandardError $beErr -WindowStyle Hidden -PassThru

try {
    $deadline = (Get-Date).AddSeconds(45)
    $healthy = $false
    while ((Get-Date) -lt $deadline) {
        if ($be.HasExited) { throw "Backend exited early with code $($be.ExitCode)" }
        try {
            $r = Invoke-WebRequest -UseBasicParsing "http://127.0.0.1:$BackendPort/actuator/health" -TimeoutSec 2
            if ($r.StatusCode -eq 200) { $healthy = $true; break }
        } catch { }
        Start-Sleep -Milliseconds 500
    }
    if (-not $healthy) { throw "Backend health check timed out" }

    $feOut = Join-Path $logDir "frontend.run.log"
    $feErr = Join-Path $logDir "frontend.err.log"
    $fe = Start-Process -FilePath $node -ArgumentList @(
        $preview, "$FrontendPort", "http://127.0.0.1:$BackendPort"
    ) -WorkingDirectory $root -RedirectStandardOutput $feOut -RedirectStandardError $feErr -WindowStyle Hidden -PassThru

    $deadline = (Get-Date).AddSeconds(15)
    $ready = $false
    while ((Get-Date) -lt $deadline) {
        if ($fe.HasExited) { throw "Frontend exited early with code $($fe.ExitCode)" }
        try {
            $r = Invoke-WebRequest -UseBasicParsing "http://127.0.0.1:$FrontendPort/" -TimeoutSec 2
            if ($r.StatusCode -eq 200) { $ready = $true; break }
        } catch { }
        Start-Sleep -Milliseconds 300
    }
    if (-not $ready) { throw "Frontend readiness check timed out" }
} catch {
    foreach ($proc in @($be, $fe)) {
        if ($proc -and -not $proc.HasExited) {
            Stop-Process -Id $proc.Id -Force -ErrorAction SilentlyContinue
        }
    }
    throw
}

Set-Content -Path (Join-Path $logDir "backend.pid") -Value $be.Id -Encoding ascii
Set-Content -Path (Join-Path $logDir "frontend.pid") -Value $fe.Id -Encoding ascii

Write-Output "Frontend: http://127.0.0.1:$FrontendPort"
Write-Output "Backend:  http://127.0.0.1:$BackendPort"
Write-Output "DataDir:  $DataDir"
Write-Output "Mode:     exit-on-idle=true"

if ($KeepAlive) {
    while (-not $be.HasExited -and -not $fe.HasExited) {
        Start-Sleep -Seconds 1
        $be.Refresh()
        $fe.Refresh()
    }
    if (-not $be.HasExited) { Stop-Process -Id $be.Id -Force -ErrorAction SilentlyContinue }
    if (-not $fe.HasExited) { Stop-Process -Id $fe.Id -Force -ErrorAction SilentlyContinue }
}
