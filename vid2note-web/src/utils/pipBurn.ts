/**
 * 画中画烧字幕公共绘制（#33 从 VideoPane.drawPipFrame 抽出）：
 * 组件内的实时烧帧与保活会话（组件卸载后继续烧帧）共用同一段绘制逻辑，观感口径一致。
 * 黑底圆角条 + 主/副行文本，宽度按各自字号实测取最大，换行规则与页面叠加字幕同源。
 */

/** 黑底条内按宽度换行（中文逐字、ASCII 按词贪心） */
export function wrapCtxLine(ctx: CanvasRenderingContext2D, text: string, maxW: number): string[] {
  const lines: string[] = []
  let cur = ''
  const tokens = text.split(/(\s+)/).filter((t) => t)
  for (const tk of tokens) {
    let piece = tk
    while (piece && ctx.measureText(cur + piece).width > maxW && cur) {
      // 当前段放不下：词内再逐字切（长中文串/超长英文单词兜底）
      let cut = piece
      while (cut && ctx.measureText(cur + cut).width > maxW && cut.length > 1) cut = cut.slice(-1)
      lines.push(cur + cut)
      cur = ''
      piece = piece.slice(cut.length)
    }
    cur += piece
  }
  cur && lines.push(cur)
  return lines.length ? lines : [text]
}

/** 把「主/副字幕黑底条」烧进 canvas（w/h=画布逻辑尺寸，主/副行传空串则只烧画面） */
export function burnSubtitleBlock(ctx: CanvasRenderingContext2D, w: number, h: number, main: string, sec: string): void {
  const main0 = main.trim()
  const sec0 = sec.trim()
  if (!main0 && !sec0) return
  const fs = Math.max(14, Math.round(h * 0.048))
  const mainFont = fs + 'px "PingFang SC", "Microsoft YaHei", sans-serif'
  const maxW = w * 0.96 // 与页面叠字幕 96% 同款：单行能容纳的 cue 不再被迫换行
  const lh = fs * 1.5
  ctx.font = mainFont
  const mainLines = main0 ? wrapCtxLine(ctx, main0, maxW) : []
  const secFs = fs * 0.85
  const secFont = secFs + 'px "PingFang SC", "Microsoft YaHei", sans-serif'
  let secLines: string[] = []
  if (sec0) {
    ctx.font = secFont
    secLines = wrapCtxLine(ctx, sec0, maxW)
  }
  // 黑底条宽按各自字号实测取最大（主行/副行字体不同，混排时不互相挤占）
  const maxLineW = (lines: string[], font: string) => {
    ctx.font = font
    return lines.length ? Math.max(...lines.map((l) => ctx.measureText(l).width)) : 0
  }
  const blockH = mainLines.length * lh + secLines.length * secFs * 1.5
  const blockW = Math.min(maxW, Math.max(maxLineW(mainLines, mainFont), maxLineW(secLines, secFont)))
  const x = (w - blockW) / 2
  const y = h - blockH - h * 0.12
  // 黑底圆角条（与页面 overlay 同款观感）
  ctx.fillStyle = 'rgba(0, 0, 0, 0.6)'
  const pad = fs * 0.45
  ctx.beginPath()
  ctx.roundRect(x - pad, y - pad, blockW + pad * 2, blockH + pad * 2, Math.min(10, fs * 0.5))
  ctx.fill()
  ctx.textBaseline = 'top'
  ctx.shadowColor = 'rgba(0, 0, 0, 0.8)'
  ctx.shadowBlur = 2
  let ty = y
  ctx.fillStyle = '#fff'
  ctx.font = mainFont
  for (const l of mainLines) {
    ctx.fillText(l, (w - ctx.measureText(l).width) / 2, ty)
    ty += lh
  }
  if (secLines.length) {
    ctx.fillStyle = 'rgba(255, 255, 255, 0.88)'
    ctx.font = secFont
    for (const l of secLines) {
      ctx.fillText(l, (w - ctx.measureText(l).width) / 2, ty)
      ty += secFs * 1.5
    }
  }
  ctx.shadowBlur = 0
}
