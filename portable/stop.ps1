# Vid2Note Windows 便携版停止脚本（PowerShell 5 兼容）
# 读取 data/config/runtime.json 中的进程号并结束进程树（含后端拉起的 ASR Sidecar 子进程）。
$ErrorActionPreference = 'Continue'

$Root = $PSScriptRoot
$DataDir = Join-Path $Root 'data'
$ConfigDir = Join-Path $DataDir 'config'
$RuntimeFile = Join-Path $ConfigDir 'runtime.json'
$Jre = Join-Path $Root 'runtime\jre\bin\javaw.exe'

function Get-ProcessPathSafe([int]$procId) {
  try {
    $p = Get-Process -Id $procId -ErrorAction Stop
    if ($p.Path) { return $p.Path }
  } catch { }
  try {
    $cim = Get-CimInstance Win32_Process -Filter "ProcessId=$procId" -ErrorAction Stop
    if ($cim -and $cim.ExecutablePath) { return $cim.ExecutablePath }
  } catch { }
  return $null
}

function Stop-ProcessTree([int]$procId) {
  $path = Get-ProcessPathSafe $procId
  if ($path -eq $null) { return $false }
  if (-not [string]::Equals($path, $Jre, [System.StringComparison]::OrdinalIgnoreCase)) {
    return $false
  }
  try { & taskkill.exe /PID $procId /T /F *> $null } catch { }
  for ($i = 0; $i -lt 20; $i++) {
    $alive = $false
    try { $alive = (Get-Process -Id $procId -ErrorAction Stop) -ne $null } catch { $alive = $false }
    if (-not $alive) { break }
    Start-Sleep -Milliseconds 250
  }
  try { $p = Get-Process -Id $procId -ErrorAction Stop; if ($p) { Stop-Process -Id $procId -Force -ErrorAction SilentlyContinue } } catch { }
  return $true
}

$stopped = $false

if (Test-Path $RuntimeFile) {
  $pidValue = 0
  try {
    $rt = ([System.IO.File]::ReadAllText($RuntimeFile, [System.Text.Encoding]::UTF8)) | ConvertFrom-Json
    $pidValue = [int]$rt.pid
  } catch { }
  if ($pidValue -gt 0) {
    $didStop = Stop-ProcessTree $pidValue
    if ($didStop) {
      Write-Host "已停止 Vid2Note（PID $pidValue）。" -ForegroundColor Green
      $stopped = $true
    }
  }
  try { Remove-Item -Force $RuntimeFile -ErrorAction SilentlyContinue } catch { }
}

# 兜底：若存在 ASR Sidecar 独立 pid 文件（扩展包安装后由后端写出），一并停止
$asrPidFile = Join-Path $DataDir 'asr\sidecar.pid'
if (Test-Path $asrPidFile) {
  $asrPid = 0
  try { $asrPid = [int](([System.IO.File]::ReadAllText($asrPidFile, [System.Text.Encoding]::UTF8)).Trim()) } catch { }
  if ($asrPid -gt 0) {
    try {
      $p = Get-Process -Id $asrPid -ErrorAction Stop
      if ($p) {
        & taskkill.exe /PID $asrPid /T /F *> $null
        Write-Host "已停止本地语音识别（PID $asrPid）。"
      }
    } catch { }
  }
  try { Remove-Item -Force $asrPidFile -ErrorAction SilentlyContinue } catch { }
}

if (-not $stopped) {
  Write-Host '未检测到正在运行的 Vid2Note。'
}
exit 0
