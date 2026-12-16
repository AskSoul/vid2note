# 后端：多阶段构建（Maven 编译 → Temurin 17 JRE 运行）
# 运行层自带 ffmpeg 与 yt-dlp（下载/抽音轨需要）
# HUB：Docker Hub 加速前缀（国内直连 docker.io 被墙时走 DaoCloud；海外可改回 library）
ARG HUB=docker.m.daocloud.io/library
# 构建加速项：国内默认走镜像；CI/海外可用 --build-arg 改回官方源
ARG PIP_INDEX=https://pypi.tuna.tsinghua.edu.cn/simple
ARG DENO_BASE=https://registry.npmmirror.com/-/binary/deno
FROM ${HUB}/maven:3.9-eclipse-temurin-17 AS build
WORKDIR /src
COPY pom.xml .
RUN mvn -q -B dependency:go-offline
COPY src ./src
RUN mvn -q -B -DskipTests package

FROM ${HUB}/eclipse-temurin:17-jre
# 全局 ARG 在 FROM 后需重新声明才能在 RUN 中使用
ARG PIP_INDEX
ARG DENO_BASE
RUN apt-get update \
    && apt-get install -y --no-install-recommends ffmpeg python3 python3-pip unzip curl ca-certificates \
    && rm -rf /var/lib/apt/lists/*
# yt-dlp 走 pypi 清华镜像安装（比 GitHub release 直连更稳；平台风控变化时仅需升级该包）
# 版本下限：2026.10.26 实测基线（双层平台支持模型依赖较新 extractor；>= 允许自动取更新）
# yt-dlp-ejs：YouTube JS 挑战（n 挑战等）求解器——2025+ 的 yt-dlp 缺它会导致部分格式拿不到 URL
RUN pip3 install --break-system-packages --no-cache-dir \
        -i ${PIP_INDEX} "yt-dlp>=2026.10.26" yt-dlp-ejs bgutil-ytdlp-pot-provider
# deno：yt-dlp 的 JS 运行时（无它 YouTube 提取降级且易被风控）；国内默认走 npmmirror 二进制镜像
ARG DENO_VERSION=2.9.7
RUN curl -fsSL -o /tmp/deno.zip \
        "${DENO_BASE}/v${DENO_VERSION}/deno-x86_64-unknown-linux-gnu.zip" \
    && unzip -o /tmp/deno.zip -d /usr/local/bin \
    && chmod +x /usr/local/bin/deno \
    && rm -f /tmp/deno.zip

WORKDIR /app
COPY --from=build /src/target/vid2note-server.jar app.jar
EXPOSE 8080
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=75", "-jar", "app.jar"]
