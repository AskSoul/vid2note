"""ASR Sidecar 入口：FastAPI。

POST /transcribe  同步转写（并发=1，内部排队）
GET  /health      健康检查（含模型加载状态）

长音频在 engine 层分段（60s/段），进度通过 progressCallback 逐段回调（F5.3）。
"""
import asyncio
import logging
import os
from typing import Optional

from fastapi import FastAPI, HTTPException
from pydantic import BaseModel
import httpx

import engine_funasr

logging.basicConfig(level=logging.INFO, format="%(asctime)s %(levelname)s %(name)s: %(message)s")
log = logging.getLogger("sidecar")

app = FastAPI(title="vid2note-asr-sidecar", version="0.1.0")


class TranscribeReq(BaseModel):
    audioPath: str
    lang: str = "zh"
    progressCallback: Optional[str] = None
    diarize: bool = False


class ReclusterReq(BaseModel):
    """声纹二次聚类请求：云端 ASR 已出的 cue（s/e/t/spk，绝对时间轴）重排说话人编号。"""
    audioPath: str
    cues: list[dict]


@app.on_event("startup")
def startup() -> None:
    """预加载模型（首次会下载到本地缓存卷，之后离线可用）。桩模式跳过。"""
    if os.getenv("ASR_STUB") == "1":
        log.info("ASR_STUB=1，桩模式启动，不加载真实模型")
        return
    try:
        engine_funasr.load_model()
        log.info("模型预加载完成")
    except Exception as e:  # noqa: BLE001
        log.error("模型预加载失败（首次调用时会重试）: %s", e)


@app.get("/health")
def health() -> dict:
    return {
        "status": "ok",
        "stub": os.getenv("ASR_STUB") == "1",
        "device": os.getenv("ASR_DEVICE", "cpu"),
        "model_loaded": os.getenv("ASR_STUB") == "1" or engine_funasr.is_loaded(),
    }


@app.post("/transcribe")
async def transcribe(req: TranscribeReq) -> dict:
    if not os.path.exists(req.audioPath):
        raise HTTPException(status_code=404, detail=f"音频文件不存在: {req.audioPath}")

    # engine 在工作线程内同步回调进度；这里线程安全地转回事件循环发 HTTP
    loop = asyncio.get_running_loop()
    progress_tasks: set[asyncio.Task] = set()

    def sync_report(done: int, total: int) -> None:
        def spawn() -> None:
            # 事件循环只弱引用 task：不持引用可能被 GC 中途取消（长转写期间进度偶发停滞）
            t = asyncio.create_task(_report(req.progressCallback, done, total))
            progress_tasks.add(t)
            t.add_done_callback(progress_tasks.discard)

        loop.call_soon_threadsafe(spawn)

    # 并发=1：模型内存占用大，超出请求在锁上排队（技术文档 §3.2）
    try:
        result = await asyncio.to_thread(
            engine_funasr.transcribe, req.audioPath, req.lang, sync_report, req.diarize
        )
    except Exception as e:  # noqa: BLE001
        log.exception("转写失败")
        raise HTTPException(status_code=500, detail=f"转写失败: {e}") from e
    return result


@app.post("/recluster")
async def recluster(req: ReclusterReq) -> dict:
    """CAM++ 全局声纹二次聚类（云端说话人分离结果过碎/塌缩/碎簇无徽标的后处理，2026-11-09）。"""
    if not os.path.exists(req.audioPath):
        raise HTTPException(status_code=404, detail=f"音频文件不存在: {req.audioPath}")
    if not req.cues:
        return {"cues": []}
    try:
        return await asyncio.to_thread(engine_funasr.recluster, req.audioPath, req.cues)
    except Exception as e:  # noqa: BLE001
        log.exception("二次聚类失败")
        raise HTTPException(status_code=500, detail=f"二次聚类失败: {e}") from e


async def _report(callback: Optional[str], done: int, total: int) -> None:
    if not callback:
        return
    try:
        async with httpx.AsyncClient(timeout=10) as client:
            await client.post(callback, json={"done": done, "total": total})
    except Exception as e:  # noqa: BLE001
        log.warning("进度回调失败（忽略）: %s", e)
