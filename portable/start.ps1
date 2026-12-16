# Vid2Note Windows 便携版启动器（PowerShell 5 兼容）
# 首次运行自动生成 data/config/secrets.env（随机密钥）、选择空闲端口、后台启动自带的 JRE 与 jar，
# 健康检查通过后自动打开浏览器。所有数据都在本目录 data/ 下，不写注册表、不依赖 Docker/系统 Java。
$ErrorActionPreference = 'Continue'

$Root = $PSScriptRoot
$DataDir = Join-Path $Root 'data'
$ConfigDir = Join-Path $DataDir 'config'
$LogDir = Join-Path $DataDir 'logs'
$FilesDir = Join-Path $DataDir 'files'
$RuntimeFile = Join-Path $ConfigDir 'runtime.json'
$SecretsFile = Join-Path $ConfigDir 'secrets.env'
$PortFile = Join-Path $ConfigDir 'port.txt'
$Jre = Join-Path $Root 'runtime\jre\bin\javaw.exe'
$Jar = Join-Path $Root 'app\vid2note-server.jar'
$Ffmpeg = Join-Path $Root 'bin\ffmpeg.exe'
$YtDlp = Join-Path $Root 'bin\yt-dlp.exe'
$AppLog = Join-Path $LogDir 'vid2note.log'
$OutLog = Join-Path $LogDir 'stdout.log'
$ErrLog = Join-Path $LogDir 'stderr.log'
$Utf8NoBom = New-Object System.Text.UTF8Encoding($false)

function Fail([string]$msg) {
  Write-Host "错误：$msg" -ForegroundColor Red
  exit 1
}

function New-RandomB64([int]$n) {
  $b = New-Object byte[] $n
  $rng = [System.Security.Cryptography.RandomNumberGenerator]::Create()
  $rng.GetBytes($b)
  return [Convert]::ToBase64String($b)
}

function New-RandomHex([int]$n) {
  $b = New-Object byte[] $n
  $rng = [System.Security.Cryptography.RandomNumberGenerator]::Create()
  $rng.GetBytes($b)
  return (-join ($b | ForEach-Object { $_.ToString('x2') }))
}

function Test-PortFree([int]$p) {
  $listener = $null
  try {
    $listener = New-Object System.Net.Sockets.TcpListener -ArgumentList ([System.Net.IPAddress]::Loopback), $p
    $listener.Start()
    return $true
  } catch {
    return $false
  } finally {
    if ($listener -ne $null) {
      try { $listener.Stop() } catch { }
    }
  }
}

function Test-Health([int]$p) {
  try {
    $req = [System.Net.WebRequest]::Create("http://127.0.0.1:$p/api/me")
    $req.Proxy = $null
    $req.Timeout = 1500
    $req.ReadWriteTimeout = 1500
    $resp = $req.GetResponse()
    $code = [int]$resp.StatusCode
    $resp.Close()
    return ($code -eq 200)
  } catch {
    return $false
  }
}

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

function Test-OurProcess([int]$procId) {
  $path = Get-ProcessPathSafe $procId
  if ($path -eq $null) { return $null }
  return [string]::Equals($path, $Jre, [System.StringComparison]::OrdinalIgnoreCase)
}

function Show-Tail([string]$path, [int]$n) {
  if (Test-Path $path) {
    try {
      Get-Content -Path $path -Encoding UTF8 -Tail $n | ForEach-Object { Write-Host $_ }
    } catch { }
  }
}

function Get-PortFromFile {
  if (Test-Path $PortFile) {
    try {
      $raw = ([System.IO.File]::ReadAllText($PortFile, [System.Text.Encoding]::UTF8)).Trim()
      $v = 0
      if ([int]::TryParse($raw, [ref]$v) -and $v -ge 1024 -and $v -le 65535) { return $v }
    } catch { }
  }
  return 0
}

# ---------- 运行目录 ----------
foreach ($d in @($DataDir, $ConfigDir, $LogDir, $FilesDir)) {
  if (-not (Test-Path $d)) {
    try { New-Item -ItemType Directory -Force -Path $d | Out-Null } catch { Fail "无法创建目录 $d：$($_.Exception.Message)" }
  }
}

# ---------- 单实例互斥锁（仅保护本次启动流程） ----------
try {
  $sha = [System.Security.Cryptography.SHA256]::Create()
  $hashBytes = $sha.ComputeHash([System.Text.Encoding]::UTF8.GetBytes($Root.ToLowerInvariant()))
  $rootHash = (($hashBytes[0..5]) | ForEach-Object { $_.ToString('x2') }) -join ''
  $mutex = New-Object System.Threading.Mutex -ArgumentList $false, ("Local\Vid2NotePortable_" + $rootHash)
  $hasLock = $mutex.WaitOne(20000)
} catch {
  $hasLock = $true
}
if (-not $hasLock) { Fail '另一个 Vid2Note 启动流程正在进行，请稍候再试' }

# ---------- 已有实例检测 ----------
if (Test-Path $RuntimeFile) {
  $oldPid = 0
  $oldPort = 0
  try {
    $rtText = [System.IO.File]::ReadAllText($RuntimeFile, [System.Text.Encoding]::UTF8)
    $rt = $rtText | ConvertFrom-Json
    $oldPid = [int]$rt.pid
    $oldPort = [int]$rt.port
  } catch { }
  if ($oldPid -gt 0 -and $oldPort -gt 0) {
    $alive = $false
    try { $alive = (Get-Process -Id $oldPid -ErrorAction Stop) -ne $null } catch { $alive = $false }
    if ($alive) {
      $ours = Test-OurProcess $oldPid
      if ($ours -eq $false) {
        # PID 被其他程序复用：按过期信息清理
        try { Remove-Item -Force $RuntimeFile -ErrorAction SilentlyContinue } catch { }
      } else {
        $url = "http://localhost:$oldPort"
        $ready = $false
        for ($i = 0; $i -lt 15; $i++) {
          if (Test-Health $oldPort) { $ready = $true; break }
          Start-Sleep -Milliseconds 500
        }
        if ($ready) {
          Write-Host "Vid2Note 已在运行：$url"
          if ($env:V2N_NO_BROWSER -ne '1') { try { Start-Process $url } catch { } }
          exit 0
        }
        Fail "检测到已有 Vid2Note 进程（PID $oldPid）但接口未响应。请先运行「停止 Vid2Note.bat」，再重新启动。"
      }
    } else {
      try { Remove-Item -Force $RuntimeFile -ErrorAction SilentlyContinue } catch { }
    }
  } else {
    try { Remove-Item -Force $RuntimeFile -ErrorAction SilentlyContinue } catch { }
  }
}

# ---------- 依赖文件检查 ----------
foreach ($f in @($Jre, $Jar, $Ffmpeg)) {
  if (-not (Test-Path $f)) { Fail "便携包文件缺失：$f`n请重新解压完整的便携包，不要单独移动/删除程序目录。" }
}
if (-not (Test-Path $YtDlp)) {
  Write-Host '提示：未找到 bin\yt-dlp.exe，链接任务可能无法下载（上传本地视频不受影响）。' -ForegroundColor Yellow
}

# ---------- 密钥生成/修复（三个密钥 SecretGuard 都必须非默认） ----------
$secretMap = @{}
if (Test-Path $SecretsFile) {
  $text = [System.IO.File]::ReadAllText($SecretsFile, [System.Text.Encoding]::UTF8)
  foreach ($line in ($text -split "`r?`n")) {
    if ($line -match '^([A-Z0-9_]+)=(.*)$') { $secretMap[$Matches[1]] = $Matches[2] }
  }
}
$changed = $false
foreach ($key in @('VID2NOTE_MASTER_KEY', 'VID2NOTE_JWT_SECRET', 'VID2NOTE_INTERNAL_TOKEN')) {
  $val = $secretMap[$key]
  if ([string]::IsNullOrWhiteSpace($val)) {
    if ($key -eq 'VID2NOTE_INTERNAL_TOKEN') {
      $val = New-RandomHex 16
    } else {
      $val = New-RandomB64 32
    }
    $secretMap[$key] = $val
    $changed = $true
  }
}
if ($changed -or -not (Test-Path $SecretsFile)) {
  $lines = @(
    '# Vid2Note portable instance secrets (auto-generated).',
    '# Keep this file with data/ when moving or backing up; do not share it.',
    "VID2NOTE_MASTER_KEY=$($secretMap['VID2NOTE_MASTER_KEY'])",
    "VID2NOTE_JWT_SECRET=$($secretMap['VID2NOTE_JWT_SECRET'])",
    "VID2NOTE_INTERNAL_TOKEN=$($secretMap['VID2NOTE_INTERNAL_TOKEN'])"
  )
  try {
    [System.IO.File]::WriteAllText($SecretsFile, (($lines -join "`n") + "`n"), $Utf8NoBom)
  } catch {
    Fail "无法写入密钥文件 $SecretsFile：$($_.Exception.Message)"
  }
}

# ---------- 选择空闲端口（沿用上次端口；被占用则从 8080 起找空闲） ----------
$preferred = Get-PortFromFile
if ($preferred -eq 0) { $preferred = 8080 }
$port = $preferred
if (-not (Test-PortFree $port)) {
  $found = 0
  foreach ($p in 8080..8099) {
    if (Test-PortFree $p) { $found = $p; break }
  }
  if ($found -eq 0) { Fail '8080~8099 端口都被占用，无法启动。请关闭占用端口的程序后重试。' }
  $port = $found
}
try { [System.IO.File]::WriteAllText($PortFile, "$port`n", $Utf8NoBom) } catch { }

# ---------- 启动后端（自带 JRE，后台运行，日志写 data/logs） ----------
$env:SPRING_PROFILES_ACTIVE = 'portable'
$env:VID2NOTE_DATA_DIR = $DataDir
$env:SERVER_PORT = "$port"
$env:VID2NOTE_MASTER_KEY = $secretMap['VID2NOTE_MASTER_KEY']
$env:VID2NOTE_JWT_SECRET = $secretMap['VID2NOTE_JWT_SECRET']
$env:VID2NOTE_INTERNAL_TOKEN = $secretMap['VID2NOTE_INTERNAL_TOKEN']
$env:VID2NOTE_FFMPEG_BIN = $Ffmpeg
$env:VID2NOTE_YTDLP_BIN = $YtDlp
# 本地 ASR Sidecar 端口：与同机 Docker 版（宿主机 8800/8801 等）避让，自动找空闲端口
$asrPort = 0
foreach ($ap in 8800..8899) { if (Test-PortFree $ap) { $asrPort = $ap; break } }
if ($asrPort -eq 0) { $asrPort = 8800 }
$env:VID2NOTE_ASR_SIDECAR_URL = "http://127.0.0.1:$asrPort"
$versionFile = Join-Path $Root 'VERSION'
if (Test-Path $versionFile) {
  try {
    $verText = ([System.IO.File]::ReadAllText($versionFile, [System.Text.Encoding]::UTF8)).Trim()
    $verParts = $verText -split '\s+'
    if ($verParts.Length -gt 0 -and $verParts[$verParts.Length - 1] -match '^[0-9]') {
      $env:VID2NOTE_VERSION = $verParts[$verParts.Length - 1]
    }
  } catch { }
}
$env:LOGGING_FILE_NAME = $AppLog
$env:LOGGING_LOGBACK_ROLLINGPOLICY_MAX_FILE_SIZE = '10MB'
$env:LOGGING_LOGBACK_ROLLINGPOLICY_MAX_HISTORY = '5'

$argsLine = "-Dfile.encoding=UTF-8 -Dstdout.encoding=UTF-8 -Dstderr.encoding=UTF-8 -Djava.awt.headless=true -Djavax.net.ssl.trustStore=NONE -Djavax.net.ssl.trustStoreType=Windows-ROOT -jar `"$Jar`""
$proc = $null
try {
  $proc = Start-Process -FilePath $Jre -ArgumentList $argsLine -WorkingDirectory $Root `
    -WindowStyle Hidden -RedirectStandardOutput $OutLog -RedirectStandardError $ErrLog -PassThru
} catch {
  Fail "无法启动 Java 运行时：$($_.Exception.Message)"
}
if ($proc -eq $null) { Fail '无法启动 Vid2Note 后端进程' }

Write-Host "正在启动 Vid2Note（端口 $port）…"
$ready = $false
for ($i = 0; $i -lt 90; $i++) {
  Start-Sleep -Milliseconds 1000
  if ($proc.HasExited) {
    Write-Host "后端进程提前退出（退出码 $($proc.ExitCode)），最近日志：" -ForegroundColor Red
    Show-Tail $AppLog 30
    Show-Tail $ErrLog 30
    exit 1
  }
  if (Test-Health $port) { $ready = $true; break }
}
if (-not $ready) {
  Write-Host '启动超时（90 秒内接口未就绪），最近日志：' -ForegroundColor Red
  Show-Tail $AppLog 30
  Show-Tail $ErrLog 30
  try { & taskkill.exe /PID $proc.Id /T /F *> $null } catch { }
  exit 1
}

$url = "http://localhost:$port"
$rtObj = @{
  pid = $proc.Id
  port = $port
  url = $url
  startedAt = (Get-Date).ToString('yyyy-MM-ddTHH:mm:ssK')
}
try {
  [System.IO.File]::WriteAllText($RuntimeFile, ($rtObj | ConvertTo-Json), $Utf8NoBom)
} catch { }

Write-Host ''
Write-Host "Vid2Note 已启动：$url" -ForegroundColor Green
Write-Host "数据目录：$DataDir"
Write-Host "日志目录：$LogDir"
Write-Host '首次使用请在网页「设置」中配置大模型（LLM）与语音识别（ASR）；本地 ASR 可在设置→语音识别下载扩展包。'
Write-Host '需要停止时运行「停止 Vid2Note.bat」。'
if ($env:V2N_NO_BROWSER -ne '1') {
  try { Start-Process $url } catch { Write-Host "请手动在浏览器打开：$url" }
}

try { $mutex.ReleaseMutex() } catch { }
exit 0
