import { onBeforeUnmount, onMounted, watch } from 'vue'
import { uiPrefs } from '@/stores/uiPrefs'
import { registerChatContext, unregisterChatContext, type ChatPageContext } from '@/composables/chatContext'
import { loadWbSnapshot, loadChannelSnapshot, saveChannelSnapshot } from '@/composables/wbSession'
import { type GroupVO } from '@/api/types'
import { buildWbCtx } from './WorkbenchWbCtx'
import type { WorkbenchCtx } from './WorkbenchCtx'

export function init10(ctx: WorkbenchCtx) {
ctx.wbCtxProvider = (): ChatPageContext | null => buildWbCtx(ctx);
}

export function init11(ctx: WorkbenchCtx) {
onMounted(() => registerChatContext(ctx.wbCtxProvider))
onBeforeUnmount(() => unregisterChatContext(ctx.wbCtxProvider))
ctx.aiDataRefreshTimer = undefined;
onMounted(() => window.addEventListener('v2n-ai-data-changed', ctx.onAiDataChanged))
onBeforeUnmount(() => {
  window.removeEventListener('v2n-ai-data-changed', ctx.onAiDataChanged)
  if (ctx.aiDataRefreshTimer) {
    window.clearTimeout(ctx.aiDataRefreshTimer)
    ctx.aiDataRefreshTimer = undefined
  }
})
onMounted(() => {
  if (ctx.tasksLoaded.value) ctx.restoreWbScroll() // 命中会话缓存：先贴回滚动位置，不等后台 refresh
  ctx.refresh().then(() => ctx.restoreWbScroll()) // 2026-11-18 #1：数据到位后贴回上次滚动位置
  ctx.loadGroups()
  ctx.loadCategories()
  // 频道模式：拉该订阅的回填历史（显示在任务网格下方）
  ctx.loadChannelBacklog()
  // URL 带 ?group=N 时直接恢复到该分组页(播放器返回/刷新场景)；URL 缺项回落会话快照（设置返回场景）；「显示分组」已关则平铺视图不恢复。
  // ★频道模式没有分组，也不读工作台通用快照（2026-12-13 用户反馈「创作者视频页面不是没有分组吗，为什么这里
  //   可以看到分组」）：从订阅页点进创作者页、在创作者页刷新，都是「全新挂载且一开始就是频道模式」——原先这里
  //   没判频道模式，会把工作台快照里「上次停在某个分组内」的状态带进创作者页（出现「返回全部 / 某分组」条、
  //   搜索框变成「在「某分组」内搜笔记」、列表按那个分组过滤成空）。同一实例内 工作台→频道 的切换另有 watch
  //   清掉（见下方 channelMode watch），只有全新挂载这条路漏。
  if (!ctx.channelMode.value && uiPrefs.showGroups) {
    const qg = Number(ctx.route.query.group)
    const sg = Number(ctx.wbSnap.group)
    if (Number.isFinite(qg) && qg > 0) ctx.activeGroupId.value = qg
    else if (Number.isFinite(sg) && sg > 0) ctx.activeGroupId.value = sg
  }
  ctx.syncQuery() // 清理/规范化 URL 上的非法参数
  ctx.pageScrollEl.value?.addEventListener('scroll', ctx.onWbScroll, { passive: true })
  window.addEventListener('keydown', ctx.onKeydown)
  // 简洁模式右键菜单：任意点击/右键/滚动/缩放即收起（capture 阶段，先于卡片换卡打开逻辑）
  window.addEventListener('click', ctx.onCtxGlobalClose, true)
  window.addEventListener('contextmenu', ctx.onCtxGlobalClose, true)
  window.addEventListener('scroll', ctx.onCtxGlobalClose, true)
  window.addEventListener('resize', ctx.onCtxGlobalClose)
  document.addEventListener('touchmove', ctx.onTouchMove, { passive: false })
  // SSE 断线兜底轮询
  ctx.pollTimer = window.setInterval(() => {
    if (!ctx.tasksLoaded.value) return // 首次加载/失败重试前不并发轮询（错误态交给页面重试按钮）
    if (ctx.dragApi.isDraggingNow()) return // 拖动中不动 tasks，防止轮询刷新把网格重排、打断占位
    if (ctx.searching.value) return // 搜索中不做全量轮询（处理中任务进度仍由 SSE 实时推送），退出搜索时 refresh 兜底
    if (ctx.watching.size === 0 || !ctx.aggEs || ctx.aggEs.readyState !== 1) ctx.refresh()
  }, 8000)
})
watch(ctx.groups, (gs) => {
  if (ctx.activeGroupId.value != null && !gs.some((g: GroupVO) => g.id === ctx.activeGroupId.value)) ctx.closeGroup()
})
}

export function init12(ctx: WorkbenchCtx) {
watch(
  () => [ctx.channelMode.value, ctx.channelSubId.value] as const,
  ([isCh, subId], [wasCh, wasSubId]) => {
    if (isCh === wasCh && subId === wasSubId) return
    // 1) 离开前的筛选存回**原桶**：此刻 route 已是新值，所以必须用 ownedChannelSubId
    //    （= 本实例原来的归属）来落盘，而不是 saveWbState() 现算——现算会把旧筛选写进目标桶。
    ctx.saveWbState()
    // 2) 载入目标桶，并把本实例归属改到新桶
    ctx.ownedChannelSubId = isCh ? subId : 0
    ctx.applyWbFilters(isCh ? loadChannelSnapshot(subId) : loadWbSnapshot())
    ctx.pendingScrollY = 0 // 跨频道/跨模式不恢复上一个列表的滚动位置
    ctx.lastScrollY = 0
    ctx.activeGroupId.value = null // 频道模式没有分组；回工作台也回到顶层
    ctx.batchMode.value = false
    ctx.batchKeys.value = []
    // 回填批量也要退出：切频道后原勾选的条目属于上一个频道，残留会变成「勾了但看不见」
    ctx.blBatchMode.value = false
    ctx.blBatchKeys.value = []
    ctx.blBatchMsg.value = ''
    ctx.closeBlCtxMenu()
    ctx.channelBacklog.value = []
    // 3) 重拉数据 + 同步 URL（清掉上一模式的筛选参数）
    ctx.refresh()
    ctx.loadGroups()
    ctx.loadChannelBacklog()
    ctx.syncQuery()
  },
)
}

export function init13(ctx: WorkbenchCtx) {
onBeforeUnmount(() => {
  ctx.closeAgg()
  ctx.watching.clear()
  window.removeEventListener('keydown', ctx.onWbFilterKeyCapture, true) // 展开态卸载兜底
  if (ctx.wbScrollTimer) {
    window.clearTimeout(ctx.wbScrollTimer)
    ctx.wbScrollTimer = undefined
  }
  if (ctx.pageScrollEl.value) {
    ctx.pageScrollEl.value.removeEventListener('scroll', ctx.onWbScroll)
    ctx.lastScrollY = Math.round(ctx.pageScrollEl.value.scrollTop)
  }
  // 2026-11-18 #1/#2：离开前把滚动位置落快照；2026-12-08 按「本实例归属的桶」落盘
  // （频道筛选不会写进工作台通用快照——卸载时 route 已变，故用 ownedChannelSubId 而非现算）
  if (ctx.ownedChannelSubId) {
    saveChannelSnapshot(ctx.ownedChannelSubId, {
      status: ctx.statusFilter.value !== 'ALL' ? ctx.statusFilter.value : undefined,
      cat: ctx.catFilter.value !== 'all' ? String(ctx.catFilter.value) : undefined,
      level: ctx.levelFilter.value || undefined,
      lang: ctx.langFilter.value || undefined,
      q: ctx.searchQuery.value.trim() || undefined,
      scrollY: ctx.lastScrollY > 0 ? ctx.lastScrollY : undefined,
    })
  } else {
    ctx.saveWbState()
  }
  window.removeEventListener('keydown', ctx.onKeydown)
  window.removeEventListener('click', ctx.onCtxGlobalClose, true)
  window.removeEventListener('contextmenu', ctx.onCtxGlobalClose, true)
  window.removeEventListener('scroll', ctx.onCtxGlobalClose, true)
  window.removeEventListener('resize', ctx.onCtxGlobalClose)
  document.removeEventListener('touchmove', ctx.onTouchMove)
  if (ctx.pollTimer) window.clearInterval(ctx.pollTimer)
})
}
