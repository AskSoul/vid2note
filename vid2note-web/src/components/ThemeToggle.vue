<script setup lang="ts">
import { computed } from 'vue'
import { Monitor, Moon, Sunny } from '@element-plus/icons-vue'
import { useThemeStore, type ThemeMode } from '@/stores/theme'

/**
 * 昼夜主题切换（单按钮）：点击在 系统 → 浅色 → 深色 间循环，持久化到 localStorage。
 * 图标显示当前模式：Monitor=系统，Sunny=浅色，Moon=深色。
 */
const theme = useThemeStore()

const cycles: ThemeMode[] = ['system', 'light', 'dark']
const current = computed(() => cycles.find((m) => m === theme.mode) ?? 'system')

const meta: Record<ThemeMode, { label: string; icon: typeof Monitor; next: ThemeMode; nextLabel: string }> = {
  system: { label: '系统', icon: Monitor, next: 'light', nextLabel: '浅色' },
  light: { label: '浅色', icon: Sunny, next: 'dark', nextLabel: '深色' },
  dark: { label: '深色', icon: Moon, next: 'system', nextLabel: '系统' },
}

function onClick() {
  const c = meta[current.value]
  theme.setMode(c.next)
}
</script>

<template>
  <!-- 不用悬浮气泡：原生 title，悬停即提示当前模式 -->
  <button class="theme-btn" :title="`${meta[current].label}，点击切换到${meta[current].nextLabel}`" @click="onClick">
    <el-icon :size="16" class="spin"><component :is="meta[current].icon" /></el-icon>
  </button>
</template>

<style scoped>
.theme-btn {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 32px;
  height: 32px;
  border: 1px solid var(--v2n-border);
  border-radius: 999px;
  background: transparent;
  color: var(--v2n-text);
  cursor: pointer;
  transition: border-color 0.15s, color 0.15s, transform 0.15s;
}
.theme-btn:hover {
  border-color: var(--v2n-accent);
  color: var(--v2n-accent);
}
.theme-btn:active {
  transform: scale(0.92);
}
.spin {
  animation: theme-in 0.35s ease;
}
@keyframes theme-in {
  from {
    transform: rotate(-120deg) scale(0.6);
    opacity: 0;
  }
  to {
    transform: rotate(0deg) scale(1);
    opacity: 1;
  }
}
</style>
