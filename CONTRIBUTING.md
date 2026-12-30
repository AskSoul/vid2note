# 贡献指南

感谢参与 Vid2Note！提交前请先阅读本指南与 [README.md](README.md)。

## 开发环境

依赖：JDK 17、Maven、Node 18+、MySQL 8、Redis 7（可选）、ffmpeg、yt-dlp。

```bash
# 1. 初始化数据库（MySQL）
mysql -uroot -p < vid2note-server/src/main/resources/sql/schema.sql

# 2. 后端
cd vid2note-server
VID2NOTE_MASTER_KEY=<32 字节 base64> VID2NOTE_JWT_SECRET=<32 字符以上随机串> VID2NOTE_INTERNAL_TOKEN=<随机令牌> \
  SPRING_DATASOURCE_PASSWORD=<数据库密码> mvn spring-boot:run
# 没有 Redis 时可加 VID2NOTE_KV_MODE=memory 降级为内存存储

# 3. ASR Sidecar（联调可用桩模式）
cd asr-sidecar
pip install -r requirements.txt
ASR_STUB=1 uvicorn app:app --port 8800

# 4. 前端
cd vid2note-web
npm ci
npm run dev   # http://localhost:5173，/api 代理到 8080
```

## 测试与构建

```bash
# 后端单测（需 JDK 17）
cd vid2note-server && mvn test

# 前端检查
cd vid2note-web
npm run lint
npm run typecheck
npm test
npm run check:circular
npm run build
```

新增逻辑请补对应单测；提交前确保上述命令通过。

## 代码约定

- 前端遵循 `views/ → components/ → composables/ → stores/ → api/ utils/` 单向依赖，禁止循环依赖与跨层深引。
- 新样式默认 scoped；全局样式限定到组件根作用域，禁止裸写通用类名。
- 日志、错误处理、常量、请求封装、状态管理沿用现有实现，不引入第二套方案。
- 不新增不必要的依赖；重依赖（pdfjs、mammoth 等）保持动态 import。
- 数据库结构改动需同时更新 `schema.sql`、`deploy/mysql/init.sql` 与启动迁移，保持幂等与可回滚。

## 提交与 PR

- 提交信息使用 Conventional Commits：`<type>(<scope>): <摘要>`，正文说明改了什么、为什么、怎么验证。
- 一个提交只做一件事；不夹带无关改动。
- 请勿提交密钥、Cookie、`.env`、个人路径、截图或构建产物。
- 仅处理你有权访问和使用的内容，遵守各平台服务条款与版权规定。

## 开源协议

提交代码即表示同意以 [MIT](LICENSE) 协议发布。