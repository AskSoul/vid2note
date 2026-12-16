# Vid2Note Windows 便携版

解压后双击 **`启动 Vid2Note.bat`**，浏览器会自动打开 `http://localhost:8080`（端口被占用时自动换端口，看启动窗口提示）。

- 不需要安装 Docker / Java / MySQL / Redis / Python，全部依赖都在本目录内。
- 数据全部保存在本目录的 `data/` 下（SQLite 数据库 `vid2note.db`、`files/`、`logs/`、`config/` 密钥）。
- 首次启动会自动生成 `data/config/secrets.env`（随机密钥）和 `data/config/port.txt`（上次使用的端口）。
- 移动或备份时直接复制整个文件夹即可；升级时用新版程序文件覆盖 `runtime/`、`app/`、`bin/` 与启动脚本，保留 `data/`。
- 停止服务：双击 `停止 Vid2Note.bat`。

## 首次使用

1. 打开后进入「设置 → 大模型」，填写自己的云端 LLM（也可使用本机 Ollama）。
2. 进入「设置 → 语音识别」，选择云端 ASR 填写 Key（OpenAI Whisper 兼容接口 / 火山豆包 / 阿里百炼）。
3. 没有云端 ASR 时，可在同一页下载「本地语音识别（FunASR 扩展包）」，下载安装后自动启用本地转写（模型首次启动会下载约 2GB，需联网；之后离线可用）。

## 目录结构

```
启动 Vid2Note.bat     双击启动
停止 Vid2Note.bat     双击停止
start.ps1 / stop.ps1  启动/停止 PowerShell 脚本
runtime/jre/          自带 Java 17 运行时
app/vid2note-server.jar  后端程序（内嵌前端页面）
bin/ffmpeg.exe        音视频处理
bin/ffprobe.exe       时长探测
bin/yt-dlp.exe        在线视频下载
licenses/             第三方许可说明
data/                 首次启动后生成：数据库、任务文件、日志、密钥
```

## 说明与限制

- 支持 Windows 10/11 x64；仅监听本机 `127.0.0.1` / `localhost`，默认不提供给局域网其他设备访问。
- 本地语音识别扩展包位于 `data/asr/`，卸载或迁移时随 `data/` 保留/移动即可；本地服务端口自动选择空闲端口（与同机 Docker 版互不冲突）。下载源可在 `data/config/asr-extension-urls.txt` 配置镜像（每行一个 URL），或设置环境变量 `VID2NOTE_ASR_EXTENSION_URL` 后重启。
- 未签名的启动脚本/可执行文件首次运行时，Windows SmartScreen 或杀毒软件可能提示，请选择「仍要运行」并仅从官方 Releases 下载。
- 在线解析和下载依赖各平台当前可用的公开接口；请遵守平台服务条款与版权法规，仅处理你有权访问和使用的内容。
- 本目录不含任何 `.env`、证书、密钥或测试数据。
