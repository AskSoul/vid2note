# 贡献指南

## 提交信息：Conventional Commits

自 **2026-12-15** 起，新提交统一使用以下格式（历史提交的 `【模块】...` 风格保留不动，不做历史重写）：

```
<type>(<scope>): <summary>

<body>

<footer>
```

### type（必填）

| type | 用途 |
|---|---|
| `feat` | 新功能 |
| `fix` | 修 bug |
| `docs` | 文档（含需求池/功能台账） |
| `test` | 测试/探针 |
| `refactor` | 重构（不改行为） |
| `perf` | 性能优化 |
| `build` | 构建/依赖/镜像 |
| `ci` | CI/发布流程 |
| `chore` | 杂项（配置、清理） |
| `revert` | 回退某次提交 |

### scope（可选）

常用：`workbench` / `player` / `learn` / `drive` / `follow` / `ai` / `task` / `settings` / `web` / `server` / `docs` / `probe`。

### summary

- 一句话概括，**≤ 50 个字符**；动词开头，句末不加句号。
- 中文可用；type/scope 用英文。
- 关联需求池编号写在 summary 末尾：`feat(learn): 日语学习试点 (#38)`。

### body

- 与 summary 之间空一行。
- 说明**为什么改、改了什么、怎么验证**；多个改动点用 `-` 列表。
- 每行尽量 ≤ 72 个字符（中文按视觉宽度）。

### footer

- 关闭需求：`Closes #38`
- 仅引用：`Refs: docs/06-需求池.md`
- 破坏性变更：`BREAKING CHANGE: <说明>`

## 示例

```
feat(learn): 日语学习试点 (#38)

- 后端：Kuromoji 分词、日语词汇表、日汉查词、JLPT 判级
- 前端：Intl.Segmenter 解锁词汇/挖空/听写，N 档徽标
- 验证：后端 171 条测试 0 失败；probe-ja-learn 29 断言

Closes #38
```

```
fix(player): 修复全屏退出后控制条残留

退出系统全屏时未同步收起控制条，鼠标移出后仍可见。
改为监听 fullscreenchange 统一复位。

Closes #97
```

## 发布快照

- 公开仓库是 `../vid2note-opensource`：**单提交、无历史**，由本仓库生成。
- 生成命令：`node scripts/release-snapshot.mjs`
  - 只取 `git` 已跟踪文件，排除 `docs/`、`scripts/`、`release/`、`deploy/nginx` 证书等；
  - 用 `release/` 整棵树覆盖快照根（README、compose、env、启动脚本、GitHub Actions 工作流）；
  - 生成前扫描个人邮箱、私钥、真实 Cookie、API Key、本机绝对路径，命中即失败；
  - 只做本地单提交，**不 push**。
- 预构建镜像：快照打 `v*` tag 后，`.github/workflows/docker.yml` 会构建并推送
  `ghcr.io/<owner>/vid2note-{server,web,asr}`。首次发布后到 GitHub Packages 设置里把三个镜像
  可见性改为 **Public**（GHCR 首次发布默认私有），否则匿名用户拉不到。
- 发布前人工过目快照内容，确认后再推 GitHub；主仓库（含完整历史、docs、脚本）**永不 push**。
- **更新发布**：快照每次重新生成都会 `--amend` 单一提交（提交 hash 会变）。已推送过之后再更新，用
  `git push --force origin main`（公开仓库只有一条提交、无协作者时安全）。
- **发镜像**：在快照仓库打 tag 并推送，例如 `git tag v1.0.0 && git push origin v1.0.0`；
  Actions 只在快照仓库运行（主仓库没有 `.github/workflows`）。

## 提交粒度

- 一处改动 / 一个可运行步骤一个 commit，不攒大提交。
- 不把无关改动混进同一个 commit（例如证书、临时诊断脚本）。
- 提交前至少跑过对应构建或单测；探针/验证结果写进 body。
- 直接提交到当前主分支，**不 push**（push 需用户明确要求）。
