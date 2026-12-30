import { fileURLToPath, URL } from 'node:url'
import { defineConfig } from 'vitest/config'

export default defineConfig({
  resolve: {
    alias: {
      '@': fileURLToPath(new URL('./src', import.meta.url)),
    },
  },
  test: {
    environment: 'node',
    setupFiles: ['./src/i18n/testSetup.ts'],
    include: ['src/**/*.spec.ts'],
    coverage: {
      provider: 'v8',
      reporter: ['text-summary', 'json-summary'],
      reportsDirectory: './coverage',
      all: true,
      // 核心纯逻辑基线（全仓 4.7 万行历史 SFC 未纳入门槛，避免历史低覆盖率误报；T5 债务清单记录）
      // 2026-12-28 第 4' 轮扩大范围：纳入 src/composables/**/*.ts（排除 __tests__ 与 .d.ts）
      include: [
        'src/components/ai/{sessionSync,time,model,work,usage}.ts',
        'src/components/workbench/cardHelpers.ts',
        'src/composables/**/*.ts',
        'src/stores/{dlPrefs,uiPrefs,subPrefs}.ts',
        'src/utils/**/*.ts',
      ],
      exclude: ['src/**/__tests__/**', 'src/**/*.d.ts'],
    },
  },
})
