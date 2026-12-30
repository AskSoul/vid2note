<script setup lang="ts">
import { computed } from 'vue'
import { ArrowDown, Back, Download } from '@element-plus/icons-vue'
import ThemeToggle from '@/components/ThemeToggle.vue'
import type { NoteVO } from '@/api/types'
import { playerDownloadMenu } from './playerDownloadMenu'

/**
 * 播放器顶栏（2026-12-25 从 Player.vue 拆出）：返回、标题、布局编辑/重置、主题、下载菜单。
 * 手机端/触屏横屏整条隐藏由本组件 scoped 媒体查询保持（返回与下载进视频 overlay 与 sheet 头）。
 */
const props = defineProps<{
  title: string
  backLabel: string
  layoutEditMode: boolean
  isBuyer: boolean
  note: NoteVO | null
}>()

/** 与手机顶栏共用同一份菜单配置（playerDownloadMenu.ts），避免两处文案/顺序漂移 */
const downloadMenu = computed(() => playerDownloadMenu(props.note))

const emit = defineEmits<{
  (e: 'back'): void
  (e: 'reset-layout'): void
  (e: 'reset-default'): void
  (e: 'cancel-edit'): void
  (e: 'save-default'): void
  (e: 'download', cmd: string): void
}>()
</script>

<template>
  <div class="player-topbar">
    <el-button text :icon="Back" @click="emit('back')">{{ backLabel }}</el-button>
    <div class="player-title" :title="title">{{ title }}</div>
    <div style="flex: 1" />
    <el-button v-if="!layoutEditMode" text size="small" class="desktop-only" @click="emit('reset-layout')">{{ $t('player.5aa6e0e2') }}</el-button>
    <template v-if="layoutEditMode">
      <el-button size="small" @click="emit('reset-default')">{{ $t('player.47cbd8a0') }}</el-button>
      <el-button size="small" @click="emit('cancel-edit')">{{ $t('player.e2700635') }}</el-button>
      <el-button size="small" type="primary" @click="emit('save-default')">{{ $t('player.f605c1c1') }}</el-button>
    </template>
    <!-- 学习模式/同步滚动已移出顶栏：顶栏只留布局/主题/下载 -->
    <ThemeToggle />
    <el-dropdown v-if="!isBuyer" @command="(cmd: string) => emit('download', cmd)">
      <el-button size="small" type="primary" plain :icon="Download">
        <span class="dl-text">{{ $t('player.8b3fe4a9') }}</span>
        <el-icon class="dl-arrow"><ArrowDown /></el-icon>
      </el-button>
      <template #dropdown>
        <el-dropdown-menu>
          <el-dropdown-item
            v-for="it in downloadMenu"
            :key="it.cmd"
            :command="it.cmd"
            :divided="it.divided"
            :disabled="it.disabled"
            :title="it.title"
          >{{ it.label }}</el-dropdown-item>
        </el-dropdown-menu>
      </template>
    </el-dropdown>
  </div>
</template>

<style scoped>
.player-topbar {
  height: 52px;
  display: flex;
  align-items: center;
  gap: 12px;
  padding: 0 18px;
  background: var(--v2n-panel);
  border-bottom: 1px solid var(--v2n-border);
}
.player-title {
  font-weight: 600;
  color: var(--v2n-heading);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  max-width: 45vw;
}
@media (max-width: 768px) {
  .player-topbar {
    display: none;
  }
  .desktop-only {
    display: none !important;
  }
}
@media (orientation: landscape) and (hover: none), (orientation: landscape) and (pointer: coarse) {
  .player-topbar {
    display: none;
  }
}
</style>
