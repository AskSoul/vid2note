import type { PlayerCtx } from './PlayerTypes'
import { computed, nextTick, onBeforeUnmount, onMounted, reactive, ref, watch } from 'vue'
import { Box, Collection, CollectionTag, Position, FolderAdd, Document, PriceTag } from '@element-plus/icons-vue'
import { readBack, withBack } from '@/utils/nav'
import { installScopedSelectAll } from '@/composables/useScopedSelectAll'
import { chatCtxBudget, chatHostEl, fmtChatTs, registerChatContext, registerChatSeek, unregisterChatContext, unregisterChatSeek, type ChatPageContext } from '@/composables/chatContext'
import { type ContextMenuItem } from '@/components/contextMenuTypes'
import { useDialogResize } from '@/composables/useDialogResize'
import { type CategoryVO, type GroupVO, type Cue } from '@/api/types'
import { parseOutline, type OutlineHeading } from '@/utils/markdownOutline'
import { t as tr } from '@/i18n'

export function init11(ctx: PlayerCtx) {
ctx.pageFs = ref(false);
ctx.playerMenu = reactive({ visible: false, x: 0, y: 0 });
ctx.playerFromSubscription = computed(() => {
  if (ctx.route.query.from === 'channel' || ctx.route.query.from === 'following') return true
  if (typeof ctx.route.query.channel === 'string' && ctx.route.query.channel) return true
  const back = readBack(ctx.route.query)
  if (back.startsWith('/channel/') || back.startsWith('/following')) return true
  if (back.startsWith('/workbench')) {
    const qi = back.indexOf('?')
    if (qi >= 0) {
      const q = new URLSearchParams(back.slice(qi + 1).split('#')[0])
      if (q.get('channel')) return true
    }
  }
  return false
});
ctx.menuCategories = ref<CategoryVO[]>([]);
ctx.catDialogVisible = ref(false);
ctx.catDlgFull = ref(false);
ctx.newCatName = ref('');
ctx.catDlgEl = ref();
ctx.catRz = useDialogResize('player-cat');
watch(ctx.catDlgFull, (v) => (v ? ctx.catRz.clear() : ctx.catRz.apply()))
watch(ctx.catDialogVisible, (v) => {
  if (!v) return
  void ctx.loadMenuCategories()
  nextTick(() => ctx.catRz.attach(ctx.catDlgEl.value ?? null))
})
ctx.menuGroups = ref<GroupVO[]>([]);
ctx.moveDlg = reactive({ visible: false, target: null as number | null, picked: false, loading: false });
ctx.moveExpandedIds = ref<Set<number>>(new Set());
ctx.moveCurrentId = computed<number | null>(() => ctx.taskMeta.value?.groupId ?? null);
ctx.moveTreeRows = computed(() => {
  const byParent = new Map<number | null, GroupVO[]>()
  for (const g of ctx.menuGroups.value) {
    const key = g.parentId ?? null
    const arr = byParent.get(key)
    if (arr) arr.push(g)
    else byParent.set(key, [g])
  }
  for (const arr of byParent.values()) arr.sort((a, b) => (a.boardOrder ?? -1) - (b.boardOrder ?? -1) || b.id - a.id)
  const rows: { g: GroupVO; depth: number }[] = []
  const walk = (parent: number | null, depth: number) => {
    for (const g of byParent.get(parent) ?? []) {
      rows.push({ g, depth })
      if (ctx.moveExpandedIds.value.has(g.id)) walk(g.id, depth + 1)
    }
  }
  walk(null, 0)
  return rows
});
ctx.subGroupCountOf = (groupId: number) => ctx.menuGroups.value.filter((g: GroupVO) => g.parentId === groupId).length;
}

export function init12(ctx: PlayerCtx) {
ctx.playerMenuItems = computed<ContextMenuItem[]>(() => {
  const t = ctx.taskMeta.value
  const archived = !!t?.archived
  const catId = t?.categoryId ?? null
  const items: ContextMenuItem[] = [
    {
      key: 'archive',
      label: archived ? tr('player.069c982d') : tr('player.22dd67a7'),
      icon: Box,
      disabled: !t,
      action: () => ctx.onMenuArchive(),
    },
    {
      key: 'category',
      label: tr('player.4cde1cf8'),
      icon: PriceTag,
      disabled: !t,
      children: [
        { key: 'cat-none', label: tr('player.abcaf30a'), checked: catId == null, action: () => ctx.onMenuSetCategory(null) },
        ...ctx.menuCategories.value.map((c: CategoryVO) => ({
          key: `cat-${c.id}`,
          label: c.name,
          checked: catId === c.id,
          action: () => ctx.onMenuSetCategory(c.id),
        })),
        { key: 'cat-new', label: tr('player.ef31b5b6'), icon: FolderAdd, divider: true, action: () => ctx.onMenuNewCategory() },
      ],
    },
    {
      key: 'cat-manage',
      label: tr('player.46a64074'),
      icon: CollectionTag,
      action: () => (ctx.catDialogVisible.value = true),
    },
  ]
  if (!ctx.playerFromSubscription.value) {
    items.push({
      key: 'move',
      label: tr('player.0ad2d399'),
      icon: Position,
      disabled: !t,
      action: () => ctx.openMoveDialog(),
    })
  }
  items.push(
    {
      key: 'notes',
      label: tr('player.9dfd4f45'),
      icon: Document,
      divider: true,
      action: () => ctx.router.push(withBack('/notes', ctx.route.fullPath)),
    },
    {
      key: 'vocab',
      label: tr('player.0f18a028'),
      icon: Collection,
      action: () => ctx.router.push(withBack('/vocab', ctx.route.fullPath)),
    },
  )
  return items
});
}

export function init13(ctx: PlayerCtx) {
ctx.lastPointerType = 'mouse';
ctx.uninstallScopedSelectAll = null;
onMounted(() => {
  window.addEventListener('keydown', ctx.onKeydown)
  window.addEventListener('resize', ctx.clampLayoutToViewport)
  window.addEventListener('resize', ctx.closePlayerMenu)
  window.addEventListener('pointerdown', ctx.onPlayerPointerDown, true)
  window.addEventListener('scroll', ctx.onPlayerMenuScroll, true)
  window.addEventListener('contextmenu', ctx.onPlayerCtxGlobalClose, true)
  ctx.measureSumHead()
  document.addEventListener('visibilitychange', ctx.onVisChange)
  document.addEventListener('fullscreenchange', ctx.onPageFsChange) // 整页全屏状态同步 html.v2n-page-fs（#99 起整页全屏按钮移至悬浮球菜单）
  ctx.uninstallScopedSelectAll = installScopedSelectAll() // Ctrl+A 按光标所在内容板块局部全选（2026-11-28）
})
onBeforeUnmount(() => {
  window.removeEventListener('keydown', ctx.onKeydown)
  window.removeEventListener('resize', ctx.clampLayoutToViewport)
  window.removeEventListener('resize', ctx.closePlayerMenu)
  window.removeEventListener('pointerdown', ctx.onPlayerPointerDown, true)
  window.removeEventListener('scroll', ctx.onPlayerMenuScroll, true)
  window.removeEventListener('contextmenu', ctx.onPlayerCtxGlobalClose, true)
  ctx.sumRo?.disconnect()
  ctx.sumRo = null
  document.removeEventListener('visibilitychange', ctx.onVisChange)
  document.removeEventListener('fullscreenchange', ctx.onPageFsChange)
  document.documentElement.classList.remove('v2n-page-fs')
  ctx.uninstallScopedSelectAll?.()
  ctx.clearRepeatPause()
  ctx.stopRegenWatch()
  ctx.stopI18nPoll()
  unregisterChatContext(ctx.noteCtxProvider)
  unregisterChatSeek(ctx.noteSeekHandler)
  chatHostEl.value = null
  document.body.classList.remove('v2n-ai-ball-hide') // #19 卸载兜底（watch 不会在卸载后再触发）
})
}

export function init14(ctx: PlayerCtx) {
ctx.noteCtxProvider = (): ChatPageContext | null => {
  const n = ctx.note.value
  if (!n) return null
  const cues = n.cues ?? []
  const summary = (n.summaryMd || '').slice(0, 8000)
  // 文稿字符预算=上下文档位（后端 ChatConfig 按豁免档下发，chatCtxBudget）扣掉总结等字段开销；
  // 2026-11-18 #3 文稿全量注入：≤1.5h 视频全文进上下文，不再 12k 头部截断。后端仍按档位封顶兜底。
  const cap = Math.max(8000, chatCtxBudget.value - summary.length - 1200)
  const lines = cues.map((c: Cue) => `[${fmtChatTs(c.s)}] ${c.t ?? ''}`)
  const fullLen = lines.reduce((a: number, l: string) => a + l.length + 1, 0)
  let transcript: string
  if (fullLen <= cap) {
    transcript = lines.join('\n')
  } else {
    // 3h 级长视频物理装不下（988409≈30 万字符）：头 70% + 尾 30%（尾部兜住收尾结论），中间省略并标注范围
    const headCap = Math.floor(cap * 0.7)
    const tailCap = cap - headCap
    const head: string[] = []
    let used = 0
    let hi = 0
    for (; hi < lines.length; hi++) {
      if (used + lines[hi].length > headCap) break
      used += lines[hi].length + 1
      head.push(lines[hi])
    }
    const tail: string[] = []
    let usedT = 0
    let lo = lines.length
    for (; lo > hi; lo--) {
      const l = lines[lo - 1]
      if (usedT + l.length > tailCap) break
      usedT += l.length + 1
      tail.unshift(l)
    }
    const mid = hi < lo ? tr('player.da93d5eb', [hi + 1, lo, lines.length]) : ''
    transcript = [...head, mid, ...tail].filter(Boolean).join('\n')
  }
  return {
    page: 'note',
    data: {
      taskId: ctx.taskId,
      title: n.title,
      durationSec: n.duration,
      cuesTotal: cues.length,
      summary,
      transcript,
    },
  }
};
ctx.noteSeekHandler = (t: number) => ctx.videoPane.value?.seekTo(t, true);
onMounted(() => {
  registerChatContext(ctx.noteCtxProvider)
  registerChatSeek(ctx.noteSeekHandler)
})
}

export function init15(ctx: PlayerCtx) {
watch(ctx.paneFullscreen, (fs) => {
  chatHostEl.value = fs ? (ctx.videoPane.value?.paneEl ?? null) : null
})
watch([ctx.paneExpanded, () => ctx.wideMode.value, () => ctx.videoFull.value], ([exp, wide, vfull]) => {
  document.body.classList.toggle('v2n-ai-ball-hide', !!(exp || wide || vfull))
})
}

/** 随记/总结 Markdown 功能区（面板右上角图标）：模式循环、目录、工具栏与总结编辑完成动作。 */
export function init16(ctx: PlayerCtx) {
  const modes: Array<'live' | 'source' | 'read'> = ['live', 'source', 'read']
  ctx.quickMode = ctx.quickNote.mode
  ctx.quickOutlineOpen = ctx.quickNote.outlineOpen
  ctx.quickToolsOpen = ctx.quickNote.toolsOpen
  ctx.quickHasContent = ctx.quickNote.hasContent
  ctx.quickOutlineHeadings = ctx.quickNote.outline
  ctx.quickNoteApi = ref<{ revealHeading: (index: number) => void; toggleExpanded: () => void; toggleFullscreen: () => void; expanded: boolean } | null>(null)
  ctx.setQuickNoteApi = (el: { revealHeading: (index: number) => void; toggleExpanded: () => void; toggleFullscreen: () => void; expanded: boolean } | null) => {
    ctx.quickNoteApi.value = el
  }
  ctx.quickCycleMode = () => ctx.quickNote.cycleMode()
  ctx.quickToggleTools = () => {
    ctx.quickNote.toolsOpen.value = !ctx.quickNote.toolsOpen.value
  }
  ctx.onQuickOutlineSelect = (index: number) => {
    ctx.quickNoteApi.value?.revealHeading?.(index)
  }
  ctx.sumEditMode = ref<'live' | 'source' | 'read'>('live')
  ctx.sumOutlineOpen = ref(false)
  ctx.sumToolsOpen = ref(false)
  ctx.sumEditOutline = ref<OutlineHeading[]>([])
  ctx.onSumEditOutline = (list: OutlineHeading[]) => {
    ctx.sumEditOutline.value = list
  }
  ctx.sumEditApi = ref<{ finish: () => Promise<void>; revealHeading: (index: number) => void } | null>(null)
  ctx.setSumEditApi = (el: { finish: () => Promise<void>; revealHeading: (index: number) => void } | null) => {
    ctx.sumEditApi.value = el
  }
  ctx.cycleSumEditMode = () => {
    const idx = modes.indexOf(ctx.sumEditMode.value)
    ctx.sumEditMode.value = modes[(idx + 1) % modes.length]
    if (ctx.sumEditMode.value === 'read') ctx.sumToolsOpen.value = false
  }
  ctx.toggleSumTools = () => {
    ctx.sumToolsOpen.value = !ctx.sumToolsOpen.value
  }
  ctx.sumReaderApi = ref<{ revealHeading: (index: number) => void } | null>(null)
  ctx.setSumReaderApi = (el: { revealHeading: (index: number) => void } | null) => {
    ctx.sumReaderApi.value = el
  }
  ctx.sumReadOutlineOpen = ref(false)
  ctx.sumReadOutline = computed(() => parseOutline(ctx.sumDisplayMd.value || ''))
  ctx.sumReadHasOutline = computed(() => ctx.sumReadOutline.value.length > 0)
  ctx.sumOutlineHeadings = computed(() => (ctx.sumEditing.value ? ctx.sumEditOutline.value : ctx.sumReadOutline.value))
  ctx.onSumOutlineOpen = (open: boolean) => {
    if (ctx.sumEditing.value) ctx.sumOutlineOpen.value = open
    else ctx.sumReadOutlineOpen.value = open
  }
  ctx.onSumOutlineSelect = (index: number) => {
    const api = ctx.sumEditing.value ? ctx.sumEditApi.value : ctx.sumReaderApi.value
    api?.revealHeading?.(index)
  }
  ctx.onSumEditDone = async () => {
    const api = ctx.sumEditApi.value
    if (api?.finish) await api.finish()
    else ctx.finishSumEdit()
  }
}
