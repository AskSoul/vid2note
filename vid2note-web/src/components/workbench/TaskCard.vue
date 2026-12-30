<script setup lang="ts">
import { computed } from 'vue'
import {
  ArrowDown, Box, Check, Delete, Folder, FolderAdd, FolderOpened, FolderRemove, PriceTag, RefreshRight, VideoPlay,
} from '@element-plus/icons-vue'
import { uiPrefs } from '@/stores/uiPrefs'
import type { CategoryVO, GroupVO, TaskVO } from '@/api/types'
import { canOpenTask } from '@/utils/taskQuickActions'
import {
  PLATFORM_LABELS, PROCESSING_STATUSES, STATUS_LABELS, cardTimeFullOf, cardTimeShortOf, cardTimeTitleOf,
  coverSrcOf, isLiveStatus, levelBadge, levelTitle, liveLabel, liveTitle, shortTime, statusType,
} from './cardHelpers'

/**
 * 工作台任务卡（2026-12-25 从 Workbench.vue 抽出的纯展示组件）：
 * 覆盖列表/图文/卡片三种视图下的笔记卡、分组卡、搜索命中行与组卡；DOM 结构、class 名与拖拽几何保持不变。
 * 根节点事件（pointerdown/click/contextmenu）通过未声明的 attrs 透传到根元素，由父级绑定拖拽与激活逻辑；
 * 按钮动作通过事件上抛。
 */
export interface TaskCardItem {
  key: string
  type: 'task' | 'group'
  id: number
  boardOrder: number | null
  label: string
  task?: TaskVO
}

const props = defineProps<{
  item: TaskCardItem
  view: 'list' | 'gallery' | 'card'
  searching: boolean
  armed: boolean
  dragging: boolean
  dropTarget: boolean
  batchMode: boolean
  batchChecked: boolean
  groups: GroupVO[]
  categories: CategoryVO[]
  coverFailed: Record<number, boolean>
  timeMode: 'published' | 'created'
  subGroupCount: number
  visibleCount: number
}>()

const emit = defineEmits<{
  (e: 'toggle-batch'): void
  (e: 'cover-error', taskId: number): void
  (e: 'open', task: TaskVO): void
  (e: 'retry', id: number): void
  (e: 'archive', task: TaskVO): void
  (e: 'delete', task: TaskVO): void
  (e: 'category-command', cmd: string | number | object): void
  (e: 'group-open', id: number): void
  (e: 'group-disband', id: number): void
  (e: 'group-rename', id: number): void
  (e: 'group-delete', id: number): void
}>()

const isGroup = computed(() => props.item.type === 'group')
const task = computed(() => props.item.task)
const groupData = computed(() => props.groups.find((g) => g.id === props.item.id) ?? null)
const taskGroupName = computed(() => {
  const gid = task.value?.groupId
  return gid != null ? props.groups.find((g) => g.id === gid)?.name : undefined
})
const categoryName = computed(() => {
  const cid = task.value?.categoryId
  return cid != null ? props.categories.find((c) => c.id === cid)?.name : undefined
})
const isLive = computed(() => !!task.value && isLiveStatus(task.value))
const coverSrc = computed(() => (task.value ? coverSrcOf(task.value) : null))
const coverFailed = computed(() => !!task.value && !!props.coverFailed[task.value.id])
const cardTimeShort = computed(() => (task.value ? cardTimeShortOf(task.value, props.timeMode) : ''))
const cardTimeFull = computed(() => (task.value ? cardTimeFullOf(task.value, props.timeMode) : ''))
const cardTimeTitle = computed(() => (task.value ? cardTimeTitleOf(task.value, props.timeMode) : ''))

const rootClasses = computed(() => {
  const base: string[] = ['task-card']
  if (isGroup.value) {
    if (props.view === 'card') base.push('group-card')
    else if (props.view === 'list') base.push('list-row', 'sec-head-list')
    else base.push('gal-card', 'sec-head-gal')
  } else if (props.view === 'card') {
    base.push('note-card')
  } else if (props.view === 'list') {
    base.push('list-row')
    if (props.searching) base.push('search-row')
  } else {
    base.push('gal-card')
  }
  return [
    ...base,
    {
      'drag-armed': props.armed,
      dragging: props.dragging,
      'drop-target': props.dropTarget,
      'batch-on': props.batchMode && props.batchChecked,
    },
  ]
})
const rootTitle = computed(() => {
  if (isGroup.value) return props.view === 'card' ? (props.searching ? props.item.label : '') : undefined
  if (props.view === 'card') return props.searching ? task.value?.title || '' : ''
  return task.value?.title || ''
})
</script>

<template>
  <div class="task-card" :class="rootClasses" :data-key="item.key" :title="rootTitle">
    <!-- 分组卡（行形态，与任务行同尺寸，底色区分） -->
    <template v-if="isGroup && view === 'list'">
      <span class="lr-title"><el-icon :size="15" style="vertical-align: -2px; margin-right: 5px; color: var(--v2n-accent)"><Folder /></el-icon>{{ groupData?.name }}</span>
      <span class="muted lr-meta lr-gcount">
        <template v-if="subGroupCount">{{ subGroupCount }} {{ $t('workbench.f0fdeaa2') }} </template>{{ visibleCount }} {{ $t('workbench.29f5bd79') }}
      </span>
    </template>
    <!-- 分组卡（图卡形态，与图卡同尺寸：文件夹封面占位+信息行） -->
    <template v-else-if="isGroup && view !== 'card'">
      <div class="gal-cover sec-cover-folder">
        <el-icon :size="34"><Folder /></el-icon>
      </div>
      <div class="gal-info">
        <div class="task-title gal-title" :title="groupData?.name">{{ groupData?.name }}</div>
        <div class="muted gal-meta">
          <template v-if="subGroupCount">{{ subGroupCount }} {{ $t('workbench.f0fdeaa2') }} </template>{{ visibleCount }} {{ $t('workbench.29f5bd79') }}
        </div>
      </div>
    </template>
    <!-- 任务行（列表视图） -->
    <template v-else-if="view === 'list'">
      <span v-if="batchMode" class="batch-check" :class="{ on: batchChecked }" @click.stop="emit('toggle-batch')">
        <el-icon v-if="batchChecked"><Check /></el-icon>
      </span>
      <span class="lr-title">{{ task?.title || $t('workbench.de3677e8') }}</span>
      <span class="lr-badges">
        <span v-if="task?.langLevel && uiPrefs.showLevel && uiPrefs.levelDisplay !== 'off'" class="lv-badge" :title="levelTitle(task)">{{ levelBadge(task.langLevel, uiPrefs.levelDisplay) }}</span>
        <el-tag v-if="task && isLive" :type="statusType(task.status)" size="small" class="live-status" :title="liveTitle(task)">{{ liveLabel(task) }}</el-tag>
        <el-tag v-else-if="uiPrefs.statusTag && task" :type="statusType(task.status)" size="small">{{ STATUS_LABELS[task.status] || task.status }}</el-tag>
        <span v-if="task && categoryName" class="muted lr-cat">{{ categoryName }}</span>
        <span v-if="searching && task && taskGroupName" class="muted lr-cat">📁 {{ taskGroupName }}</span>
      </span>
      <span class="muted lr-meta">
        <span class="lrm-plat">{{ task ? PLATFORM_LABELS[task.platform] || task.platform : '' }}</span>
        <!-- 2026-12-04 #50：去掉时长/时间左侧分隔点与本地任务的「本地文件」冗余标签（平台列已示「本地上传」） -->
        <span class="lrm-mid">
          <template v-if="task?.duration">{{ shortTime(task.duration) }}</template>
        </span>
        <span class="lrm-time" :title="task ? cardTimeTitle : undefined">{{ task ? cardTimeFull : '' }}</span>
      </span>
      <span v-if="task && PROCESSING_STATUSES.includes(task.status)" class="lr-progress" :style="{ width: Math.max(2, Math.round(task.progress || 0)) + '%' }" />
    </template>
    <!-- 图文卡（图文视图） -->
    <template v-else-if="view === 'gallery'">
      <div v-if="batchMode" class="batch-check gal-check" :class="{ on: batchChecked }" @click.stop="emit('toggle-batch')">
        <el-icon v-if="batchChecked"><Check /></el-icon>
      </div>
      <div class="gal-cover">
        <img
          v-if="task && coverSrc"
          :src="coverSrc!"
          referrerpolicy="no-referrer"
          loading="lazy"
          decoding="async"
          alt=""
          :class="{ 'gal-img-failed': coverFailed }"
          @error="emit('cover-error', task.id)"
        />
        <el-icon v-else :size="30"><VideoPlay /></el-icon>
        <!-- #51：加载失败渲染占位图标（原内联 display:none 会永久锁死重试） -->
        <span v-if="task && coverSrc && coverFailed" class="gal-cover-fb"><el-icon :size="30"><VideoPlay /></el-icon></span>
        <!-- 2026-12-05 用户要求：任务状态标签移到封面右上角 -->
        <span v-if="task && (isLive || uiPrefs.statusTag)" class="gal-cover-status">
          <el-tag v-if="isLive" :type="statusType(task.status)" size="small" class="live-status" :title="liveTitle(task)">{{ liveLabel(task) }}</el-tag>
          <el-tag v-else :type="statusType(task.status)" size="small">{{ STATUS_LABELS[task.status] || task.status }}</el-tag>
        </span>
        <div v-if="task && PROCESSING_STATUSES.includes(task.status)" class="gal-processing" :title="liveTitle(task)">
          <div class="galp-row">
            <span class="galp-label">{{ liveLabel(task) }}</span>
            <span v-if="task.stepDetail" class="galp-detail">{{ task.stepDetail }}</span>
          </div>
          <div class="galp-bar"><span class="galp-fill" :style="{ width: Math.max(2, Math.round(task.progress || 0)) + '%' }" /></div>
        </div>
        <!-- 2026-12-05-2 用户要求：难度徽标盖在封面左下角、分类标签盖在封面右下角 -->
        <span v-if="task?.langLevel && uiPrefs.showLevel && uiPrefs.levelDisplay !== 'off'" class="gal-cover-lv lv-badge" :title="levelTitle(task)">{{ levelBadge(task.langLevel, uiPrefs.levelDisplay) }}</span>
        <span v-if="uiPrefs.showCatTag && task && categoryName" class="muted gal-cover-cat">{{ categoryName }}</span>
        <span v-else-if="uiPrefs.showCatTag && searching && task && taskGroupName" class="muted gal-cover-cat">📁 {{ taskGroupName }}</span>
      </div>
      <div class="gal-info">
        <div class="task-title gal-title" :title="task?.title || ''">{{ task?.title || $t('workbench.de3677e8') }}</div>
        <!-- 底部一行：平台·时长·时间（恒贴卡片底部，不随标题行数上移） -->
        <div class="gal-foot">
          <span class="muted gal-meta">{{ task ? PLATFORM_LABELS[task.platform] || task.platform : '' }}<template v-if="task?.duration"> · {{ shortTime(task.duration) }}</template> · {{ task ? cardTimeShort : '' }}</span>
        </div>
      </div>
    </template>
    <!-- 分组卡片（卡片视图，与笔记卡片同尺寸） -->
    <template v-else-if="isGroup">
      <div style="display: flex; gap: 10px; align-items: center">
        <span v-if="batchMode" class="batch-check" :class="{ on: batchChecked }" @click.stop="emit('toggle-batch')">
          <el-icon v-if="batchChecked"><Check /></el-icon>
        </span>
        <el-icon :size="26" color="var(--v2n-accent)"><Folder /></el-icon>
        <div style="flex: 1; min-width: 0">
          <div class="task-title" :title="groupData?.name">
            {{ groupData?.name }}
          </div>
          <div class="muted" style="margin-top: 2px">
            <template v-if="subGroupCount">{{ subGroupCount }} {{ $t('workbench.896f6e63') }} </template>{{ visibleCount }} {{ $t('workbench.e75b6fc1') }}
          </div>
        </div>
      </div>
      <!-- 2026-12-05-5 用户口径：分组卡底部加一行空白占位，把高度补齐到与笔记卡一致。 -->
      <div class="note-card-meta group-meta-spacer" aria-hidden="true">&nbsp;</div>
      <div v-if="!uiPrefs.compact && !batchMode" class="card-actions" style="align-items: center; margin-top: auto">
        <el-button size="small" type="primary" plain @click="emit('group-open', item.id)">
          <el-icon style="margin-right: 2px"><FolderOpened /></el-icon>{{ $t('workbench.c8b3987a') }}
        </el-button>
        <el-button size="small" plain @click="emit('group-disband', item.id)">
          <el-icon style="margin-right: 2px"><FolderRemove /></el-icon>{{ $t('workbench.1aa36eaa') }}
        </el-button>
        <div style="flex: 1" />
        <el-button size="small" text @click="emit('group-rename', item.id)">{{ $t('workbench.ad049e03') }}</el-button>
        <el-button size="small" type="danger" text :icon="Delete" @click="emit('group-delete', item.id)" />
      </div>
    </template>
    <!-- 笔记卡片（卡片视图） -->
    <template v-else-if="task">
      <div style="display: flex; gap: 10px; align-items: flex-start">
        <span v-if="batchMode" class="batch-check" :class="{ on: batchChecked }" @click.stop="emit('toggle-batch')">
          <el-icon v-if="batchChecked"><Check /></el-icon>
        </span>
        <div style="flex: 1; min-width: 0">
          <a
            v-if="task.sourceUrl && uiPrefs.cardTitleOpenSource"
            class="task-title"
            :href="task.sourceUrl"
            target="_blank"
            rel="noopener"
            :title="$t('workbench.1a7de78f', [task.title || ''])"
            @click.stop
          >{{ task.title || $t('workbench.a79d6963') }}</a>
          <div v-else class="task-title" :title="task.title || ''">{{ task.title || $t('workbench.a79d6963') }}</div>
        </div>
        <el-tag v-if="uiPrefs.statusTag" :type="statusType(task.status)" size="small">{{ STATUS_LABELS[task.status] || task.status }}</el-tag>
      </div>

      <!-- 进度条 absolute 贴卡片底边；步骤/失败文案并入下方 meta 行（处理中/失败/完成卡结构一致、高度天然相等） -->
      <span
        v-if="task.status !== 'DONE' && task.status !== 'FAILED'"
        class="note-progress"
        :style="{ width: Math.max(2, Math.round(task.progress || 0)) + '%' }"
      />

      <div class="muted note-card-meta">
        <!-- 2026-12-28 方案 A：失败原因摘要并入 meta 行（复用 .note-step 单行省略），不再独立占行撑高卡片；完整内容 hover title -->
        <template v-if="task.status === 'FAILED'">
          <span class="note-step note-error" :title="task.errorMsg || $t('workbench.187eca9f')">{{ $t('workbench.6a52e4c9') }}{{ task.errorMsg || $t('workbench.187eca9f') }}</span> ·
        </template>
        <!-- 2026-12-06：处理中的步骤文案并入本行最前（主色突出），不再单独占行 -->
        <template v-else-if="task.stepDetail && task.status !== 'DONE'">
          <span class="note-step" :title="task.stepDetail">{{ task.stepDetail }}</span> ·
        </template>
        {{ PLATFORM_LABELS[task.platform] || task.platform }}
        <template v-if="task.duration"> · {{ shortTime(task.duration) }}</template>
        <template v-if="categoryName"> · {{ categoryName }}</template>
        <!-- 卡片难度徽标跟随设置→常规（三态 off/star/plain） -->
        <template v-if="task.langLevel && uiPrefs.showLevel && uiPrefs.levelDisplay !== 'off'"> · <span class="lv-badge" :title="levelTitle(task)">{{ levelBadge(task.langLevel, uiPrefs.levelDisplay) }}</span></template>
        <template v-if="searching && taskGroupName"> · 📁 {{ taskGroupName }}</template>
        · <span :title="cardTimeTitle">{{ cardTimeFull }}</span>
      </div>

      <div v-if="!uiPrefs.compact && !batchMode" class="card-actions" style="margin-top: 2px">
        <!-- 失败卡片：有字幕（hasCues）即可打开笔记；无字幕主操作位放「重试」；处理中按钮不禁用（可进笔记页看旧内容回显） -->
        <el-button
          v-if="task.status === 'FAILED' && !canOpenTask(task)"
          size="small"
          type="primary"
          :icon="RefreshRight"
          @click="emit('retry', task.id)"
        >
          {{ $t('workbench.e0438e9a') }}
        </el-button>
        <el-button v-else size="small" type="primary" @click="emit('open', task)">
          <el-icon style="margin-right: 2px"><FolderOpened /></el-icon>{{ $t('workbench.f963e646') }}
        </el-button>
        <div style="flex: 1" />
        <!-- persistent=false：关闭态销毁 teleport 菜单——平铺视图 165 张卡若每卡常驻一份全分类菜单，点开时才创建 -->
        <el-dropdown trigger="click" :persistent="false" @command="(cmd: string | number | object) => emit('category-command', cmd)">
          <el-button size="small" :icon="PriceTag">
            {{ $t('workbench.2ae61a56') }}<el-icon style="margin-left: 2px"><ArrowDown /></el-icon>
          </el-button>
          <template #dropdown>
            <el-dropdown-menu>
              <el-dropdown-item :command="-1" :class="{ 'is-active-cat': !task.categoryId }">{{ $t('workbench.81d2983b') }}</el-dropdown-item>
              <el-dropdown-item
                v-for="c in categories"
                :key="c.id"
                :command="c.id"
                :class="{ 'is-active-cat': task.categoryId === c.id }"
                divided
              >
                {{ c.name }}
              </el-dropdown-item>
              <el-dropdown-item command="__new" divided :icon="FolderAdd">{{ $t('workbench.1758b819') }}</el-dropdown-item>
            </el-dropdown-menu>
          </template>
        </el-dropdown>
        <el-button size="small" :icon="Box" @click="emit('archive', task)">
          {{ task.archived ? $t('workbench.f1cc50d1') : $t('workbench.26ddeb7d') }}
        </el-button>
        <el-button size="small" type="danger" text :icon="Delete" @click="emit('delete', task)">{{ $t('workbench.1ec0c0e5') }}</el-button>
      </div>
    </template>
  </div>
</template>

<style scoped>
/* 失败原因摘要：复用全局 .note-step 的单行省略布局（max-width:55% / ellipsis / nowrap），仅改配色与字重 */
.note-card .note-error {
  color: var(--v2n-danger, #f56c6c);
  font-weight: 600;
}
</style>
