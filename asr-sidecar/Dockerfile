# FunASR 转写 Sidecar（CPU 与 GPU 同一镜像，ASR_DEVICE 选择设备）
# HUB：Docker Hub 加速前缀（国内直连 docker.io 被墙时走 DaoCloud；海外可改回 library）
ARG HUB=docker.m.daocloud.io/library
# 构建加速项：国内默认走清华 PyPI；CI/海外可用 --build-arg 改回官方源
ARG PIP_INDEX=https://pypi.tuna.tsinghua.edu.cn/simple
FROM ${HUB}/python:3.10-slim
ARG PIP_INDEX

ENV PYTHONUNBUFFERED=1 \
    PIP_NO_CACHE_DIR=1 \
    MODELSCOPE_CACHE=/models/modelscope \
    HF_HOME=/models/hf

# ffmpeg（抽音轨/时长探测）与编译依赖
RUN apt-get update && apt-get install -y --no-install-recommends \
        ffmpeg build-essential \
    && rm -rf /var/lib/apt/lists/*

WORKDIR /app
COPY requirements.txt requirements.lock.txt ./
# CPU 版 torch（GPU 部署时替换为对应 cuXXX wheel 或使用 nvidia runtime）。
# pytorch CPU 索引上个别依赖轮子元数据异常（typing-extensions），先从清华镜像预装 torch 依赖，
# 避免 pip 回退到源码构建时在 pytorch 索引内找不到构建依赖（flit_core）。
RUN pip install -i ${PIP_INDEX} \
        "typing-extensions>=4.10.0" sympy networkx jinja2 filelock fsspec \
    && pip install torch==2.14.1+cpu torchaudio==2.11.1+cpu --index-url https://download.pytorch.org/whl/cpu \
    && pip install -r requirements.lock.txt -i ${PIP_INDEX}

COPY app.py engine_funasr.py ./

EXPOSE 8800
CMD ["uvicorn", "app:app", "--host", "0.0.0.0", "--port", "8800"]
