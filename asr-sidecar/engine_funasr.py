"""FunASR Paraformer 封装（技术文档 §5.3）。

- 模型：paraformer-zh（ASR）+ fsmn-vad（切分）+ ct-punc（标点）；diarize 时另加载 CAM++（声纹）
- 长音频：ffmpeg 按 300s 分段，逐段识别后拼接 cue 时间轴（原型验证过的链路）
- 句级时间戳：funasr 的 sentence_timestamp 输出 sentence_info（毫秒）
- 过滤纯标点 cue
- 并发=1：全局锁串行化
- 说话人分离（2026-11-04，diarize=true 时）：对 ≥1.5s 的 cue 逐句提 CAM++ 声纹向量，
  全片音频结束后做全局层次聚类（余弦距离+平均连接，阈值 ASR_SPK_DISTANCE_THRESHOLD 默认 0.72，
  实测组内均值 0.61 / 跨人 0.12，有背景音乐时组内最低 0.155）——全局聚类天然跨段一致，无编号漂移；
  短句（<1.5s 声纹不可靠）归属时间上最近的已聚类句（间隔 ≤3s），否则无编号；
  最后按首次出现顺序重排编号。模型加载失败自动降级为无说话人转写。

环境变量：
- ASR_DEVICE  cpu | cuda（默认 cpu）
- ASR_MODEL   模型名（默认 paraformer-zh）
- ASR_SEGMENT_SECONDS  分段长度（默认 300；过小会让 batch_size_s 批推理吃不满且每段固定开销被放大）
- ASR_STUB    1 时启用桩模式（联调用，不加载模型）
- ASR_SPK_MODEL        声纹模型（默认 iic/speech_campplus_sv_zh-cn_16k-common）
- ASR_SPK_DISTANCE_THRESHOLD  聚类余弦距离阈值（默认 0.72，越小越容易分出更多说话人）
"""
import json
import logging
import math
import os
import re
import subprocess
import tempfile
import threading
from typing import Callable, Optional

log = logging.getLogger("engine")

_MODEL = None
_SPK_MODEL = None
_LOCK = threading.Lock()
_PUNCT_RE = re.compile("[，。！？、；：'’‘“”（）《》【】.,!?;:\"'()\\[\\]{}<>…·—～\\s]+")

# 说话人分离参数（实测 987175 单人组内均值 0.61 min 0.37 / 987180 双人跨人均值 0.12：
# 平均连接下 0.72 是「单人不分裂」与「双人分得开」的安全带）
MIN_EMBED_SECONDS = 0.8   # 提声纹最小句长（0.8~1.5s 只按质心归属不进聚类，防时长分层碎片簇）
SHORT_ASSIGN_WINDOW_SECONDS = 3.0


def is_loaded() -> bool:
    return _MODEL is not None


def load_model() -> None:
    global _MODEL
    if _MODEL is not None:
        return
    from funasr import AutoModel  # 延迟导入，桩模式无需安装

    device = os.getenv("ASR_DEVICE", "cpu")
    log.info("加载 FunASR 模型（device=%s），首次运行会下载模型…", device)
    _MODEL = AutoModel(
        model=os.getenv("ASR_MODEL", "paraformer-zh"),
        vad_model="fsmn-vad",
        vad_kwargs={"max_single_segment_time": 60000},
        punc_model="ct-punc",
        device=device,
        disable_update=True,
    )
    log.info("FunASR 模型加载完成")


def _load_spk_model():
    """CAM++ 声纹模型（diarize 时懒加载；失败返回 None 并降级为无说话人）。"""
    global _SPK_MODEL
    if _SPK_MODEL is not None:
        return _SPK_MODEL
    try:
        from funasr import AutoModel

        device = os.getenv("ASR_DEVICE", "cpu")
        log.info("加载 CAM++ 声纹模型（首次会下载）…")
        _SPK_MODEL = AutoModel(
            model=os.getenv("ASR_SPK_MODEL", "iic/speech_campplus_sv_zh-cn_16k-common"),
            device=device,
            disable_update=True,
        )
        log.info("CAM++ 声纹模型加载完成")
        return _SPK_MODEL
    except Exception as e:  # noqa: BLE001
        log.warning("声纹模型加载失败，本次转写不带说话人: %s", e)
        return None


# ---------------- 工具 ----------------

def _run(cmd: list[str], timeout: int, what: str, check: bool = True) -> subprocess.CompletedProcess:
    """subprocess 统一带超时：ffmpeg 对损坏/异常输入可能挂起而非报错退出，
    无超时会永久占住全局锁（后续所有 /transcribe 无限排队，只能重启容器）。"""
    try:
        return subprocess.run(cmd, capture_output=True, text=True, check=check, timeout=timeout)
    except subprocess.TimeoutExpired as e:
        raise RuntimeError(f"{what}超时（{timeout}s），音频文件可能异常") from e


def probe_duration(path: str) -> float:
    try:
        out = _run(
            ["ffprobe", "-v", "error", "-show_entries", "format=duration", "-of", "json", path],
            60, "探测音频时长",
        )
        return float(json.loads(out.stdout)["format"]["duration"])
    except FileNotFoundError:
        # 精简环境可能没有 ffprobe：回退解析 ffmpeg -i 的 Duration 行（无输出文件会非零退出，不 check）
        try:
            out = _run(["ffmpeg", "-hide_banner", "-i", path], 60, "探测音频时长", check=False)
        except RuntimeError as e:
            raise RuntimeError(f"无法探测音频时长（ffprobe/ffmpeg 均不可用）：{e}") from e
        m = re.search(r"Duration:\s*(\d+):(\d+):(\d+\.?\d*)", out.stderr)
        if not m:
            raise RuntimeError("无法探测音频时长（ffprobe/ffmpeg 均不可用）")
        h, mnt, s = m.groups()
        return int(h) * 3600 + int(mnt) * 60 + float(s)


def segment_audio(path: str, workdir: str, seconds: int) -> list[str]:
    """按固定时长切段。封装支持流复制时用 -c copy（快）；否则重编码 16k 单声道 wav。
    旧实现写死 seg_XXXX.m4a + -c copy：尾部兜底等产出的 pcm wav 装不进 m4a 容器必失败。
    返回按序文件列表。"""
    ext = os.path.splitext(path)[1].lower()
    if ext in (".wav",):
        out_tpl = os.path.join(workdir, "seg_%04d.wav")
        _run(["ffmpeg", "-y", "-hide_banner", "-loglevel", "error", "-i", path,
              "-f", "segment", "-segment_time", str(seconds), "-c", "copy", out_tpl],
             600, "音频分段")
    elif ext in (".m4a", ".mp4", ".aac"):
        out_tpl = os.path.join(workdir, "seg_%04d.m4a")
        _run(["ffmpeg", "-y", "-hide_banner", "-loglevel", "error", "-i", path,
              "-f", "segment", "-segment_time", str(seconds), "-c", "copy", out_tpl],
             600, "音频分段")
    else:
        # mp3/flv 等流复制到 m4a 不可靠：统一重编码（慢但正确）
        out_tpl = os.path.join(workdir, "seg_%04d.wav")
        _run(["ffmpeg", "-y", "-hide_banner", "-loglevel", "error", "-i", path,
              "-f", "segment", "-segment_time", str(seconds),
              "-vn", "-ac", "1", "-ar", "16000", "-c:a", "pcm_s16le", out_tpl],
             1800, "音频分段")
    files = sorted(
        os.path.join(workdir, f) for f in os.listdir(workdir) if f.startswith("seg_")
    )
    if not files:
        raise RuntimeError("音频分段失败")
    return files


def _clean(text: str) -> str:
    return _PUNCT_RE.sub("", text)


def _cues_from_result(res: dict, offset: float, min_start: float) -> list[dict]:
    """从 funasr 结果提取句级 cue（秒）。sentence_info 为毫秒。"""
    cues: list[dict] = []
    info = res.get("sentence_info")
    if info:
        for sent in info:
            text = (sent.get("text") or "").strip()
            if not text or not _clean(text):
                continue
            s = offset + sent["start"] / 1000.0
            e = offset + sent["end"] / 1000.0
            if s < min_start:  # 分段重叠区去重
                s = min_start
            if e - s <= 0.01:
                continue
            cues.append({"s": round(s, 2), "e": round(e, 2), "t": text})
        return cues

    # 兜底：无句级时间戳时退化为整段一条 cue（不影响流程，精度略降）
    text = (res.get("text") or "").strip()
    if text and _clean(text):
        cues.append({"s": round(offset, 2), "e": round(offset, 2), "t": text})
    return cues


# ---------------- 说话人分离 ----------------

def _embed_cue(model, wav, sr: int, rel_start: float, rel_end: float):
    """从段波形切 [rel_start, rel_end) 提取声纹向量（L2 归一化）。过短/异常返回 None。"""
    try:
        import numpy as np

        a = max(0, int(rel_start * sr))
        b = min(len(wav), int(rel_end * sr))
        if b - a < int(0.4 * sr):
            return None
        seg = np.ascontiguousarray(wav[a:b], dtype="float32")
        res = model.generate(input=seg)
        emb = np.array(res[0]["spk_embedding"], dtype="float32").ravel()
        n = float(np.linalg.norm(emb))
        return emb / n if n > 0 else None
    except Exception as e:  # noqa: BLE001
        log.warning("声纹提取失败（跳过该句）: %s", e)
        return None


def _assign_speakers(cues: list[dict]) -> None:
    """分层声纹归属（2026-11-09）：长句聚类定质心 → 短句按质心距离归属（带置信边际）→ 超短句轮次规则。

    为什么分层：CAM++ 声纹有「时长偏置」——0.8~1.5s 矖向量与长句系统性偏移，混进同一聚类
    会按时长分层形成幻影碎簇（实测 2 人访谈回退成 9 类）；但知句向量拿来做「到质心距离」
    判别仍然很准（实测 1.2s 句 0.66 vs 0.15 清晰分对）。cue 已带 "_emb" 或无。
    """
    import numpy as np
    from sklearn.cluster import AgglomerativeClustering

    cluster_min = float(os.getenv("ASR_SPK_CLUSTER_MIN", "1.5"))   # 参与聚类的最小句长（可靠声纹）
    embed_min = float(os.getenv("ASR_SPK_EMBED_MIN", "0.8"))       # 提声纹最小句长（更短的声纹不可靠）
    margin = float(os.getenv("ASR_SPK_MARGIN", "0.12"))            # 质心归属置信边际（Top1-Top2 余弦相似度差）
    embedded = [c for c in cues if c.get("_emb") is not None]
    confident = [c for c in embedded if c["e"] - c["s"] >= cluster_min]
    if not embedded:
        return
    if confident:
        embs = np.stack([c["_emb"] for c in confident])
        n_clusters = 1 if len(confident) == 1 else None
        cl = AgglomerativeClustering(
            n_clusters=n_clusters,
            distance_threshold=None if n_clusters == 1 else float(os.getenv("ASR_SPK_DISTANCE_THRESHOLD", "0.72")),
            metric="cosine",
            linkage="average",
        )
        labels = cl.fit_predict(embs)

        # 簇质心再归属（v-matching）：平均连接按簇整体划归，个别声纹噪声句会被带错簇，迭代至稳定
        for _ in range(3):
            lab_ids = sorted(np.unique(labels).tolist())
            cents = []
            for lab in lab_ids:
                m = embs[labels == lab].mean(axis=0)
                n = float(np.linalg.norm(m))
                cents.append(m / n if n > 0 else m)
            new_labels = np.array([lab_ids[i] for i in (embs @ np.stack(cents).T).argmax(axis=1)])
            if bool((new_labels == labels).all()):
                break
            labels = new_labels
        for c, lab in zip(confident, labels):
            c["_spk"] = int(lab)
        lab_ids = sorted(np.unique(labels).tolist())
        cents = []
        for lab in lab_ids:
            m = embs[labels == lab].mean(axis=0)
            n = float(np.linalg.norm(m))
            cents.append(m / n if n > 0 else m)
        cent_m = np.stack(cents) if cents else None
    else:
        lab_ids, cent_m = [], None

    ordered = sorted(cues, key=lambda c: c["s"])
    conf_spans = sorted((c["s"], c["e"], c["_spk"]) for c in confident if "_spk" in c)

    def fallback(c):
        # 轮次延续：前后两句同一说话人且都挨得近 → 归该说话人；否则时间最近（≤3s），再否则置空
        prev = None
        nxt = None
        for s0, e0, lab in conf_spans:
            if e0 <= c["s"]:
                if prev is None or s0 > prev[0]:
                    prev = (s0, e0, lab)
            elif s0 >= c["e"]:
                if nxt is None or s0 < nxt[0]:
                    nxt = (s0, e0, lab)
        gap_prev = max(c["s"] - (prev[1] if prev else c["s"]), 0.0)
        gap_next = max((nxt[0] if nxt else c["e"]) - c["e"], 0.0)
        if prev and nxt and prev[2] == nxt[2] and max(gap_prev, gap_next) <= SHORT_ASSIGN_WINDOW_SECONDS:
            return prev[2]
        best_lab, best_gap = None, 1e9
        for s0, e0, lab in conf_spans:
            gap = max(c["s"] - e0, s0 - c["e"], 0.0)
            if gap < best_gap:
                best_gap, best_lab = gap, lab
        return best_lab if best_lab is not None and best_gap <= SHORT_ASSIGN_WINDOW_SECONDS else None

    # ① 0.8~1.5s 有声纹但不进聚类的句子：按质心相似度归属，Top1-Top2 边际不足回退
    for c in embedded:
        if "_spk" in c or not confident:
            continue
        sims = cent_m @ c["_emb"]
        order = np.argsort(sims)[::-1]
        if len(order) == 1 or float(sims[order[0]] - sims[order[1]]) >= margin:
            c["_spk"] = int(lab_ids[order[0]])
        else:
            c["_spk"] = fallback(c)
    # ② 无声纹的超短句（<0.8s）：轮次延续/时间就近
    for c in ordered:
        if "_spk" in c:
            continue
        c["_spk"] = fallback(c)

    dense: dict[int, int] = {}
    for c in ordered:
        lab = c.pop("_spk", None)
        c.pop("_emb", None)
        if lab is None:
            c["spk"] = None
            continue
        if lab not in dense:
            dense[lab] = len(dense)
        c["spk"] = dense[lab]
    log.info("说话人聚类完成: 聚类句=%d 质心归属句=%d 说话人数=%d",
             len(confident), len(embedded) - len(confident), len(dense))


def _diarize_chunk(model, chunk_cues: list[dict], wav, sr: int, offset: float) -> None:
    """对单段结果中 ≥MIN_EMBED_SECONDS 的 cue 提声纹（写回 "_emb"）。"""
    for c in chunk_cues:
        if c["e"] - c["s"] >= MIN_EMBED_SECONDS:
            emb = _embed_cue(model, wav, sr, c["s"] - offset, c["e"] - offset)
            if emb is not None:
                c["_emb"] = emb


# ---------------- 桩模式 ----------------

def _transcribe_stub(path: str, _lang: str, report: Callable) -> dict:
    duration = probe_duration(path)
    total = max(1, math.ceil(duration / 60))
    cues: list[dict] = []
    for i in range(total):
        s = i * 60.0
        e = min(duration, s + 60.0)
        cues.append({"s": round(s, 2), "e": round(e, 2), "t": f"（桩转写）第 {i + 1} 段内容"})
        report(i + 1, total)
    return {"duration": duration, "cues": cues}


# ---------------- 主入口 ----------------

def transcribe(path: str, lang: str = "zh",
               report: Optional[Callable[[int, int], None]] = None,
               diarize: bool = False) -> dict:
    """转写主函数（线程内执行，全局锁串行）。report(done, total) 为分段进度回调。
    diarize=true 时加载 CAM++ 做全局声纹聚类（失败降级无说话人）。"""
    noop = lambda d, t: None  # noqa: E731
    report = report or noop

    if os.getenv("ASR_STUB") == "1":
        return _transcribe_stub(path, lang, report)

    with _LOCK:
        load_model()
        spk_model = _load_spk_model() if diarize else None
        duration = probe_duration(path)
        seg_seconds = int(os.getenv("ASR_SEGMENT_SECONDS", "300"))

        # 短音频不分段，直接识别
        if duration <= seg_seconds * 1.2:
            report(0, 1)
            res = _MODEL.generate(input=path, batch_size_s=300, sentence_timestamp=True)
            cues = _cues_from_result(res[0], 0.0, 0.0)
            if spk_model is not None and cues:
                try:
                    import librosa

                    wav, sr = librosa.load(path, sr=16000, mono=True)
                    _diarize_chunk(spk_model, cues, wav, sr, 0.0)
                    _assign_speakers(cues)
                except Exception as e:  # noqa: BLE001
                    log.warning("说话人聚类失败（忽略）: %s", e)
            report(1, 1)
            return {"duration": round(duration, 2), "cues": cues}

        # 长音频分段（F5.3：进度按分段上报）
        with tempfile.TemporaryDirectory(prefix="asr_seg_") as workdir:
            files = segment_audio(path, workdir, seg_seconds)
            total = len(files)
            log.info("长音频分段: %.1fs → %d 段", duration, total)
            cues: list[dict] = []
            offset = 0.0
            for i, seg in enumerate(files):
                # 按每段实际时长累加偏移：-c copy 切点受帧对齐影响 ≥ 请求值，
                # 用 i*seg_seconds 会在长音频上产生秒级累积漂移
                seg_dur = probe_duration(seg)
                res = _MODEL.generate(input=seg, batch_size_s=300, sentence_timestamp=True)
                min_start = offset + 0.2 if i > 0 else 0.0
                chunk_cues = _cues_from_result(res[0], offset, min_start)
                if spk_model is not None and chunk_cues:
                    try:
                        import librosa

                        wav, sr = librosa.load(seg, sr=16000, mono=True)
                        _diarize_chunk(spk_model, chunk_cues, wav, sr, offset)
                    except Exception as e:  # noqa: BLE001
                        log.warning("第 %d 段声纹提取失败（忽略）: %s", i + 1, e)
                cues.extend(chunk_cues)
                offset += seg_dur
                report(i + 1, total)

    cues.sort(key=lambda c: c["s"])
    if spk_model is not None:
        try:
            _assign_speakers(cues)
        except Exception as e:  # noqa: BLE001
            log.warning("说话人聚类失败（忽略）: %s", e)
            for c in cues:
                c.pop("_emb", None)
    return {"duration": round(duration, 2), "cues": cues}


def recluster(path: str, cues: list[dict]) -> dict:
    """对已有转写 cue（云端 ASR 说话人分离结果）做 CAM++ 全局声纹二次聚类（2026-11-09）。

    背景：豆包 SSD 对部分音频会把两个真实说话人过碎成多类（实测两人对白出 10 类）、
    或把尾部零散句并丢（碎簇窗口外无徽标）——两者同源，用本地声纹全局聚类重排即可归位。
    cue 时间轴=音频绝对时间；返回同序 cue（spk 重排；聚类失败时 spk 原样返回）。
    """
    with _LOCK:
        load_model()
        spk_model = _load_spk_model()
        if spk_model is None:
            log.warning("CAM++ 模型不可用，二次聚类跳过（保留原编号）")
            return {"cues": cues}
        import librosa

        wav, sr = librosa.load(path, sr=16000, mono=True)
        for c in cues:
            if c["e"] - c["s"] >= MIN_EMBED_SECONDS:
                emb = _embed_cue(spk_model, wav, sr, c["s"], c["e"])
                if emb is not None:
                    c["_emb"] = emb
        _assign_speakers(cues)
    return {"cues": cues}
