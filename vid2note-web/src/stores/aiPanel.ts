import { ref } from 'vue'

/**
 * AI 助手面板共享状态（#61，2026-12-04）。
 * AiAssistant 是全局悬浮组件（App.vue 挂载），开合状态原本只在组件内部；
 * 播放器需要感知开合来决定是否暂停视频（设置→常规「打开 AI 助手时暂停视频」，默认开），
 * 故抽一个轻量模块级 reactive：AiAssistant 写、Player 读。
 */
export const aiPanelOpen = ref(false)