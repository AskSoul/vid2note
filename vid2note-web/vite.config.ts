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
        // mammoth（CJS）动态 import 会被 Rollup 并进主包——强制拆出懒加载 chunk（AI 助手附件抽取用，二期）
        manualChunks(id) {
          if (id.includes('node_modules/mammoth') || id.includes('node_modules/jszip')) {
            return 'ai-attach'
          }
        },
      },
    },
  },
})
