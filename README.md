# Vid2Note · 视频笔记工作台

把视频变成**带时间戳的文稿 + AI 总结 + 思维导图 + 随手笔记**，并在同一个播放器里完成逐句复读、查词、生词本与导出。

单用户、自托管、无登录、无账号后台。电脑本机访问免鉴权；手机/平板等其他设备首次访问需用一次性配对码绑定。粘贴链接或上传本地视频即可使用；数据全部保存在你自己的机器上。

## 功能

- **任务创建**：B 站 / 抖音 / 小红书 / YouTube / 微博 / 今日头条 / TikTok / Vimeo / Twitch / X / Instagram / Facebook，以及本地视频上传与本地媒体库引用
- **转写**：平台字幕优先；无字幕时走云端 ASR 或内置 FunASR Sidecar；供应商与模型统一设置，可选云端/本地引擎
- **总结与导图**：支持标准/灵活总结模板、Markdown 编辑与重新生成；全文单次/分段摘要模式与自动降级；导图按文稿生成、节点时间跳转；支持总结/导图翻译、同步、下载与历史
- **学习模式**：逐句/AB 复读、遮挡板、点词查词、句笔记、生词本、整句音标、词块高亮；**日语视频**额外支持假名读音、五十音词汇表、挖空与听写、JLPT 难度估算
- **随手笔记**：播放器「随记」/ 字幕页「随手笔记」共用一份 Markdown，非空自动进入笔记首页
- **订阅追更**：B 站 / YouTube 创作者与合集（频道/合集）订阅、更新检查与回填、新视频/已查看管理、取消订阅（移入分组或删除）
- **百度网盘**：扫码 / Cookie 登录，目录浏览、在线播放、生成笔记
- **AI 助手**：全局悬浮球，按当前页面上下文问答、附件解析、全局查询与代操作确认、历史会话同步与用量统计（模型 Key 由用户自填）
- **手机连接与 PWA**：一次性配对码/二维码、设备列表管理与撤销、PWA 安装与主题适配；支持局域网 / Tailscale 地址
- **导出**：文稿 TXT、文章 TXT、字幕 SRT、总结 / 随记 Markdown、音频、视频、思维导图 PNG/SVG、字幕 PDF，支持批量打包

## 技术栈

- 前端：Vue 3 + TypeScript + Vite + Element Plus + Pinia + markmap
- 后端：Java 17 + Spring Boot 3.3 + MyBatis-Plus + MySQL 8 + Redis 7
- 转写：FunASR Sidecar（Python FastAPI，可选云端 ASR）
- 下载：yt-dlp + ffmpeg（容器内已安装）

## 快速开始（一步启动）

要求：Docker Desktop / Docker Engine（含 Compose v2），建议 4GB 以上内存。

```bash
git clone <仓库地址> vid2note
cd vid2note
./start.sh          # Windows：双击 start.bat
```

脚本会自动：

1. 生成 `.env`（随机 Master Key、内部令牌、MySQL 密码，仅本机可读）
2. 检测 8080 是否被占用，自动换 8081/8082…
3. 拉取预构建镜像（拉不到则本地构建，首次约 10~30 分钟）
4. 启动容器并打开 <http://localhost:8080>

> `.env` 是这台机器的实例密钥，**请勿删除**；迁移/备份时与数据卷一起备份。已有数据卷但 `.env` 丢失时脚本会拒绝启动，避免新密码连不上旧数据库。

首次启动 ASR Sidecar 会自动下载 Paraformer 等模型（约 2GB，之后离线可用）。打开后按页面引导配置大模型（LLM）与语音识别（ASR）即可创建第一个任务。支持火山方舟、DeepSeek、通义千问、智谱、Kimi、硅基流动、OpenAI、OpenRouter、Ollama 或任意 OpenAI 兼容接口。

### 预构建镜像

镜像由 GitHub Actions 在打 `v*` tag 时发布到 GHCR：

- `ghcr.io/<owner>/vid2note-server`
- `ghcr.io/<owner>/vid2note-web`
- `ghcr.io/<owner>/vid2note-asr`

默认从 `ghcr.io/asksoul/vid2note-*` 拉取。如果你 fork 到自己的账号，拉不到镜像时脚本会自动回退本地构建；也可以在 `.env` 里设置：

```ini
V2N_IMAGE_PREFIX=ghcr.io/<你的账号>/vid2note
```

> 首次发布后请到 GitHub 的 Packages 设置里把三个镜像的可见性改为 **Public**，否则匿名用户拉不到。

### 手动 / 生产部署

```bash
cp .env.example .env
# 必填：VID2NOTE_MASTER_KEY、VID2NOTE_JWT_SECRET、VID2NOTE_INTERNAL_TOKEN、MYSQL_ROOT_PASSWORD、MYSQL_PASSWORD
# 生成命令见 .env.example；数据库密码不要照抄示例
docker compose up -d --build
```

### 仅本机访问（默认）

默认只监听 `127.0.0.1:8080`，本机访问免配对，不要直接暴露到公网。

手机 / 平板局域网访问：编辑 `docker-compose.yml`，取消 `0.0.0.0:${HTTP_LAN_PORT:-8801}:80` 注释并放行防火墙，然后访问 `http://电脑局域网IP:8801`。非本机设备首次访问会进入配对门禁：在电脑端通过「AI 悬浮球右键 → 手机连接」或「设置 → 常规 → 设备配对」生成 8 位一次性配对码 / `?pair=` 二维码完成配对，也可在同一处管理、重命名或撤销已配对设备。需要 HTTPS（PWA 安装）或公网访问时，请在前面加一层带 HTTPS 的反向代理（Caddy / Nginx / Tailscale Serve 等）；公网暴露必须走带认证反代或隧道，不要直接裸露端口。

### 目录与数据

| 卷 | 内容 |
|---|---|
| `mysql-data` | 任务、笔记、订阅、设置等业务数据 |
| `app-data` | 视频、音频、字幕、总结、导图、随记等文件 |
| `asr-models` | FunASR 模型缓存 |

升级：`git pull && docker compose up -d --build`，数据卷不受影响。备份时同时备份 `mysql-data` 与 `app-data`。此前从旧单提交快照（v1.0.1 或首个 v1.0.2 提交）克隆的老用户，因仓库历史已重建为 v1.0.0 → v1.0.1 → v1.0.2 的递增提交，需先执行一次 `git fetch origin && git reset --hard origin/main`，之后可正常 `git pull`。

同一台机器可以放多个副本：数据卷按目录名分项目隔离，首次启动若 8080 被占用会自动换端口；MySQL 默认不向宿主机暴露端口（需要本机数据库工具连接时可在 compose 里取消注释）。

## Windows 便携包（免 Docker）

不想安装 Docker？从 GitHub Releases 下载 `vid2note-portable-win64-v*.zip`，解压到任意目录后双击 `启动 Vid2Note.bat`，浏览器会自动打开 `http://localhost:8080`。无需安装 Java / MySQL / Redis / Python，数据全部保存在解压目录 `data/`（SQLite 数据库、任务文件、日志、密钥），整个文件夹可复制迁移。

- 基础包**不含本地 ASR**：可使用云端 ASR，或在「设置 → 语音识别」下载安装「本地语音识别（FunASR 扩展包）」（对应 Releases 资产 `vid2note-asr-extension-win64-v*.zip`；也可手动下载 zip 后从文件安装）。扩展包约 340MB，模型首次启动自动下载约 2GB，之后离线可用。
- 支持 Windows 10/11 x64，仅本机访问；停止服务双击 `停止 Vid2Note.bat`。
- 同机可与 Docker 版并存：8080 被占用时自动换端口，本地 ASR 服务端口也会自动避让；未签名的启动脚本首次运行可能触发 SmartScreen/杀软提示，请仅从官方 Releases 下载。
- 便携版源码与启动脚本位于仓库 `portable/` 目录。

## 本地开发

依赖：JDK 17+、Maven、Node 18+、MySQL 8、Redis 7、ffmpeg、yt-dlp。

```bash
# 1. 数据库
mysql -uroot -p < vid2note-server/src/main/resources/sql/schema.sql

# 2. 后端
cd vid2note-server
VID2NOTE_MASTER_KEY=... VID2NOTE_INTERNAL_TOKEN=... mvn spring-boot:run
# 没有 Redis 时可加 VID2NOTE_KV_MODE=memory 降级为内存存储

# 3. ASR Sidecar（联调可用桩模式）
cd asr-sidecar
pip install fastapi "uvicorn[standard]" httpx
ASR_STUB=1 uvicorn app:app --port 8800

# 4. 前端
cd vid2note-web
npm install
npm run dev   # http://localhost:5173，/api 代理到 8080
```

## 目录结构

```
vid2note/
├── vid2note-server/   # Java 后端（Spring Boot + MyBatis-Plus + MySQL + Redis）
├── vid2note-web/      # Vue 3 前端（Vite + Element Plus + Pinia）
├── asr-sidecar/       # FunASR 转写服务（可选）
├── portable/          # Windows 便携版启动/停止脚本与说明
├── deploy/mysql/      # 数据库初始化 SQL
├── docker-compose.yml
└── .env.example
```

## 平台说明

- 爱奇艺 / 腾讯视频 / 优酷 / 芒果 TV 有 DRM 保护，不支持在线解析；请上传本地视频。
- 微信视频号只识别标题与作者，不提供纯链接取流；请先用第三方工具下载后上传。
- YouTube / X / Instagram / Facebook 等被墙或需登录的平台，请自行配置代理与平台 Cookie。
- 日语等非中文视频转写需要云端多语种 ASR（如 Whisper / SenseVoice）或平台自带对应语言字幕；内置本地 FunASR 主要面向中文。
- 本项目仅供个人学习与备份使用，请遵守各平台服务条款与版权规定；**仅处理你有权访问和使用的内容，不要分发下载的视频/字幕**。平台接口为非官方实现，可能随平台改版失效。

## 隐私

本仓库不包含任何用户数据、平台账号 Cookie、API Key 或下载的视频内容。运行数据全部保存在你自己的 Docker 数据卷中。

## 开源协议

本项目以 [MIT](LICENSE) 发布。内置数据与字体的第三方许可见 [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md)（CEFR-J 为 CC BY-SA 4.0，JLPT 词表为 MIT，Noto Sans SC 为 OFL 1.1）。

参与开发请阅读 [CONTRIBUTING.md](CONTRIBUTING.md)。
