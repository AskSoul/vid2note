import { fileURLToPath, URL } from 'node:url'
import { defineConfig } from 'vite'
import vue from '@vitejs/plugin-vue'
import tailwindcss from '@tailwindcss/vite'

export default defineConfig({
  plugins: [vue(), tailwindcss()], // 视觉体系 v2（2026-11-16）：Tailwind v4 构建层（禁 preflight，见 src/styles/tailwind.css；回退=删此行+该 import）
  resolve: {
    alias: {
      '@': fileURLToPath(new URL('./src', import.meta.url)),
    },
  },
  server: {
    port: 5173,
    proxy: {
      '/api': {
        target: 'http://localhost:8080',
        changeOrigin: true,
      },
    },
  },
  build: {
    chunkSizeWarningLimit: 1500,
    rollupOptions: {
      output: {
        // 拆包策略（2026-12-25 M3.2）：
        // - mammoth（CJS）动态 import 会被 Rollup 并进主包——强制拆出懒加载 chunk（AI 助手附件抽取用，二期）
        // - element-plus 全量注册（main.ts app.use(ElementPlus)）单独成 vendor-element：入口 index 不再背 1.3MB，
        //   且 EP 升级/业务改动互不冲掉浏览器长缓存；vue 生态（vue/vue-router/pinia）独立 vendor-vue 并行加载。
        manualChunks(id) {
          const norm = id.replace(/\\/g, '/')
          if (norm.includes('/node_modules/mammoth/') || norm.includes('/node_modules/jszip/')) {
            return 'ai-attach'
          }
          if (/\/node_modules\/(element-plus|@element-plus)\//.test(norm)) {
            return 'vendor-element'
          }
          if (/\/node_modules\/(vue|@vue|vue-router|pinia)\//.test(norm)) {
            return 'vendor-vue'
          }
          // ADR-005：vue-i18n 独立成 vendor-i18n（版本/使用频率与 vue 生态不同，单独长缓存；文案目录走动态 chunk）
          if (/\/node_modules\/(vue-i18n|@intlify)\//.test(norm)) {
            return 'vendor-i18n'
          }
        },
      },
    },
  },
})
