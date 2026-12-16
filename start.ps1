# Vid2Note 一键启动（Windows：双击 start.bat，或右键“使用 PowerShell 运行”）
# 首次运行自动生成 .env（随机密钥）、拉取预构建镜像（失败则本地构建），然后打开浏览器。
# 注意：PowerShell 5 下，原生命令（docker）把拉取/启动进度写到 stderr，EAP=Stop 时会抛 NativeCommandError 中断脚本；
# 这里用 Continue，所有关键步骤显式检查 $LASTEXITCODE / 文件是否存在。
$ErrorActionPreference = 'Continue'
Set-Location $PSScriptRoot

function Fail([string]$msg) {
  Write-Host "错误：$msg" -ForegroundColor Red
  exit 1
}

if (-not (Get-Command docker -ErrorAction SilentlyContinue)) {
  Fail '未找到 Docker，请先安装 Docker Desktop'
}
docker compose version *> $null
if ($LASTEXITCODE -ne 0) { Fail '需要 Docker Compose v2（命令为 docker compose）' }
docker info *> $null
if ($LASTEXITCODE -ne 0) { Fail 'Docker 未运行，请先启动 Docker Desktop' }

function New-RandomB64([int]$n) {
  $b = New-Object byte[] $n
  [System.Security.Cryptography.RandomNumberGenerator]::Create().GetBytes($b)
  return [Convert]::ToBase64String($b)
}

function New-RandomHex([int]$n) {
  $b = New-Object byte[] $n
  [System.Security.Cryptography.RandomNumberGenerator]::Create().GetBytes($b)
  return (-join ($b | ForEach-Object { $_.ToString('x2') }))
}

function Test-PortInUse([int]$p) {
  try {
    $c = New-Object Net.Sockets.TcpClient
    $c.Connect('127.0.0.1', $p)
    $c.Close()
    return $true
  } catch {
    return $false
  }
}

function Get-ComposeProject {
  try {
    $raw = docker compose config --no-interpolate --format json 2>$null | Out-String
    if ($raw -match '"name"\s*:\s*"([^"]+)"') { return $Matches[1] }
  } catch { }
  return ((Split-Path $PSScriptRoot -Leaf).ToLower() -replace '[^a-z0-9_-]', '')
}

$envPath = Join-Path $PSScriptRoot '.env'
$managedKeys = @(
  'VID2NOTE_MASTER_KEY', 'VID2NOTE_JWT_SECRET', 'VID2NOTE_INTERNAL_TOKEN',
  'MYSQL_ROOT_PASSWORD', 'MYSQL_PASSWORD', 'HTTP_PORT', 'ASR_DEVICE', 'VID2NOTE_AI_EXEMPT_EMAILS'
)
$generators = @{
  'VID2NOTE_MASTER_KEY' = { New-RandomB64 32 }
  'VID2NOTE_JWT_SECRET' = { New-RandomB64 32 }
  'VID2NOTE_INTERNAL_TOKEN' = { New-RandomHex 16 }
  'MYSQL_ROOT_PASSWORD' = { New-RandomHex 16 }
  'MYSQL_PASSWORD' = { New-RandomHex 16 }
  'HTTP_PORT' = { '8080' }
  'ASR_DEVICE' = { 'cpu' }
  'VID2NOTE_AI_EXEMPT_EMAILS' = { '' }
}
$utf8 = New-Object System.Text.UTF8Encoding($false)

function Read-EnvText([string]$path) {
  if (Test-Path $path) { return [System.IO.File]::ReadAllText($path, [System.Text.Encoding]::UTF8) }
  return ''
}

function Parse-EnvMap([string]$text) {
  $map = @{}
  foreach ($line in ($text -split "`r?`n")) {
    if ($line -match '^([A-Z0-9_]+)=(.*)$') { $map[$Matches[1]] = $Matches[2] }
  }
  return $map
}

if (-not (Test-Path $envPath)) {
  $project = Get-ComposeProject
  $expectedVol = "${project}_mysql-data"
  $vols = docker volume ls --format '{{.Name}}' 2>$null
  if ($vols | Where-Object { $_ -eq $expectedVol }) {
    Fail "检测到本目录已有数据卷 ${expectedVol} 但没有 .env。为避免数据库密码丢失，已停止启动。`n请恢复原来的 .env；确认要清空数据时，先删除 ${expectedVol} 数据卷再重试。"
  }
  $freePort = 8080
  foreach ($p in 8080..8084) {
    if (-not (Test-PortInUse $p)) { $freePort = $p; break }
  }
  $generators['HTTP_PORT'] = { "$freePort" }
}

$envText = Read-EnvText $envPath
$envMap = Parse-EnvMap $envText
$changed = $false
foreach ($k in $managedKeys) {
  $val = $envMap[$k]
  if ([string]::IsNullOrEmpty($val)) {
    # 旧版 PowerShell 5 把 UTF-8 中文注释按 GBK 读坏后，键可能被并进注释行；这里全文兜底恢复
    $m = [regex]::Match($envText, [regex]::Escape($k) + '=([A-Za-z0-9+/=_-]+)')
    if ($m.Success -and $m.Groups[1].Value) { $val = $m.Groups[1].Value }
  }
  if ([string]::IsNullOrEmpty($val)) { $val = & $generators[$k] }
  if ($val -ne $envMap[$k]) { $envMap[$k] = $val; $changed = $true }
}
$extras = @{}
foreach ($line in ($envText -split "`r?`n")) {
  if ($line -match '^([A-Z0-9_]+)=(.*)$' -and ($managedKeys -notcontains $Matches[1])) {
    $extras[$Matches[1]] = $Matches[2]
  }
}
$needsWrite = (-not (Test-Path $envPath)) -or $changed -or ($envText -match '[^\x00-\x7F]')
if ($needsWrite) {
  $out = @(
    '# Vid2Note .env (auto-generated; keep this file safe and backup it with data volumes)',
    '# Instance secrets below; start.ps1 repairs missing keys automatically.',
    "VID2NOTE_MASTER_KEY=$($envMap['VID2NOTE_MASTER_KEY'])",
    "VID2NOTE_JWT_SECRET=$($envMap['VID2NOTE_JWT_SECRET'])",
    "VID2NOTE_INTERNAL_TOKEN=$($envMap['VID2NOTE_INTERNAL_TOKEN'])",
    "MYSQL_ROOT_PASSWORD=$($envMap['MYSQL_ROOT_PASSWORD'])",
    "MYSQL_PASSWORD=$($envMap['MYSQL_PASSWORD'])",
    "HTTP_PORT=$($envMap['HTTP_PORT'])",
    "ASR_DEVICE=$($envMap['ASR_DEVICE'])",
    "VID2NOTE_AI_EXEMPT_EMAILS=$($envMap['VID2NOTE_AI_EXEMPT_EMAILS'])"
  )
  foreach ($k in $extras.Keys) { $out += "$k=$($extras[$k])" }
  [System.IO.File]::WriteAllText($envPath, (($out -join "`n") + "`n"), $utf8)
  Write-Host '已生成/修复 .env（随机密钥）'
}

$port = if ($envMap['HTTP_PORT']) { $envMap['HTTP_PORT'] } else { '8080' }

Write-Host '拉取预构建镜像…'
docker compose pull --ignore-pull-failures 2>$null | Out-Null
Write-Host '启动容器…'
docker compose up -d --no-build
if ($LASTEXITCODE -ne 0) {
  Write-Host '预构建镜像不可用，改为本地构建（首次约 10~30 分钟）…'
  docker compose up -d --build
  if ($LASTEXITCODE -ne 0) { Fail '容器启动失败，请查看上方 Docker 输出' }
}

$url = "http://localhost:$port"
Write-Host ''
Write-Host "Vid2Note 已启动：$url"
Write-Host '首次打开后请在「设置」里配置大模型（LLM）与语音识别（ASR）。'
Start-Process $url
