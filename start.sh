#!/usr/bin/env bash
# Vid2Note 一键启动（macOS / Linux / Windows Git Bash）
# 首次运行自动生成 .env（随机密钥）、拉取预构建镜像（失败则本地构建），然后打开浏览器。
set -euo pipefail
cd "$(dirname "$0")"

say() { printf '%s\n' "$*"; }
die() { printf '错误：%s\n' "$*" >&2; exit 1; }

command -v docker >/dev/null 2>&1 || die "未找到 Docker，请先安装 Docker Desktop / Docker Engine"
docker compose version >/dev/null 2>&1 || die "需要 Docker Compose v2（命令为 docker compose）"
docker info >/dev/null 2>&1 || die "Docker 未运行，请先启动 Docker Desktop / Docker Engine"

compose_project() {
  local n
  n=$(docker compose config --no-interpolate --format json 2>/dev/null | grep -m1 -o '"name": "[^"]*"' | sed 's/.*"name": "//; s/"$//')
  if [ -z "$n" ]; then
    n=$(basename "$PWD" | tr '[:upper:]' '[:lower:]' | sed 's/[^a-z0-9_-]//g')
  fi
  printf '%s' "$n"
}

has_data_volumes() {
  local proj
  proj=$(compose_project)
  docker volume ls --format '{{.Name}}' 2>/dev/null | grep -Fxq "${proj}_mysql-data"
}

gen_b64() {
  if command -v openssl >/dev/null 2>&1; then
    openssl rand -base64 32 | tr -d '\n'
  else
    head -c 32 /dev/urandom | base64 | tr -d '\n'
  fi
}

gen_hex() {
  if command -v openssl >/dev/null 2>&1; then
    openssl rand -hex 16
  else
    od -An -tx1 -N16 /dev/urandom | tr -d ' \n'
  fi
}

port_in_use() {
  (echo >/dev/tcp/127.0.0.1/"$1") >/dev/null 2>&1
}

if [ ! -f .env ]; then
  if has_data_volumes; then
    VOL="$(compose_project)_mysql-data"
    die "检测到本目录已有数据卷 ${VOL} 但没有 .env。为避免数据库密码丢失，已停止启动。
请恢复原来的 .env；确认要清空数据时，先删除 ${VOL} 数据卷再重试。"
  fi
  PORT=8080
  for p in 8080 8081 8082 8083 8084; do
    if ! port_in_use "$p"; then PORT=$p; break; fi
  done
  umask 077
  cat > .env <<EOF
# 由 start.sh 首次启动自动生成，请勿删除：这是本机实例的密钥。
# 手动部署/迁移时请一并备份本文件。
VID2NOTE_MASTER_KEY=$(gen_b64)
VID2NOTE_JWT_SECRET=$(gen_b64)
VID2NOTE_INTERNAL_TOKEN=$(gen_hex)
MYSQL_ROOT_PASSWORD=$(gen_hex)
MYSQL_PASSWORD=$(gen_hex)
HTTP_PORT=$PORT
ASR_DEVICE=cpu
VID2NOTE_AI_EXEMPT_EMAILS=
EOF
  chmod 600 .env 2>/dev/null || true
  say "已生成 .env（随机密钥，仅本机可读）"
fi

# 兼容旧 .env（早期版本未生成 JWT 密钥）：缺失或为空时自动补一条
if ! grep -Eq '^VID2NOTE_JWT_SECRET=.+' .env; then
  TMP_ENV=$(mktemp)
  grep -v '^VID2NOTE_JWT_SECRET=' .env > "$TMP_ENV" || true
  printf 'VID2NOTE_JWT_SECRET=%s\n' "$(gen_b64)" >> "$TMP_ENV"
  mv "$TMP_ENV" .env
  chmod 600 .env 2>/dev/null || true
  say "已为现有 .env 补充 VID2NOTE_JWT_SECRET"
fi

PORT=$(grep -E '^HTTP_PORT=' .env | tail -1 | cut -d= -f2-)
PORT=${PORT:-8080}

say "拉取预构建镜像…"
docker compose pull --ignore-pull-failures >/dev/null 2>&1 || true

say "启动容器…"
if ! docker compose up -d --no-build; then
  say "预构建镜像不可用，改为本地构建（首次约 10~30 分钟）…"
  docker compose up -d --build
fi

URL="http://localhost:${PORT}"
say ""
say "Vid2Note 已启动：${URL}"
say "首次打开后请在「设置」里配置大模型（LLM）与语音识别（ASR）。"

case "$(uname -s)" in
  Darwin) open "$URL" >/dev/null 2>&1 || true ;;
  Linux) xdg-open "$URL" >/dev/null 2>&1 || true ;;
  MINGW*|MSYS*|CYGWIN*) start "$URL" >/dev/null 2>&1 || true ;;
esac
