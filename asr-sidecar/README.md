# ASR Sidecar（Python FastAPI + FunASR）

技术文档 §3.2：与 Java 后端同机部署的转写服务，对外只暴露一个 HTTP 接口。

## 接口

```
POST /transcribe
{ "audioPath": "/data/tmp/xxx.m4a", "lang": "zh", "progressCallback": "http://server:8080/internal/asr/progress?taskId=1&token=..." }
→ 200
{ "duration": 460.5, "cues": [ {"s": 1.55, "e": 1.79, "t": "好，"} ] }
```

- `audioPath` 必须是本容器可见的路径（与 Java 端共享 /data 卷）
- `progressCallback` 可选：长音频分段转写时逐段 POST `{taskId, done, total}`（F5.3）

## 运行

手动安装（CPU 版）时先从 PyTorch CPU 索引安装 `torch`/`torchaudio`，再安装其余依赖：

```bash
pip install torch==2.14.1+cpu torchaudio==2.11.1+cpu --index-url https://download.pytorch.org/whl/cpu
pip install -r requirements.txt
ASR_DEVICE=cpu uvicorn app:app --host 0.0.0.0 --port 8800
```

- `requirements.txt` 是直接依赖（精确版本）；`requirements.lock.txt` 是从运行镜像 `pip freeze` 导出的完整环境锁（含全部间接依赖），Dockerfile 按锁文件复现同一环境；改依赖后需重建镜像并重新导出锁文件
- 启动时预加载模型（首次自动下载 Paraformer + 标点等模型到本地缓存，约 2GB，之后离线可用）
- `ASR_DEVICE=cuda` 可用 GPU；并发=1（模型内存占用大），超出请求自动排队
- 依赖系统 ffmpeg/ffprobe

## 本地开发（无 FunASR 环境时的桩模式）

`ASR_STUB=1 uvicorn app:app --port 8800` 会返回伪造的均匀时间戳 cue，
用于前端/后端联调，不调用真实模型。
