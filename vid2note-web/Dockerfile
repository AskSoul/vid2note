# 前端：Node 构建 → Nginx 托管（静态 + /api 反代）
# HUB：Docker Hub 加速前缀（国内直连 docker.io 被墙时走 DaoCloud；海外可改回 library）
ARG HUB=docker.m.daocloud.io/library
# 构建加速项：国内默认走 npmmirror；CI/海外可用 --build-arg 改回官方源
ARG NPM_REGISTRY=https://registry.npmmirror.com
FROM ${HUB}/node:20-alpine AS build
WORKDIR /app
ARG NPM_REGISTRY
RUN npm config set registry ${NPM_REGISTRY}
COPY package.json package-lock.json ./
RUN npm ci --no-audit --no-fund
COPY . .
RUN npm run build

FROM ${HUB}/nginx:alpine
COPY nginx.conf /etc/nginx/conf.d/default.conf
COPY --from=build /app/dist /usr/share/nginx/html
EXPOSE 80 443
