# 第三方组件与数据许可

本项目自身以 [MIT](LICENSE) 发布。仓库中包含或运行时会使用以下第三方组件/数据，其版权与许可归各自作者所有：

## 内置数据与字体

### CEFR-J Wordlist

- 文件：`vid2note-server/src/main/resources/dict/CEFR-J_wordlist.tsv`
- 来源：CEFR-J Wordlist Ver 1.6（Tono Laboratory / CEFR-J，<https://www.cefr-j.org/>）
- 许可：**Creative Commons Attribution-ShareAlike 4.0 International（CC BY-SA 4.0）**
  <https://creativecommons.org/licenses/by-sa/4.0/>
- 说明：本项目仅提取「词形 + CEFR 等级」两列并转为 TSV，属于对原数据的改编；该文件继续按 CC BY-SA 4.0 提供。
  商业使用请自行确认署名与相同方式共享义务。

### JLPT 词表

- 文件：`vid2note-server/src/main/resources/dict/JLPT_wordlist.tsv`
- 来源：<https://github.com/elzup/jlpt-word-list>
- 版权：Copyright (c) 2020 Jamie Sinclair；Copyright (c) 2020 elzup
- 许可：MIT License（全文如下）

```
MIT License

Copyright (c) 2020 Jamie Sinclair
Copyright (c) 2020 elzup

Permission is hereby granted, free of charge, to any person obtaining a copy
of this software and associated documentation files (the "Software"), to deal
in the Software without restriction, including without limitation the rights
to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
copies of the Software, and to permit persons to whom the Software is
furnished to do so, subject to the following conditions:

The above copyright notice and this permission notice shall be included in all
copies or substantial portions of the Software.

THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
SOFTWARE.
```

### Noto Sans SC

- 文件：`vid2note-server/src/main/resources/fonts/NotoSansSC-Regular.ttf`、`NotoSansSC-Bold.ttf`
- 版权：(c) 2014-2021 Adobe (<http://www.adobe.com/>)，Reserved Font Name "Source"
- 许可：SIL Open Font License 1.1；完整许可见
  `vid2note-server/src/main/resources/fonts/OFL.txt` 或 <https://openfontlicense.org/>

## 运行时下载 / 容器内安装（不随仓库分发）

| 组件 | 用途 | 许可 / 来源 |
|---|---|---|
| ECDICT | 英汉词典（首次使用时下载为 SQLite） | MIT，<https://github.com/skywind3000/ECDICT> |
| FunASR / Paraformer | 本地语音识别 Sidecar 模型（首次启动下载） | 遵循上游 FunASR / ModelScope 模型许可，<https://github.com/modelscope/FunASR> |
| yt-dlp | 视频下载（容器构建时安装） | Unlicense，<https://github.com/yt-dlp/yt-dlp> |
| ffmpeg | 音视频处理（容器构建时安装） | LGPL/GPL（取决于构建选项），<https://ffmpeg.org/legal.html> |
| Deno | yt-dlp JS 运行时（容器构建时安装） | MIT，<https://github.com/denoland/deno> |
| bgutil-ytdlp-pot-provider | YouTube PO Token（可选容器） | 见上游仓库 |

Java / 前端依赖的许可随 `pom.xml`、`package-lock.json` 中的各包分发，请以各包自带 LICENSE 为准。

## 免责

本项目不包含任何用户数据、平台账号 Cookie、API Key 或下载的视频内容。使用本项目时请遵守各平台服务条款与版权法规，仅处理你有权访问和使用的内容。
