<script setup lang="ts">
import { t as tr } from '@/i18n'
import { computed, onMounted, ref, watch } from 'vue'
import { ElMessage } from 'element-plus'
import { Loading, Star, StarFilled } from '@element-plus/icons-vue'
import { addFollowSub, listFollowSubs, type FollowSub } from '@/api/follow'
import { getSettings } from '@/api/settings'
import type { NoteVO } from '@/api/types'
import { PLATFORM_LABELS } from '@/api/types'

/**
 * 播放器「简介」页签（#60 2026-12-04 首版；2026-12-06 抽成组件并加订阅入口）。
 *
 * 抽组件的原因：播放器三套布局分支（桌面 / 触屏横屏 / 竖屏）各内联了一份逐字相同的面板，
 * 三份 md5 一致。改一处行为要同步改三处容易漏，故收敛为单组件。
 *
 * 订阅入口（2026-12-06 用户需求）：作者行加「订阅」按钮，订阅该视频的创作者；
 * 已订阅则显示「已订阅」且不可再点。
 *  - 只对 FollowService 支持的两个平台（B站 / YouTube）出按钮：后端 normalizePlatform 只认这两个，
 *    其余平台点了必然报错，不如直接不给入口（本地任务同理）。
 *  - 已订阅判定不新增后端接口：订阅条目是「用户 × 平台 × 创作者」且量很小（个位数~几十），
 *    一次拉全量在前端比对即可，比多一个 exists 端点更省事，也与订阅页共用同一份判断口径。
 *  - 订阅会顺带建基线（后端 addSub 内同步探测创作者列表），可能耗时数秒，故按钮有 loading 态。
 *    回填条数沿用设置里的「订阅回填条数」（默认 10），与订阅页手动添加的行为一致。
 */
const props = defineProps<{
  note: NoteVO
  /** 发布时间格式化由播放器提供（与顶栏等其它位置共用同一口径） */
  fmtPublished: (v: string | null | undefined) => string
}>()

/** 后端 FollowService 支持的订阅平台（与 normalizePlatform 白名单严格一致） */
const SUBSCRIBABLE = new Set(['bilibili', 'youtube'])

/* ---------- 简介折叠（原样保留 #60 行为） ---------- */
const descExpanded = ref(false)
const descLong = computed(() => {
  const d = props.note.description || ''
  return d.length > 120 || d.split('\n').length > 4
})

/* ---------- 订阅 ---------- */
const subs = ref<FollowSub[]>([])
const subsLoaded = ref(false)
const subscribing = ref(false)

/** 平台归一（后端 normalizePlatform 同款：b站/bili/yt 别名认成标准名） */
function normPlatform(p: string | null | undefined): string {
  const s = (p || '').trim().toLowerCase()
  if (s === 'b站' || s === 'bili') return 'bilibili'
  if (s === 'yt') return 'youtube'
  return s
}

const platform = computed(() => normPlatform(props.note.platform))

/** 作者主页链接（2026-12-06）：
 *  原来只给 B站 做了链接（v-if 写死 platform === 'bilibili'），YouTube 的作者名点不动——
 *  用户反馈「YouTube 视频的作者名称为什么不能点击跳转到主页」。
 *  - B站：authorId 是数字 UID → space.bilibili.com/{uid}
 *  - YouTube：authorId 通常是 UC 开头的 channelId（yt-dlp 的 channel_id）→ /channel/UC...
 *    也可能是 @handle（uploader_id 的另一种形态，历史数据/其它链路可能产生）→ 直接拼
 *  - 其它平台：暂不提供（没有稳定的主页 URL 规则）
 *  本地任务（platform=local）无作者，返回 null。 */
const authorHomeUrl = computed<string | null>(() => {
  const id = (props.note.authorId || '').trim()
  if (!id || !props.note.authorName) return null
  if (platform.value === 'bilibili') return `https://space.bilibili.com/${id}`
  if (platform.value === 'youtube') {
    if (id.startsWith('@')) return `https://www.youtube.com/${id}`
    if (id.startsWith('UC')) return `https://www.youtube.com/channel/${id}`
    // 非 UC 也非 @ 的（如历史遗留的自定义值）按 handle 处理，YouTube 两种路径都兼容
    return `https://www.youtube.com/@${id}`
  }
  return null
})

/** 平台中文名（用于链接 title 提示） */
const platformLabel = computed(() => PLATFORM_LABELS[props.note.platform || ''] || props.note.platform || '')
const creatorUid = computed(() => (props.note.authorId || '').trim())
/** 可订阅：平台在白名单 + 有创作者 ID + 有作者名（无 ID 无法定位创作者，本地任务无作者） */
const canSubscribe = computed(
  () => SUBSCRIBABLE.has(platform.value) && creatorUid.value.length > 0,
)
/** 已订阅的条目（按 平台+创作者ID 比对；后端唯一键同口径） */
const existingSub = computed<FollowSub | null>(() => {
  if (!canSubscribe.value) return null
  return (
    subs.value.find((s) => normPlatform(s.platform) === platform.value && s.creatorUid === creatorUid.value) ??
    null
  )
})
const subscribed = computed(() => existingSub.value != null)

async function loadSubs() {
  try {
    subs.value = await listFollowSubs()
    subsLoaded.value = true
  } catch {
    /* 取不到订阅列表不阻断信息展示：按钮保持「订阅」，点了若重复后端会给出提示 */
    subsLoaded.value = true
  }
}

onMounted(loadSubs)
// 同一播放器页内切换视频（SPA 同路由参数变化不重挂组件）时要重新比对
watch(creatorUid, () => {
  descExpanded.value = false
  loadSubs()
})

async function doSubscribe() {
  if (!canSubscribe.value || subscribed.value || subscribing.value) return
  subscribing.value = true
  try {
    // 回填条数跟随设置（订阅页手动添加同款默认值；取不到就用 10）
    let backfill = 10
    try {
      const s = await getSettings()
      if (s.followBackfill && s.followBackfill > 0) backfill = s.followBackfill
    } catch {
      /* 设置取不到不阻断订阅 */
    }
    const sub = await addFollowSub({
      platform: platform.value,
      creatorUid: creatorUid.value,
      creatorName: props.note.authorName || null,
      backfill,
    })
    // 不重拉全量：本地先插进去，界面立刻变「已订阅」；下次进页以服务端为准
    subs.value = [...subs.value, sub]
    ElMessage.success(
      backfill > 0
        ? tr('player.3672e8fc', [props.note.authorName || creatorUid.value, backfill])
        : tr('player.b3e365c7', [props.note.authorName || creatorUid.value]),
    )
  } catch (e) {
    // 并发/跨页签已订阅时后端回「已经关注过这个创作者了」——按已订阅处理，顺手刷新列表
    const msg = e instanceof Error ? e.message : tr('player.45e0b01b')
    if (msg.includes('已经关注过')) {
      ElMessage.info(msg)
      await loadSubs()
    } else {
      ElMessage.error(msg)
    }
  } finally {
    subscribing.value = false
  }
}
</script>

<template>
  <!-- data-select-scope（2026-12-06 用户需求）：简介内的文字要和「内容总结」一样可选中复制。
       播放器根节点是 .v2n-no-select（UI 文字禁拖选），只有标了 data-select-scope 的内容板块
       会被 main.css 恢复 user-select:text；Ctrl+A 也由 useScopedSelectAll 按该标记局部全选。 -->
  <div class="tab-scroll info-pane" data-select-scope>
    <div class="info-card">
      <div class="info-row">
        <span class="info-label">{{ $t('player.72029594') }}</span>
        <span class="info-value info-title" :title="note.title || ''">{{ note.title || '—' }}</span>
      </div>
      <div class="info-row">
        <span class="info-label">{{ $t('player.a0477e97') }}</span>
        <span class="info-value info-author">
          <span class="info-author-text">
            <a
              v-if="authorHomeUrl"
              class="info-author-link"
              :href="authorHomeUrl"
              target="_blank"
              rel="noopener"
              :title="$t('player.0e8a2015', [platformLabel, note.authorName])"
            >{{ note.authorName }}</a>
            <template v-else>{{ note.authorName || '—' }}</template>
            <span v-if="note.authorName && note.authorId && note.platform !== 'local'" class="info-sub">{{ $t('common.punct.lparen') }}{{ note.platform }} · {{ note.authorId }}{{ $t('common.punct.rparen') }}</span>
          </span>
          <!-- 订阅入口（2026-12-06）：仅 B站 / YouTube 且能定位创作者时出现；已订阅显示稳态文案 -->
          <button
            v-if="canSubscribe"
            type="button"
            class="info-sub-btn"
            :class="{ on: subscribed }"
            :disabled="subscribed || subscribing"
            :title="subscribed ? $t('player.7c8da695') : $t('player.d3e52ced')"
            @click="doSubscribe"
          >
            <el-icon v-if="subscribing" class="is-loading"><Loading /></el-icon>
            <el-icon v-else><component :is="subscribed ? StarFilled : Star" /></el-icon>
            <span>{{ subscribed ? $t('player.63e049ba') : $t('player.6a76845d') }}</span>
          </button>
        </span>
      </div>
      <div class="info-row">
        <span class="info-label">{{ $t('player.aed1fb8e') }}</span>
        <span class="info-value">{{ fmtPublished(note.publishedAt) }}</span>
      </div>
      <div class="info-row">
        <span class="info-label">{{ $t('player.e0055e3b') }}</span>
        <span class="info-value">{{ PLATFORM_LABELS[note.platform || ''] || note.platform || '—' }}</span>
      </div>
      <div class="info-row" v-if="note.sourceUrl">
        <span class="info-label">{{ $t('player.7468b9d3') }}</span>
        <span class="info-value"><a :href="note.sourceUrl" target="_blank" rel="noopener" class="info-link">{{ note.sourceUrl }}</a></span>
      </div>
      <div class="info-desc-wrap">
        <div class="info-label">{{ $t('player.f0125cfd') }}</div>
        <div class="info-desc" :class="{ collapsed: !descExpanded }">{{ note.description || $t('player.0bc04792') }}</div>
        <button v-if="descLong" class="info-desc-toggle" @click="descExpanded = !descExpanded">
          {{ descExpanded ? $t('player.2ace5a31') : $t('player.7854f25d') }}
        </button>
      </div>
    </div>
  </div>
</template>

<style scoped>
/* 说明：以下样式从 Player.vue 原样搬来（#60 2026-12-04 首版 + 2026-12-05 简介 grid 修）。
   因为 Player 的 style 是 scoped，抽组件后这些规则必须跟着组件走，否则不生效。 */
.info-pane {
  padding: 4px 2px;
}
.info-card {
  display: flex;
  flex-direction: column;
  gap: 10px;
}
.info-row {
  display: flex;
  gap: 12px;
  align-items: baseline;
  font-size: 13.5px;
  line-height: 1.6;
}
.info-label {
  flex: 0 0 72px;
  color: var(--v2n-text-dim);
  font-size: 12.5px;
}
.info-value {
  flex: 1;
  min-width: 0;
  word-break: break-word;
}
.info-title {
  font-weight: 600;
}
.info-sub {
  color: var(--v2n-text-dim);
  font-size: 12px;
}
.info-link {
  color: var(--v2n-accent, #3b82f6);
  word-break: break-all;
}
/* 作者行：文字与订阅按钮同一行两端分布（窄屏时按钮换到下一行，见下方媒体查询） */
.info-author {
  display: flex;
  align-items: center;
  gap: 10px;
  flex-wrap: wrap;
}
.info-author-text {
  min-width: 0;
  word-break: break-word;
}
.info-author-link {
  color: inherit;
  text-decoration: none;
  border-bottom: 1px dashed currentColor;
}
.info-author-link:hover {
  color: var(--v2n-accent, #3b82f6);
}
/* 订阅按钮：未订阅=描边主色；已订阅=实心弱化（禁用态但保持可读，不用默认灰） */
.info-sub-btn {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  flex: 0 0 auto;
  padding: 2px 10px;
  border-radius: 999px;
  border: 1px solid var(--v2n-accent, #3b82f6);
  background: transparent;
  color: var(--v2n-accent, #3b82f6);
  font-size: 12.5px;
  line-height: 1.7;
  cursor: pointer;
  transition: background 0.15s, color 0.15s;
}
.info-sub-btn:hover:not(:disabled) {
  background: var(--v2n-accent, #3b82f6);
  color: #fff;
}
.info-sub-btn.on,
.info-sub-btn:disabled {
  border-color: var(--v2n-border, #e5e7eb);
  background: var(--v2n-fill, rgba(0, 0, 0, 0.04));
  color: var(--v2n-text-dim);
  cursor: default;
}
/* 2026-12-05 用户反馈：视频简介上方大片空白——原 flex-column + gap 让 label 独占
   一整行、正文被推到下面；改 grid 两列（label 定宽 / 内容弹性），与上方 info-row 完全同构，间距一致。 */
.info-desc-wrap {
  display: grid;
  grid-template-columns: 72px minmax(0, 1fr);
  gap: 2px 12px;
  align-items: start;
  border-top: 1px solid var(--v2n-border, #e5e7eb);
  margin-top: 4px;
  padding-top: 10px;
}
.info-desc-wrap .info-label {
  padding-top: 1px;
}
.info-desc-wrap .info-desc,
.info-desc-wrap .info-desc-toggle {
  grid-column: 2;
}
.info-desc-wrap .info-desc-toggle {
  margin-top: 2px;
}
.info-desc {
  font-size: 13.5px;
  line-height: 1.75;
  white-space: pre-wrap;
  word-break: break-word;
}
.info-desc.collapsed {
  display: -webkit-box;
  -webkit-line-clamp: 4;
  -webkit-box-orient: vertical;
  overflow: hidden;
}
.info-desc-toggle {
  align-self: flex-start;
  border: none;
  background: none;
  color: var(--v2n-accent, #3b82f6);
  font-size: 12.5px;
  cursor: pointer;
  padding: 0;
}
@media (max-width: 768px) {
  .info-row {
    flex-direction: column;
    gap: 2px;
  }
  .info-label {
    flex: none;
  }
}
</style>