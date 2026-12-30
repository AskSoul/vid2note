<script setup lang="ts">
import { Back, Clock, Collection, Folder, Notebook, Setting, Star, User } from '@element-plus/icons-vue'
import BrandLogo from '@/components/BrandLogo.vue'

defineProps<{
  channelMode: boolean
  channelName: string
  channelPlatform: string
  platformLabel: string
  followBadgeCount: number
  showFollowBadge: boolean
  isTouch: boolean
  accountName: string
  /** 频道/合集模式下的标题后缀（默认「已生成的任务」，合集页传「合集详情」） */
  modeLabel?: string
}>()

const emit = defineEmits<{
  (e: 'back-channel'): void
  (e: 'go-workbench'): void
  (e: 'go-history'): void
  (e: 'go-following'): void
  (e: 'go-drive'): void
  (e: 'account-command', cmd: string): void
}>()
</script>

<template>
  <div class="topbar" :class="{ 'topbar-channel': channelMode }">
    <!-- 频道模式（2026-12-05-18）：顶栏换成「返回订阅 + 创作者名 + 平台标签」，
         其余按钮保留（历史/订阅/账号下拉对频道页同样有用） -->
    <template v-if="channelMode">
      <el-button text :icon="Back" class="chan-back" @click="emit('back-channel')">{{ $t('workbench.f898a4cf') }}</el-button>
      <!-- ★2026-12-08 手机端溢出修复：品牌名必须单行省略——原来没有 nowrap/min-width:0，
           中文长名（如「疯狂赚钱实验室」）在 56px 顶栏里被逐字拆成竖排单列（实测 brandH=69 > 57），
           并把右侧图标挤出视口。title 保留完整名供悬停/长按查看。 -->
      <span class="brand chan-brand" style="cursor: default" :title="channelName || $t('workbench.85e9aeb3')">{{ channelName || $t('workbench.85e9aeb3') }}</span>
      <el-tag v-if="channelPlatform" size="small" type="info" class="chan-plat">{{ platformLabel }}</el-tag>
      <span class="muted">{{ modeLabel || $t('workbench.8810f3f2') }}</span>
    </template>
    <template v-else>
      <span class="brand" @click="emit('go-workbench')"><BrandLogo :size="20" /> Vid2Note</span>
      <span class="muted">{{ $t('workbench.c1f4a230') }}</span>
    </template>
    <div style="flex: 1" />
    <!-- 观看历史入口（2026-11-13）：账号名称左侧历史图标按钮。
         ★2026-12-08 频道模式隐藏：顶栏已有「← 订阅」（返回订阅页）+ 创作者名 + 平台标签，
         再放「历史/订阅」两个图标会把 390px 顶栏挤满（实测各占 44px），
         创作者名被压到只剩 2 字。频道页的核心信息是「我现在看的是谁的频道」。 -->
    <div v-if="!channelMode" class="topbar-actions">
      <el-button text :icon="Clock" class="hist-btn" :title="$t('workbench.ca67ed2d')" @click="emit('go-history')">{{ $t('workbench.fb0462d3') }}</el-button>
      <el-badge
        :value="followBadgeCount"
        :hidden="!showFollowBadge || followBadgeCount <= 0"
        :max="99"
        :offset="[-4, 2]"
        class="follow-badge-wrap"
      >
        <el-button text :icon="Star" class="hist-btn" :title="$t('workbench.f898a4cf')" @click="emit('go-following')">{{ $t('workbench.f898a4cf') }}</el-button>
      </el-badge>
      <el-button text :icon="Folder" class="hist-btn" :title="$t('workbench.dad266d7')" @click="emit('go-drive')">{{ $t('workbench.dad266d7') }}</el-button>
    </div>
    <!-- 设置入口收进账号下拉（跳常规板块），顶栏不再放（2026-11-04 真机反馈全端去掉） -->
    <!-- 触屏无 hover：账号菜单（笔记/生词入口）用点击触发，桌面保留 hover 展开 -->
    <el-dropdown :trigger="isTouch ? 'click' : 'hover'" @command="emit('account-command', String($event))">
      <span class="acct-trigger" style="cursor: pointer; color: var(--v2n-text)">
        <el-icon style="vertical-align: -2px"><User /></el-icon>
        <!-- ★2026-12-08：账号名单独包一层，才能做「省略号」而不是硬裁切
             （裸文本节点上的 overflow:hidden 只会切断文字、不出省略号）。
             手机端频道模式下整段隐藏，只留用户图标——见 main.css。 -->
        <span class="acct-name">{{ accountName }}</span>
      </span>
      <template #dropdown>
        <el-dropdown-menu>
          <el-dropdown-item command="notes" :icon="Notebook">{{ $t('workbench.426d7ad1') }}</el-dropdown-item>
          <el-dropdown-item command="vocab" :icon="Collection">{{ $t('workbench.6687d6f9') }}</el-dropdown-item>
          <el-dropdown-item command="settings" :icon="Setting" divided>{{ $t('workbench.d9a60abb') }}</el-dropdown-item>
        </el-dropdown-menu>
      </template>
    </el-dropdown>
  </div>
</template>
