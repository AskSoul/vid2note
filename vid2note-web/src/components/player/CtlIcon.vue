<script setup lang="ts">
/**
 * 播放器控制条图标：B 站式线性描边风格（stroke 1.8 圆头），播放控制类保持实心；
 * 切换类按钮提供成对形态（宽屏 <>/><、网页全屏与全屏的向外/向内箭头），
 * 尺寸用 em 跟随控制条字号缩放，currentColor 着色。
 */
withDefaults(defineProps<{ name: string; size?: string }>(), { size: '1.3em' })

const S = 'fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round"'
const ICONS: Record<string, string> = {
  // —— 播放控制：实心（B 站同款） ——
  play: '<path d="M8 5.3v13.4L18.8 12z" />',
  pause: '<path d="M7.4 5.5h2.7v13H7.4zM13.9 5.5h2.7v13h-2.7z" />',
  prev: '<path d="M6.8 6h2v12h-2z" /><path d="M17.6 6.4v11.2L9.4 12z" />',
  next: '<path d="M15.2 6h2v12h-2z" /><path d="M6.4 6.4v11.2L14.6 12z" />',
  replay: `<g ${S}><path d="M3 12a9 9 0 109-9 9.75 9.75 0 00-6.74 2.74L3 8" /><path d="M3 3v5h5" /></g>`,
  // —— 功能：线性描边 ——
  volume: `<g ${S}><path d="M11 5.5L6.5 9H3.5v6h3L11 18.5v-13z" /><path d="M14.5 9a4.2 4.2 0 010 6" /><path d="M17 6.8a7.6 7.6 0 010 10.4" /></g>`,
  volumeOff: `<g ${S}><path d="M11 5.5L6.5 9H3.5v6h3L11 18.5v-13z" /><path d="M15.5 9.5l5 5M20.5 9.5l-5 5" /></g>`,
  settings: `<g ${S}><circle cx="12" cy="12" r="3.2" /><path d="M19.4 15a1.65 1.65 0 00.33 1.82l.06.06a2 2 0 010 2.83 2 2 0 01-2.83 0l-.06-.06a1.65 1.65 0 00-1.82-.33 1.65 1.65 0 00-1 1.51V21a2 2 0 01-2 2 2 2 0 01-2-2v-.09A1.65 1.65 0 009 19.4a1.65 1.65 0 00-1.82.33l-.06.06a2 2 0 01-2.83 0 2 2 0 010-2.83l.06-.06a1.65 1.65 0 00.33-1.82 1.65 1.65 0 00-1.51-1H3a2 2 0 010-4h.09A1.65 1.65 0 004.6 9a1.65 1.65 0 00-.33-1.82l-.06-.06a2 2 0 010-2.83 2 2 0 012.83 0l.06.06a1.65 1.65 0 001.82.33H9a1.65 1.65 0 001-1.51V3a2 2 0 012-2 2 2 0 012 2v.09a1.65 1.65 0 001 1.51 1.65 1.65 0 001.82-.33l.06-.06a2 2 0 012.83 0 2 2 0 010 2.83l-.06.06a1.65 1.65 0 00-.33 1.82V9a1.65 1.65 0 001.51 1H21a2 2 0 010 4h-.09a1.65 1.65 0 00-1.51 1z" /></g>`,
  pip: `<g ${S}><rect x="2.5" y="4.5" width="19" height="15" rx="2.2" /><rect x="11.5" y="11.5" width="7" height="5" rx="1" fill="currentColor" stroke="none" /></g>`,
  wide: `<g ${S}><path d="M9.5 6.5L4.5 12l5 5.5" /><path d="M14.5 6.5l5 5.5-5 5.5" /></g>`,
  wideExit: `<g ${S}><path d="M4.5 6.5l5 5.5-5 5.5" /><path d="M19.5 6.5l-5 5.5 5 5.5" /></g>`,
  webFull: `<g ${S}><path d="M14.5 4H20v5.5M20 4l-6.5 6.5M9.5 20H4v-5.5M4 20l6.5-6.5" /></g>`,
  webFullExit: `<g ${S}><path d="M4 14h6v6M20 10h-6V4M14 10l7-7M10 14l-7 7" /></g>`,
  full: `<g ${S}><path d="M8.5 3.5H6a2.5 2.5 0 00-2.5 2.5v2.5" /><path d="M15.5 3.5H18A2.5 2.5 0 0120.5 6v2.5" /><path d="M20.5 15.5V18a2.5 2.5 0 01-2.5 2.5h-2.5" /><path d="M3.5 15.5V18A2.5 2.5 0 006 20.5h2.5" /></g>`,
  // 退出全屏（2026-12-14 用户从 6 个方案中选定 D）：四角括号向内收拢（Feather minimize 式）。
  // 与「进入全屏」的四角向外括号形成方向对比；同时统一用于手机端页面全屏按钮的退出态
  // （Player.vue `.m-tabs-fs`，见下）。fullExit 的 path 特征 = `M8 3.5v3`。
  fullExit: `<g ${S}><path d="M8 3.5v3a2 2 0 0 1-2 2H3.5" /><path d="M16 3.5v3a2 2 0 0 0 2 2h2.5" /><path d="M16 20.5v-3a2 2 0 0 0 2-2h2.5" /><path d="M8 20.5v-3a2 2 0 0 1-2-2H3.5" /></g>`,
  // —— 学习功能：线性循环箭头 + 中心文字；遮挡板=描边框 + 实心遮挡带 ——
  repeatOne: `<g ${S}><path d="M17 1.5l3.5 3.5-3.5 3.5" /><path d="M20.5 5H7a4 4 0 00-4 4v2" /><path d="M7 22.5L3.5 19 7 15.5" /><path d="M3.5 19h13.5a4 4 0 004-4v-2" /></g><text x="12" y="14.6" font-size="7.5" font-weight="700" text-anchor="middle" fill="currentColor" stroke="none">1</text>`,
  abLoop: `<g ${S}><path d="M17 1.5l3.5 3.5-3.5 3.5" /><path d="M20.5 5H7a4 4 0 00-4 4v2" /><path d="M7 22.5L3.5 19 7 15.5" /><path d="M3.5 19h13.5a4 4 0 004-4v-2" /></g><text x="12" y="14.3" font-size="6.2" font-weight="700" text-anchor="middle" fill="currentColor" stroke="none">AB</text>`,
  mask: `<g ${S}><rect x="3" y="4.5" width="18" height="15" rx="2.5" /></g><path d="M3.5 13.5h17v3.5a2.5 2.5 0 01-2.5 2.5H6a2.5 2.5 0 01-2.5-2.5z" fill="currentColor" stroke="none" />`,
  // 字幕板块（全屏右侧字幕列表开关）：文档行 + 侧栏
  transcript: `<g ${S}><rect x="2.5" y="4" width="14" height="16" rx="2.2" /><path d="M6 8.5h7M6 12h7M6 15.5h4.5" /><path d="M19.5 8v8" /></g>`,
  // CC 字幕快捷开关（手机端功能行）：描边圆角框 + CC 字样（YouTube CC 同款语义）
  cc: `<g ${S}><rect x="2.5" y="4.5" width="19" height="15" rx="3" /></g><text x="12" y="14.7" font-size="6.8" font-weight="700" text-anchor="middle" fill="currentColor" stroke="none">CC</text>`,
  // 学习模式开关（2026-11-15 重绘，替代旧 Reading 书本）：学士帽（帽板 + 帽身 + 垂穗带点）
  learn: `<g ${S}><path d="M2.5 9.3L12 4.8l9.5 4.5L12 13.8z" /><path d="M6.5 11.6v4.4c0 1.4 2.4 2.7 5.5 2.7s5.5-1.3 5.5-2.7v-4.4" /><path d="M21.5 9.3v5.5" /><circle cx="21.5" cy="16" r="0.8" fill="currentColor" stroke="none" /></g>`,
}
</script>

<template>
  <svg
    class="ctl-svg"
    :style="{ width: size, height: size }"
    viewBox="0 0 24 24"
    fill="currentColor"
    aria-hidden="true"
    v-html="ICONS[name] ?? ''"
  />
</template>
