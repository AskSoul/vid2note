import { reactive, watch } from 'vue'
import { migrateLevelDisplay } from '@/utils/level'
import { normalizeUiLang, setLocale } from '@/i18n'

/**
 * 2026-12-14 设置页瘦身：**「卡片显示难度」总开关与「难度等级」合并为一个「难度显示」下拉**。
 * 旧开关默认关，直接把关态写进 levelDisplay='off'（与下拉里的「不展示」同一语义），
 * 并删掉本地旧键，避免以后初始化又被旧值压回不展示。
 * 跨设备一次性迁移放在 syncUiPrefsFromServer：旧服务端 show_level=0 / 缺省 → levelDisplay=off，
 * 写回合并结果 + `v2n_level_unified=1` 标记并删除旧 show_level 键；之后以 levelDisplay 为准，不再回压。
 */
const LEGACY_SHOW_LEVEL = localStorage.getItem('v2n_show_level')
const INITIAL_LEVEL_DISPLAY = localStorage.getItem('v2n_level_unified') === '1'
  ? migrateLevelDisplay(localStorage.getItem('v2n_level_display'))
  : LEGACY_SHOW_LEVEL === '1'
    ? migrateLevelDisplay(localStorage.getItem('v2n_level_display'))
    : 'off'
try {
  if (LEGACY_SHOW_LEVEL !== null) localStorage.removeItem('v2n_show_level')
  // 2026-12-26：工作台固定只显示普通任务，原两个工作台显示开关键清理（服务端旧键忽略，不再同步）
  localStorage.removeItem('v2n_show_subscribed_tasks')
  localStorage.removeItem('v2n_show_collection_tasks')
} catch {
  /* ignore */
}

/**
 * 工作台界面偏好（设置 → 常规 与 工作台读写同一份响应式状态）：
 * - showArchived / showGroups 沿用旧 localStorage key（v2n_show_archived / v2n_show_groups），老用户状态无缝迁移；
 * - compact=简洁模式：卡片操作按钮收进右键菜单，左键点卡片（标题链接除外）直接打开笔记/分组；
 * - localStorage 写入失败（隐私模式等）静默忽略，仅本次会话生效。
 */
export const uiPrefs = reactive({
  /** 系统语言（界面语言）：zh 中文 / en English，默认 zh；本地 + 账号级同步 */
  uiLang: normalizeUiLang(localStorage.getItem('v2n_ui_lang')),
  showArchived: localStorage.getItem('v2n_show_archived') === '1',
  showGroups: localStorage.getItem('v2n_show_groups') !== '0',
  compact: localStorage.getItem('v2n_compact_mode') === '1',
  /** 笔记卡右上角任务状态标签（未设置过时随界面模式默认：正常=开 / 简洁=关） */
  statusTag: (() => {
    const v = localStorage.getItem('v2n_status_tag')
    if (v === '1') return true
    if (v === '0') return false
    return localStorage.getItem('v2n_compact_mode') !== '1'
  })(),
  /** 解散分组前弹窗确认（笔记移出到上一层，不会删除笔记） */
  groupDisbandConfirm: localStorage.getItem('v2n_group_disband_confirm') !== '0',
  /** 删除分组前弹窗确认（分组内子分组与笔记一并永久删除，不可恢复） */
  groupDeleteConfirm: localStorage.getItem('v2n_group_delete_confirm') !== '0',
  /** 字幕显示说话人提示总开关（2026-11-04）：关=播放器文稿/文章/学习板块/笔记页全部隐藏说话人徽标（导出 PDF 有独立开关不受此控制） */
  speakerHints: localStorage.getItem('v2n_speaker_hints') !== '0',
  /** 字幕文字缩放（2026-11-15 设置→常规「文字大小」）：1=默认，作用于视频叠加字幕气泡（副行 0.85em 随主行联动） */
  textScaleSub: (() => {
    const v = parseFloat(localStorage.getItem('v2n_text_scale_sub') || '')
    return v >= 0.7 && v <= 1.6 ? v : 1
  })(),
  /** 总结正文文字缩放（同上，作用于总结页签正文） */
  textScaleSummary: (() => {
    const v = parseFloat(localStorage.getItem('v2n_text_scale_summary') || '')
    return v >= 0.7 && v <= 1.6 ? v : 1
  })(),
  /** 文稿字幕文字缩放（2026-11-15 用户需求）：字幕/文章模式行文本+学习模式句行（虚拟滚动行高同步缩放防截断） */
  textScaleTranscript: (() => {
    const v = parseFloat(localStorage.getItem('v2n_text_scale_transcript') || '')
    return v >= 0.7 && v <= 1.6 ? v : 1
  })(),
  /** 难度等级展示（2026-11-16 用户需求三态化）：off=不展示 / star=纯星级（只星无人话）/ plain=纯人话（默认）；
   *  作用面=素材库卡片徽标（筛选弹层/工作台徽标固定星+人话完整口径不受影响）；旧值 'cefr' 迁移为 'plain' */
  /** 难度显示（2026-12-14 合并旧「卡片显示难度」总开关）：off/star/plain/cefr 单一下拉 */
  levelDisplay: INITIAL_LEVEL_DISPLAY,
  /** 内部派生布尔（不落盘、不单独渲染）：消费方仍用 `uiPrefs.showLevel` 判断难度体系是否开启 */
  showLevel: INITIAL_LEVEL_DISPLAY !== 'off',
  /** 内部迁移标记（不渲染）：难度双开关已合并；用于服务端一次性迁移，防止旧 show_level=0 反复覆盖 */
  levelUnified: localStorage.getItem('v2n_level_unified') === '1',
  /** 继续学习面板默认态（2026-11-16 用户需求）：false=收起（默认）/ true=展开；素材库页面内点击切换仅当次会话生效 */
  continueDefaultOpen: localStorage.getItem('v2n_continue_default_open') === '1',
  /** 记住手动调整的弹窗大小（#22② 2026-11-17，默认关）：关=拖边调整仅当次打开生效；开=按弹窗 id 记忆各自宽高（localStorage v2n_dlg_sz_<id>，由 useDialogResize 读写） */
  dialogResizeRemember: localStorage.getItem('v2n_dlg_remember') === '1',
  /** 拖动提示（2026-11-18 用户需求）：开=拖动卡片时显示提示条（拖动模式说明 + 分组落点文案）；关=不显示 */
  dragHint: localStorage.getItem('v2n_drag_hint') !== '0',
  /** 拖动建组弹窗命名（#54 2026-12-04，默认关）：关=松手即按自动名建组；开=弹命名面板（取消=不建组） */
  dragGroupPrompt: localStorage.getItem('v2n_drag_group_prompt') === '1',
  /** 显示 AI 助手（#52 2026-12-04，默认开）：关=悬浮球/面板全局不渲染（设备本地偏好） */
  aiAssistant: localStorage.getItem('v2n_ai_assistant') !== '0',
  /** 打开 AI 助手时暂停视频（#61 2026-12-04，默认开）：面板开=暂停、关=恢复（复用播放器暂停租约） */
  aiPauseVideo: localStorage.getItem('v2n_ai_pause_video') !== '0',
  /** 打开 AI 助手自动聚焦输入框（2026-12-15 用户需求，电脑/手机分开设置）：
   *  电脑端默认开（打开面板即可打字）；手机端默认关（避免一打开就弹软键盘）。
   *  两端独立、账号级同步；实际按面板形态取（窄屏=手机端口径）。 */
  aiFocusInputDesktop: localStorage.getItem('v2n_ai_focus_input_desktop') !== '0',
  aiFocusInputMobile: localStorage.getItem('v2n_ai_focus_input_mobile') === '1',
  /** AI 窗口展开/收起动效（2026-12-18 用户需求，默认开）：开=悬浮球→窗口动态展开/收起回悬浮球；关=直接显隐。账号级同步。 */
  aiPanelAnim: localStorage.getItem('v2n_ai_panel_anim') !== '0',
  /** AI 回复生成中继续发送消息的行为（2026-12-11 用户需求，默认 queue）：
   *  queue=排队，当前回复结束后按顺序逐条发送；guide=引导，立即中断当前回复（已生成内容保留）
   *  并把新消息作为下一轮发送，让模型按新指令继续/调整。账号级同步。 */
  aiStreamSendMode: (localStorage.getItem('v2n_ai_stream_send_mode') === 'guide' ? 'guide' : 'queue') as
    | 'queue'
    | 'guide',
  /** AI 操作确认方式（2026-12-20 用户需求：默认 confirm 变更前确认，下拉首项；2026-12-21 起输入框不再展示入口，
   *  改由输入框左侧「+」面板 → 权限 与设置→常规双向同步）：
   *  confirm=变更前确认 / auto=自主模式（低风险单任务整理直接执行）/ full=完全访问。账号级同步。 */
  aiPermMode: (() => {
    const v = localStorage.getItem('v2n_ai_perm_mode')
    return (v === 'confirm' || v === 'auto' || v === 'full' ? v : 'confirm') as 'confirm' | 'auto' | 'full'
  })(),
  /** 进入工作台时自动后台检查订阅动态（2026-12-11 用户需求，默认开）：
   *  开=每次进入工作台，后台检查一次已启用订阅是否有新视频（服务端 10 分钟冷却，
   *  不打断当前操作；有新内容时更新顶栏「订阅」角标）；关=只有进订阅页时才检查。
   *  账号级同步（与其它界面偏好一致，两端共用同一份设置）。 */
  autoCheckFollow: localStorage.getItem('v2n_auto_check_follow') !== '0',
  /** 显示订阅动态数量（2026-12-15 用户需求，默认开）：工作台顶栏「订阅」旁的未读数量角标；
   *  关=只隐藏数字，订阅页/动态检查/生成流程完全不变。账号级同步。 */
  showFollowBadge: localStorage.getItem('v2n_show_follow_badge') !== '0',
  /** 离开动态 / 合集后自动标记已查看（2026-12-27 用户需求，默认开）：
   *  真正进入「动态」tab 或某个合集详情页、列表加载成功后，离开时把本次看到的新视频批量标为已查看；
   *  关闭后红点保留，只能右键单条或空白处「清理全部红点」手动清。只在页内正常切换/跳转触发，
   *  关闭/刷新浏览器不触发。账号级同步。 */
  followAutoView: localStorage.getItem('v2n_follow_auto_view') !== '0',
  /** 分类下拉显示卡片数量（需求 2026-12-05，默认关）：开=每个分类后面显示 (N)，关=只显示分类名 */
  catCounts: localStorage.getItem('v2n_cat_counts') === '1',
  /** 订阅页显示合集里的视频（2026-12-26 用户需求，默认关）：
   *  关=订阅的合集已包含该视频时，订阅页动态/未读数排除它（避免重复）；
   *  开=已订阅博主发布的合集视频也显示在订阅页（前提是订阅了该博主）。 */
  showCollectionInFollow: localStorage.getItem('v2n_show_collection_in_follow') === '1',
  /** 图文视图显示分类标签（需求 2026-12-05-2，默认开）：开=封面右下角显示分类标签，关=不显示。
   *  与「显示难度」（showLevel，默认关）各自独立控制。 */
  showCatTag: localStorage.getItem('v2n_show_cat_tag') !== '0',
  /** 工作台视图（#13 2026-11-17）：card=卡片（默认）/ list=列表 / gallery=图文；简洁模式仅作用于卡片视图 */
  workbenchView: ((): 'card' | 'list' | 'gallery' => {
    const v = localStorage.getItem('v2n_workbench_view')
    return v === 'list' || v === 'gallery' ? v : 'card'
  })(),
  /** 显示筛选器（2026-12-08 用户需求，**默认关**）：工作台 / 订阅创作者页（工作台频道模式）/ 笔记页的筛选控件总闸。
   *  关（默认）=不渲染状态下拉、分类下拉、排序下拉、（难度·语言·可商用）筛选入口；
   *  三视图切换、分组/分类管理入口、搜索框、任务计数**保留**（搜索是独立能力，不算筛选）。
   *  语义=「纯渲染开关」：不改数据、不动分组/分类归属；关时会同步把筛选项回落默认值，
   *  避免「控件看不见、列表却还在被旧筛选过滤」的隐身状态。 */
  showFilters: localStorage.getItem('v2n_show_filters') === '1',
  /** 点击链接输入框自动粘贴剪贴板链接（2026-12-14 用户需求，**默认开**）：
   *  统一控制工作台「创建任务」链接输入框与订阅页顶部粘贴框——点击输入框时读取剪贴板并
   *  自动填入其中的链接（分享文本里的标题/推广语会被过滤）；关闭后点击只聚焦、不读剪贴板，
   *  手动粘贴（Ctrl+V / 长按粘贴）不受影响（仍会自动只保留链接）。账号级同步。 */
  autoPasteLink: localStorage.getItem('v2n_auto_paste_link') !== '0',
  /** 点击任务卡片标题打开原视频（2026-12-24 用户需求，**默认关**）：
   *  开=工作台卡片视图中，任务卡片标题渲染为链接，点击新标签打开原视频页面；
   *  关（默认）=标题为普通文本，不跳转（简洁模式下点标题等同点卡片，打开笔记）。
   *  账号级同步。 */
  cardTitleOpenSource: localStorage.getItem('v2n_card_title_open_source') === '1',
  /** 生成时选总结模板（2026-12-08 用户需求，**默认关**）：
   *  开=在「订阅→动态」和「创作者回填历史视频」点「生成」时先弹面板选总结模板；
   *  关=沿用工作台左侧当前选中的模板生成（没选过=标准总结）。批量生成时弹一次选择、对整批生效。
   *  为什么默认关：订阅/回填是「列表里批量挑」的场景，逐条弹窗会打断节奏；
   *  需要挑模板的用户自己开。 */
  followTemplatePick: localStorage.getItem('v2n_follow_tpl_pick') === '1',
  /** 卡片时间口径（2026-12-08 用户需求，**默认 published=创作者发布时间**；2026-12-11 拆分两组）：
   *  published=显示视频在平台的发布时间（更符合「这条内容多新」的直觉）；
   *  created=显示任务创建时间（=我什么时候把它抓进来的）。
   *  · cardTimeMode：**工作台**（普通模式）卡片时间；
   *  · cardTimeModeFollow：**订阅页 + 创作者视频页（频道模式）**卡片/视频条时间（两组独立）。
   *  publishedAt 缺失时（本地上传、部分站点不提供、老任务）**自动回退 createdAt**，
   *  不显示空白也不显示假时间。首次升级：follow 未设置时沿用旧 cardTimeMode（保持原行为），之后可独立改。 */
  cardTimeMode: (localStorage.getItem('v2n_card_time_mode') === 'created' ? 'created' : 'published') as
    | 'published'
    | 'created',
  cardTimeModeFollow: ((): 'published' | 'created' => {
    const v = localStorage.getItem('v2n_card_time_mode_follow')
    if (v === 'created' || v === 'published') return v
    // 新键未设置过 → 继承旧单键值，避免升级后订阅/频道页显示口径突变
    return localStorage.getItem('v2n_card_time_mode') === 'created' ? 'created' : 'published'
  })(),
  /** 手机连接弹窗 Tailscale 远程手动地址（#99 2026-12-26）：服务端 uiPrefs 单一数据源（key
   *  v2n_mobile_tailscale_url），不写 localStorage 副本；仅启动同步/显式保存时更新。 */
  mobileTailscaleUrl: '',
})

/** 说话人提示有效状态：直接按设置开关（开源单用户版无买家角色）。
 *  所有说话人显示出口（文稿/文章/全屏板块/笔记页/导出）统一走此函数单点收口 */
export function speakerHintsOn(): boolean {
  return uiPrefs.speakerHints
}

const PERSIST: [keyof typeof uiPrefs, string][] = [
  ['showArchived', 'v2n_show_archived'],
  ['showGroups', 'v2n_show_groups'],
  ['compact', 'v2n_compact_mode'],
  ['statusTag', 'v2n_status_tag'],
  ['groupDisbandConfirm', 'v2n_group_disband_confirm'],
  ['groupDeleteConfirm', 'v2n_group_delete_confirm'],
  ['speakerHints', 'v2n_speaker_hints'],
  ['textScaleSub', 'v2n_text_scale_sub'],
  ['textScaleSummary', 'v2n_text_scale_summary'],
  ['textScaleTranscript', 'v2n_text_scale_transcript'],
  ['levelDisplay', 'v2n_level_display'],
  // 合并迁移标记（内部键）：新设备/旧数据同步时做一次性合并，不渲染设置行
  ['levelUnified', 'v2n_level_unified'],
  ['continueDefaultOpen', 'v2n_continue_default_open'],
  ['dialogResizeRemember', 'v2n_dlg_remember'],
  ['dragHint', 'v2n_drag_hint'],
  ['dragGroupPrompt', 'v2n_drag_group_prompt'],
  ['aiAssistant', 'v2n_ai_assistant'],
  ['aiPauseVideo', 'v2n_ai_pause_video'],
  ['aiFocusInputDesktop', 'v2n_ai_focus_input_desktop'],
  ['aiFocusInputMobile', 'v2n_ai_focus_input_mobile'],
  ['aiPanelAnim', 'v2n_ai_panel_anim'],
  ['aiStreamSendMode', 'v2n_ai_stream_send_mode'],
  ['aiPermMode', 'v2n_ai_perm_mode'],
  ['autoCheckFollow', 'v2n_auto_check_follow'],
  ['showFollowBadge', 'v2n_show_follow_badge'],
  ['followAutoView', 'v2n_follow_auto_view'],
  ['catCounts', 'v2n_cat_counts'],
  ['showCollectionInFollow', 'v2n_show_collection_in_follow'],
  ['showCatTag', 'v2n_show_cat_tag'],
  ['workbenchView', 'v2n_workbench_view'],
  ['showFilters', 'v2n_show_filters'],
  ['autoPasteLink', 'v2n_auto_paste_link'],
  ['cardTitleOpenSource', 'v2n_card_title_open_source'],
  ['followTemplatePick', 'v2n_follow_tpl_pick'],
  ['cardTimeMode', 'v2n_card_time_mode'],
  ['cardTimeModeFollow', 'v2n_card_time_mode_follow'],
  ['uiLang', 'v2n_ui_lang'],
]
/* ---------- 界面偏好账号级同步（2026-12-06）：手机端与电脑端共用同一份设置 ----------
 * 时序很关键（踩过的坑都在这里）：
 *   ① 启动时先**拉取服务端**再允许上报 —— 否则本地默认值会在用户没操作时把服务端覆盖掉；
 *   ② 拉取成功后把服务端值写回 uiPrefs（同时落 localStorage，刷新也生效）；
 *   ③ 之后用户每次改动 → 写 localStorage（立即生效）+ **防抖上报**服务端
 *      （设置页连点开关不会刷屏请求）；
 *   ④ 拉取失败（离线/未登录）→ 静默跳过，纯本地行为，和以前一样。
 * 只同步 PERSIST 白名单里的键；AI 悬浮球位置、播放进度、AI 会话等设备/会话专属状态不在此列。 */
let syncReady = false
const pendingPush: Record<string, string | null> = {}
let pushTimer: number | undefined

function flushPush() {
  pushTimer = undefined
  if (!syncReady) return
  const body = { ...pendingPush }
  for (const k of Object.keys(pendingPush)) delete pendingPush[k]
  if (!Object.keys(body).length) return
  // 动态 import 避免 store ↔ api 的循环依赖（api/http 会 import 本 store 的鉴权状态）
  void import('@/api/settings')
    .then(({ saveUiPrefs }) => saveUiPrefs(body))
    .catch(() => {
      /* 上报失败不影响本地使用；下次改动会再次带上新值 */
    })
}

/** 供其它 store（如 theme）复用同一套防抖上报通道 */
export function pushUiPref(key: string, value: string | null) {
  queuePush(key, value)
}

function queuePush(key: string, value: string | null) {
  if (!syncReady) return
  pendingPush[key] = value
  if (pushTimer) window.clearTimeout(pushTimer)
  pushTimer = window.setTimeout(flushPush, 800)
}

/** 启动同步：拉服务端并覆盖本地。返回是否成功（失败则保持纯本地）。 */
export async function syncUiPrefsFromServer(): Promise<boolean> {
  try {
    const { getUiPrefs, saveUiPrefs } = await import('@/api/settings')
    const remote = await getUiPrefs()
    if (remote && typeof remote === 'object') {
      for (const [k, storeKey] of PERSIST) {
        const key = storeKey
        if (!(key in remote)) continue
        const val = remote[key]
        // 布尔还原：服务端统一存 '1'/'0'
        const cur = uiPrefs[k]
        if (typeof cur === 'boolean') {
          ;(uiPrefs as unknown as Record<string, unknown>)[k] = val === '1'
        } else if (typeof cur === 'number') {
          const n = parseFloat(val)
          if (!Number.isNaN(n)) (uiPrefs as unknown as Record<string, unknown>)[k] = n
        } else {
          ;(uiPrefs as unknown as Record<string, unknown>)[k] = val
        }
      }
    }
    // 2026-12-14 难度双开关合并的一次性跨设备迁移：
    // 旧数据没有 v2n_level_unified 标记 → 按旧 show_level（'1' 才视为开启）决定难度是否展示；
    // 合并结果写回服务端并删除旧键，之后以 level_display 为唯一口径，不再被旧值压回。
    if (remote && typeof remote === 'object' && remote['v2n_level_unified'] !== '1') {
      const remoteShow = remote['v2n_show_level']
      if (remoteShow !== '1') uiPrefs.levelDisplay = 'off'
      uiPrefs.levelUnified = true
      try {
        await saveUiPrefs({
          v2n_level_display: uiPrefs.levelDisplay,
          v2n_level_unified: '1',
          v2n_show_level: null,
        })
      } catch {
        /* 写回失败：下次登录再迁移（标记未落库） */
      }
    } else if (remote && typeof remote === 'object' && remote['v2n_show_level'] === '0') {
      // 标记已存在但旧键还有残留：只清旧键，不覆盖用户后来选的展示口径
      try {
        await saveUiPrefs({ v2n_show_level: null })
      } catch {
        /* ignore */
      }
    }
    // 主题单独处理：v2n-theme 归 theme store（不在 PERSIST 里），
    // 这里直接写 localStorage + 更新 html.dark，避免为了一个键去跨 store 调用
    const themeMode = remote?.['v2n-theme']
    if (themeMode === 'light' || themeMode === 'dark' || themeMode === 'system') {
      try {
        localStorage.setItem('v2n-theme', themeMode)
        document.documentElement.classList.toggle('dark',
          themeMode === 'dark' || (themeMode === 'system' &&
            window.matchMedia('(prefers-color-scheme: dark)').matches))
      } catch {
        /* ignore */
      }
    }
    syncReady = true
    return true
  } catch {
    // 未登录/离线：保持纯本地（不置 syncReady，避免把默认值推到服务端）
    return false
  }
}

/** 保存/清除 Tailscale 手动地址（#99）：写服务端 uiPrefs（null=删除恢复未配置），成功后更新 store */
export async function saveMobileTailscaleUrl(url: string | null): Promise<void> {
  const { saveUiPrefs } = await import('@/api/settings')
  await saveUiPrefs({ v2n_mobile_tailscale_url: url })
  uiPrefs.mobileTailscaleUrl = url || ''
}

/** 从服务端 uiPrefs 拉取 Tailscale 手动地址（#99）：服务端为单一数据源，不落 localStorage 副本 */
export async function loadMobileTailscaleUrl(): Promise<void> {
  try {
    const { getUiPrefs } = await import('@/api/settings')
    const all = await getUiPrefs()
    const v = all?.['v2n_mobile_tailscale_url']
    uiPrefs.mobileTailscaleUrl = typeof v === 'string' ? v : ''
  } catch {
    /* 拉取失败保持当前值（后端不可达时仍可用局域网） */
  }
}

// 系统语言单一来源：uiLang 变化即同步 vue-i18n locale / Element Plus locale / <html lang>（非法值归一 zh）
watch(
  () => uiPrefs.uiLang,
  (v) => {
    const lang = normalizeUiLang(v)
    if (lang !== v) uiPrefs.uiLang = lang
    setLocale(lang)
  },
  { immediate: true },
)

for (const [k, key] of PERSIST) {
  watch(
    () => uiPrefs[k],
    (v) => {
      const str = typeof v === 'boolean' ? (v ? '1' : '0') : String(v)
      try {
        localStorage.setItem(key, str)
      } catch {
        /* ignore */
      }
      queuePush(key, str)
    },
  )
}

// 难度显示单一来源：levelDisplay 决定 showLevel（消费方仍读 showLevel，无需全站替换）
watch(
  () => uiPrefs.levelDisplay,
  (v) => {
    uiPrefs.showLevel = v !== 'off'
  },
  { immediate: true },
)

// 切换界面模式时带出状态标签的对应默认值：正常=开 / 简洁=关（之后仍可手动改）
watch(
  () => uiPrefs.compact,
  (v) => {
    uiPrefs.statusTag = !v
  },
)
