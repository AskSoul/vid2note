<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, provide, reactive, ref, watch } from 'vue'; import { t as tr } from '@/i18n'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import { ArrowDown, Delete, Edit, Monitor, Moon, Plus, RefreshLeft, Sunny } from '@element-plus/icons-vue'
import BrandLogo from '@/components/BrandLogo.vue'
import SettingsGuidePane from '@/components/settings/SettingsGuidePane.vue'
import ProvidersPane from '@/components/settings/ProvidersPane.vue'
import DevicePairCard from '@/components/settings/DevicePairCard.vue'; import UiLanguageOption from '@/components/settings/UiLanguageOption.vue'
import LanguageSettingsPanel from '@/components/settings/LanguageSettingsPanel.vue'
import { listTasks } from '@/api/tasks'
import { listFollowSubs } from '@/api/follow'
import { updateMe } from '@/api/profile'
import { getSettings, saveSettings } from '@/api/settings'
import { reorderProviders } from '@/api/providers'
import { PANEL_LABELS, SLOT_LABELS, isFactoryDefault, loadDefaultSlots } from '@/stores/playerLayout'
import { createTemplate, deleteTemplate, listTemplates, reorderTemplates, updateTemplate } from '@/api/templates'
import { useAuthStore } from '@/stores/auth'
import { useThemeStore, type ThemeMode } from '@/stores/theme'
import { uiPrefs } from '@/stores/uiPrefs'
import { dlPrefs, DOWNLOAD_KINDS } from '@/stores/dlPrefs'
import { bindingLabel, bindingOf } from '@/stores/shortcuts'
import type { SummaryTemplateVO } from '@/api/types'
import { backLabelOf, readBack } from '@/utils/nav'
import { useProviderSettings, PROVIDER_SETTINGS_KEY } from '@/composables/useProviderSettings'
import { useRolePicker, ROLE_PICKER_KEY } from '@/composables/useRolePicker'
import { useTaskPrefs, TASK_PREFS_KEY } from '@/composables/useTaskPrefs'
import { useAiProfileSettings, AI_PROFILE_SETTINGS_KEY } from '@/composables/useAiProfileSettings'
import { useCardDrag, CARD_DRAG_KEY } from '@/composables/useCardDrag'
import { useCookieSettings } from '@/composables/useCookieSettings'
import { useShortcutSettings } from '@/composables/useShortcutSettings'
import { useLearnSettings } from '@/composables/useLearnSettings'
/* ---------- 快捷键设置（useShortcutSettings） ---------- */
const { shortcutGroups, recordingKeyId, isCustomBinding, startKeyRecord, onResetAllKeys } = useShortcutSettings()
const router = useRouter()
const route = useRoute()
const auth = useAuthStore()
const theme = useThemeStore()
/** 2026-12-08「从哪进回哪」：有 ?back= 就回来源页（如频道页），否则回工作台/素材库。
 *  注意：本页 watch(activeTab) 用 router.replace({ query: { ...route.query, tab } }) 已保留 back。 */
const backTo = readBack(route.query)
function goBack() {
  router.push(backTo || '/workbench')
}
/** 文字大小重置（设置→常规「文字大小」）：字幕/总结缩放恢复 100%（uiPrefs watch 自动落 localStorage，播放器即时生效） */
function resetTextScale() {
  uiPrefs.textScaleSub = 1
  uiPrefs.textScaleTranscript = 1
  uiPrefs.textScaleSummary = 1
}
/** 主题模式（系统/浅色/深色）：与播放器的主题按钮读写同一 pinia store，两处即时互相同步 */
const themeModes: { value: ThemeMode; label: string }[] = [
  { value: 'system', get label() { return tr('settings.b7b5ca6c') } },
  { value: 'light', get label() { return tr('settings.ff10c0cf') } },
  { value: 'dark', get label() { return tr('settings.0b9fb40d') } },
]
/** 主题选择框前缀图标跟随当前模式（Monitor=跟随系统 / Sunny=白天 / Moon=黑夜） */
const themeIcon = computed(() => (theme.mode === 'light' ? Sunny : theme.mode === 'dark' ? Moon : Monitor))
/** 页签：开源单用户版（2026-12-15）已删批量报价/账号安全/管理后台入口 */
const STAFF_TABS = ['general', 'providers', 'template', 'keys', 'learn', 'download', 'cookie', 'guide']
const tabNames = computed(() => STAFF_TABS)
// 旧链接兼容：?tab=dict → 学习模式；?tab=llm / ?tab=asr → 统一供应商设置
const _qtab = (route.query.tab as string)
const qtabRaw = _qtab === 'dict' ? 'learn' : (_qtab === 'llm' || _qtab === 'asr') ? 'providers' : _qtab
const qtab = tabNames.value.includes(qtabRaw) ? qtabRaw : 'general'
// 默认打开「常规」板块（URL 无 tab 参数时）
const activeTab = ref(qtab)
watch(activeTab, (t) => router.replace({ query: { ...route.query, tab: t } }))
// 2026-12-21：外部同页跳转（如 AI 模型面板「管理模型」push /settings?tab=providers）时同步切页签
watch(() => route.query.tab as string | undefined, (t) => {
  const raw = t === 'dict' ? 'learn' : (t === 'llm' || t === 'asr') ? 'providers' : t
  if (raw && tabNames.value.includes(raw) && raw !== activeTab.value) activeTab.value = raw
})

/** 字幕 PDF 样式滑条恢复默认值（14/12/10，与 ExportPdfDialog 出厂默认一致） */
function resetPdfStyle() {
  dlPrefs.pdfMainSize = 14
  dlPrefs.pdfSubSize = 12
  dlPrefs.pdfLineGap = 10
}

/* ---------------- 供应商设置（2026-12-25 从 Settings.vue 拆出；状态由 composables 提供） ---------------- */
const providerSettings = useProviderSettings()
provide(PROVIDER_SETTINGS_KEY, providerSettings)
const { providers, roles, modelById, loadProviders, clearModelSelection } = providerSettings
const rolePicker = useRolePicker({ providers, roles, modelById, loadProviders, clearModelSelection })
provide(ROLE_PICKER_KEY, rolePicker)
const taskPrefs = useTaskPrefs()
provide(TASK_PREFS_KEY, taskPrefs)
const { pref, savePrefs, applyLoadedPrefs } = taskPrefs
const aiProfile = useAiProfileSettings()
provide(AI_PROFILE_SETTINGS_KEY, aiProfile)
const { applyLoadedProfile, loadMemories } = aiProfile

/** 订阅回填条数（#47，默认 10；常规页签用，AI 资料草稿在 useAiProfileSettings） */
const settings = reactive<{ followBackfill: number }>({ followBackfill: 10 })

/* ---------- 修改默认布局（2026-12-05-9/-10/-17）：进入播放器页内编辑默认版式 ---------- */
/** 当前默认版式摘要（设置行描述用）与「是否已自定义」。
 *  2026-12-05-17：改成「现读 + 路由回到本页时刷新」——从播放器编辑保存后返回，
 *  摘要与「已自定义」标记要立即反映最新值（computed 里 loadDefaultSlots() 无响应式依赖，
 *  只会在依赖变化时重算，故用 route.path 作为刷新触发器）。 */
const layoutIsFactory = computed(() => isFactoryDefault())
const layoutSummary = computed(() => {
  void route.path // 路由回到设置页时触发重算
  const d = loadDefaultSlots()
  return `${SLOT_LABELS.top}=${PANEL_LABELS[d.top]} · ${SLOT_LABELS.bottom}=${PANEL_LABELS[d.bottom]} · ${SLOT_LABELS.right}=${PANEL_LABELS[d.right]}`
})

/** 2026-12-05-10/-12 用户口径：「点击后进入视频播放器页面设置默认布局」+「用最新在工作台创建的任务」。
 *  取最近创建的一个任务（不限状态——刚建的也能当画布看布局），带 layoutEdit=1 与 from=settings 跳过去；
 *  from=settings 让播放器的返回按钮回到「设置」而不是工作台（从哪进就从哪出）。 */
async function goEditLayout() {
  try {
    // page=1 按 createdAt desc，取第一条即「最新创建的任务」
    const p = await listTasks({ page: 1, size: 1 } as never)
    const t = (p as unknown as { records?: { id: number }[] }).records?.[0]
    if (!t) {
      ElMessage.warning(tr('settings.6d428be6'))
      return
    }
    // 2026-12-08：back 指向本页（保留 back 与所在页签），播放器返回时原样回设置
    router.push({
      path: `/player/${t.id}`,
      query: { layoutEdit: '1', from: 'settings', back: route.fullPath },
    })
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : tr('settings.23d1ce7d'))
  }
}

/** 订阅回填条数（#47，默认 10）：改动即保存（同其他常规偏好） */
async function saveFollowBackfill(v: number) {
  try {
    await saveSettings({ followBackfill: v })
    settings.followBackfill = v
    ElMessage.success(tr('settings.8c50e024'))
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : tr('settings.00337186'))
  }
}

/** 本地媒体库目录（上传对话框「本地媒体库」页签可见范围；一行一个 Windows 路径，须位于已挂载盘内） */
const mediaRootsText = ref('')
const mediaRootsSaving = ref(false)

async function saveMediaRoots() {
  mediaRootsSaving.value = true
  try {
    await saveSettings({ localMediaRoots: mediaRootsText.value })
    ElMessage.success(tr('settings.8c1699c3'))
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : tr('settings.00337186'))
  } finally {
    mediaRootsSaving.value = false
  }
}

/* ---------------- Cookie管理（useCookieSettings） ---------------- */
const {
  cookieCards,
  checkingId,
  CK_TIPS,
  loadCookieCards,
  ckState,
  ckStateLabel,
  fmtDateTime,
  fmtDay,
  importVisible,
  importCard,
  importText,
  importExpires,
  importNote,
  openImport,
  confirmImport,
  qrVisible,
  qrCard,
  qrImg,
  qrStateText,
  qrOk,
  openQr,
  doCheck,
  removeCookie,
  metaVisible,
  metaCard,
  metaExpires,
  metaNote,
  openMeta,
  confirmMeta,
} = useCookieSettings()

/* ---------------- 学习模式 / 词典库 / 查词（useLearnSettings） ---------------- */
const {
  learn, saveLearn, dicts, dictsLoading, dictUploading, builtinDict, llmDict, loadDicts,
  onDownloadBuiltin, onGenerateLlmDict, onUploadDict, onDictEnabled, onDictDefault, onDictDelete,
  dict, saveDictProvider, saveYoudaoDict, clearYoudaoDict, saveBaiduDict, clearBaiduDict,
  dictTesting, dictTestResult, testDict, applyLoadedLearn,
} = useLearnSettings({ reloadAll: load })

/** 语言面板保存（#105）：第一/第二语言（组件内已处理碰撞互换）或默认视频语言开关 */
function onLearnPatch(p: { nativeLang?: 'zh' | 'en' | 'ja' | 'ko'; secondLang?: 'zh' | 'en' | 'ja' | 'ko'; summaryVideoLanguageDefault?: boolean; translationAutoSync?: boolean }) {
  Object.assign(learn, p)
  void saveLearn()
}

/* ---------------- 本地用户（2026-12-15 开源单用户版）：只保留用户名编辑 ---------------- */
const profile = reactive({ nickname: '' })

async function saveNickname() {
  const name = profile.nickname.trim()
  if (!name) {
    ElMessage.error(tr('settings.464abb3e'))
    return
  }
  try {
    const u = await updateMe(name)
    auth.setUser(u)
    profile.nickname = u.nickname || name
    ElMessage.success(tr('settings.939b4221'))
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : tr('settings.5d2fe145'))
  }
}

/* ---------------- 总结模板：自定义模板 CRUD（内置标准总结/灵活总结） ---------------- */
const templates = ref<SummaryTemplateVO[]>([])
// 内置模板（标准总结 id=0 / 灵活总结 id=-1；2026-12-25 下线内容总结 -2）：结构文案可修改（覆盖存服务端），名称固定不可删除
const builtinTpls = ref<SummaryTemplateVO[]>([])
const tplDialogVisible = ref(false)
const tplSaving = ref(false)
const tplEditing = ref<SummaryTemplateVO | null>(null) // null=新建，否则为编辑目标
const tplForm = reactive({ name: '', content: '' })

const TPL_PLACEHOLDER = computed(() => tr('settings.ae29d214'))

const TPL_COLORS = ['#409eff', '#f56c6c', '#e6a23c', '#67c23a', '#7b5cff', '#14b8a6', '#f55036']
function tplAvatar(t: SummaryTemplateVO, i: number) {
  const color = TPL_COLORS[i % TPL_COLORS.length]
  return {
    style: { background: `${color}1A`, color, border: `1px solid ${color}40` },
    glyph: t.name.trim().charAt(0) || tr('settings.ceeb3087'),
  }
}

async function loadTemplates() {
  try {
    const list = await listTemplates(true)
    builtinTpls.value = list.filter((t) => t.builtin)
    templates.value = list.filter((t) => !t.builtin)
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : tr('settings.4f662331'))
  }
}

function openTplNew() {
  tplEditing.value = null
  tplForm.name = ''
  tplForm.content = ''
  tplDialogVisible.value = true
}

function openTplEdit(t: SummaryTemplateVO) {
  tplEditing.value = t
  tplForm.name = t.name
  tplForm.content = t.content
  tplDialogVisible.value = true
}

async function saveTpl() {
  const editing = tplEditing.value
  if (editing && !editing.builtin && !tplForm.name.trim()) {
    ElMessage.warning(tr('settings.75b24ba9'))
    return
  }
  if (!tplForm.content.trim()) {
    ElMessage.warning(tr('settings.6e35f980'))
    return
  }
  tplSaving.value = true
  try {
    if (editing) {
      // 内置模板：名称固定原样回传（服务端忽略），仅结构文案存覆盖
      await updateTemplate(editing.id, tplForm.name, tplForm.content)
      ElMessage.success(editing.builtin ? tr('settings.01e1dc5a') : tr('settings.279cff92'))
    } else {
      await createTemplate(tplForm.name, tplForm.content)
      ElMessage.success(tr('settings.8bd2b3bf'))
    }
    tplDialogVisible.value = false
    await loadTemplates()
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : tr('settings.00337186'))
  } finally {
    tplSaving.value = false
  }
}

/** 内置模板恢复默认：清除服务端的结构文案覆盖，还原内置文案 */
async function resetTpl(t: SummaryTemplateVO) {
  try {
    await ElMessageBox.confirm(
      tr('settings.1bffc901', [t.name]),
      tr('settings.4b8d39c7'),
      { type: 'warning', confirmButtonText: tr('settings.08ee5780'), cancelButtonText: tr('settings.0764d69a') },
    )
  } catch {
    return
  }
  try {
    await deleteTemplate(t.id)
    ElMessage.success(tr('settings.d35839c9'))
    await loadTemplates()
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : tr('settings.67483272'))
  }
}

async function removeTpl(t: SummaryTemplateVO) {
  try {
    await ElMessageBox.confirm(
      tr('settings.63b0d2c2', [t.name]),
      tr('settings.fb2dc334'),
      { type: 'warning', confirmButtonText: tr('settings.ac19f557'), cancelButtonText: tr('settings.0764d69a') },
    )
  } catch {
    return
  }
  try {
    await deleteTemplate(t.id)
    ElMessage.success(tr('settings.e16f9744'))
    await loadTemplates()
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : tr('settings.8ca302bb'))
  }
}

/* ---------------- 卡片拖拽排序（供应商卡片 / 总结模板卡片通用） ---------------- */
const { cardDrag, onGrabDown } = useCardDrag({
  lists: { prov: providers, tpl: templates },
  persist: async (kind, ids) => {
    if (kind === 'tpl') await reorderTemplates(ids)
    else await reorderProviders(null, ids)
  },
  onError: async (kind) => {
    if (kind === 'tpl') await loadTemplates()
    else await loadProviders()
  },
})
provide(CARD_DRAG_KEY, { cardDrag, onGrabDown })

async function load() {
  try {
    const s = await getSettings()
    applyLoadedPrefs(s)
    applyLoadedProfile(s)
    settings.followBackfill = s.followBackfill && s.followBackfill > 0 ? s.followBackfill : 10
    void loadMemories()
    mediaRootsText.value = s.localMediaRoots || 'D:\\Videos'
    await loadCookieCards()
    applyLoadedLearn(s)
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : tr('settings.76ed07c7'))
  }
}

/* ---------------- 使用指南（图文折叠面板） ---------------- */
/** 默认展开「配置大模型」：首次使用最关键的一步 */
/** 2026-12-14 设置页瘦身：常规「高级设置」/ 下载「导出默认值」/ 大模型「高级选项」三个折叠默认收起 */
const advOpen = ref(false)
const dlAdvOpen = ref(false)
/** 是否有订阅：控制「进入工作台自动检查订阅动态」显示（没有订阅时无意义） */
const hasSubs = ref(false)
async function loadFollowPresence() {
  try {
    const subs = await listFollowSubs()
    hasSubs.value = Array.isArray(subs) && subs.length > 0
  } catch {
    /* 拉取失败：保持隐藏（不影响其它设置） */
  }
}
onMounted(() => {
  profile.nickname = auth.user?.nickname || ''
  load()
  loadProviders()
  loadTemplates()
  loadDicts()
  void loadFollowPresence()
  bindTabsTouchDrag()
})

/** 手机端页签条触摸拖动兜底（2026-11-04 真机反馈：竖屏滑不动页签条）：overflow-x:auto 的
 *  nav-scroll 在部分 WebView 上触摸 pan 手势失效（touch 事件可达、无 preventDefault、
 *  JS scrollLeft 正常——浏览器就是不 pan，模拟器对照实验复现）。pointer 流手动驱动
 *  scrollLeft：浏览器手势生效的设备会派发 pointercancel（滚动接管）自然停用本兜底，
 *  失效设备由 pointermove 驱动；两端不双驱动。边界钳制=滚到头自然停 */
let tabsTouchCleanup: (() => void) | undefined
function bindTabsTouchDrag() {
  if (!matchMedia('(hover: none), (pointer: coarse)').matches) return
  const sc = document.querySelector('.el-tabs__nav-scroll') as HTMLElement | null
  if (!sc) return
  // touch 事件流（pointer 流会被浏览器手势判定干扰——实测首次 move 后即 pointercancel 掐断；
  // touch-action:pan-y 下浏览器不再接管水平手势，touchmove 全程可达、preventDefault 有效）
  let down: { x: number; y: number; sl: number; moved: boolean } | null = null
  const onStart = (e: TouchEvent) => {
    const t = e.touches[0]
    if (!t) return
    down = { x: t.clientX, y: t.clientY, sl: sc.scrollLeft, moved: false }
  }
  const onMove = (e: TouchEvent) => {
    if (!down) return
    const t = e.touches[0]
    if (!t) return
    const dx = t.clientX - down.x
    const dy = t.clientY - down.y
    // 方向判定要早、判定即接管：touch-action:pan-y 下浏览器等应用决定是否接管水平手势，
    // 首个 touchmove 若未 preventDefault，浏览器判定「不接管」后整段手势被吞（真机复现真因）——
    // 阈值 3px 且水平意图立即 preventDefault；纵向放手交浏览器滚页面
    if (!down.moved && Math.abs(dx) < 3) return
    if (!down.moved && Math.abs(dx) <= Math.abs(dy)) return // 纵向意图不接管（页面纵向滚动）
    down.moved = true
    sc.scrollLeft = Math.max(0, Math.min(sc.scrollWidth - sc.clientWidth, down.sl - dx))
    if (e.cancelable) e.preventDefault()
  }
  const onEnd = () => {
    if (!down) return
    // 拖动过的一拍吞掉紧随的 click（防拖完误触页签切换）
    if (down.moved) {
      const swallow = (ev: Event) => {
        ev.stopPropagation()
        ev.preventDefault()
      }
      sc.addEventListener('click', swallow, { capture: true, once: true })
      window.setTimeout(() => sc.removeEventListener('click', swallow, { capture: true }), 350)
    }
    down = null
  }
  sc.addEventListener('touchstart', onStart, { passive: true })
  sc.addEventListener('touchmove', onMove, { passive: false })
  sc.addEventListener('touchend', onEnd)
  sc.addEventListener('touchcancel', onEnd)
  tabsTouchCleanup = () => {
    sc.removeEventListener('touchstart', onStart)
    sc.removeEventListener('touchmove', onMove)
    sc.removeEventListener('touchend', onEnd)
    sc.removeEventListener('touchcancel', onEnd)
  }
}
onBeforeUnmount(() => {
  tabsTouchCleanup?.()
})
</script>

<template>
  <div class="view-root">
    <div class="topbar">
      <span class="brand" @click="goBack"><BrandLogo :size="20" /> Vid2Note</span>
      <span class="muted">{{ $t('settings.dea8142a') }}</span>
      <div style="flex: 1" />
      <!-- 2026-12-08「从哪进回哪」：从频道页/笔记/生词等进来时按来源回，文案随来源（频道取创作者名） -->
      <el-button text @click="goBack">{{ $t('settings.02b83f3e') }}{{ backLabelOf(backTo) || $t('settings.249101b1') }}</el-button>
    </div>

    <div class="page-scroll hide-scrollbar">
      <div class="page" style="max-width: 860px">
      <el-tabs v-model="activeTab">
        <el-tab-pane :label="$t('settings.a9e32504')" name="general">
          <h3 class="set-group-title">{{ $t('settings.1a47c538') }}</h3>
          <div class="panel pref-panel pref-panel-group" style="margin-bottom: 16px">
            <div class="pref-row">
              <div class="pref-text">
                <div class="pref-title">{{ $t('settings.f5898ef4') }}</div>
                <div class="pref-desc">{{ $t('settings.fb9d25a6') }}</div>
              </div>
              <div class="user-name-row">
                <el-input v-model="profile.nickname" maxlength="32" style="width: 180px" @keyup.enter="saveNickname" />
                <el-button @click="saveNickname">{{ $t('settings.26a6641a') }}</el-button>
              </div>
            </div>
          </div>
          <DevicePairCard />
          <h3 class="set-group-title">{{ $t('settings.5ddc9ea9') }}</h3>
          <div class="panel pref-panel pref-panel-group">
            <div class="pref-row">
              <div class="pref-text">
                <div class="pref-title">{{ $t('settings.8a966b25') }}</div>
                <div class="pref-desc">{{ $t('settings.52c212b9') }}</div>
              </div>
              <el-select v-model="theme.mode" style="width: 150px" :aria-label="$t('settings.8a966b25')">
                <template #prefix>
                  <el-icon><component :is="themeIcon" /></el-icon>
                </template>
                <el-option v-for="m in themeModes" :key="m.value" :label="m.label" :value="m.value" />
              </el-select>
            </div>
            <!-- 界面模式全角色可见（2026-11-15）：笔记页适配简洁模式后，买家侧该项也有作用面（账号菜单里的笔记页） -->
            <div class="pref-row">
              <div class="pref-text">
                <div class="pref-title">{{ $t('settings.1486d14c') }}</div>
                <div class="pref-desc">{{ $t('settings.ab89b25d') }}</div>
              </div>
              <el-select v-model="uiPrefs.compact" style="width: 150px" :aria-label="$t('settings.1486d14c')">
                <el-option :label="$t('settings.fadef427')" :value="false" />
                <el-option :label="$t('settings.0715f2c8')" :value="true" />
              </el-select>
            </div>
            <!-- 继续学习面板默认态设置已于 2026-12-14 删除：页面内点标题行即可展开/收起，无需单独偏好 -->
            <!-- 修改默认布局（2026-12-05-9/-10/-17 用户需求）：点击进入播放器页内编辑默认版式；
                 2026-12-05-17 用户正名：「修改页面布局」准确说是「修改默认布局」= 重置布局后的样子；
                 手机端不显示入口（布局编辑依赖抓手/分隔条拖拽，触屏不便） -->
            <div class="pref-row desktop-only">
              <div class="pref-text">
                <div class="pref-title">{{ $t('settings.c2c12eb9') }}</div>
                <div class="pref-desc">
                  {{ $t('settings.9cb9af4b') }}{{ layoutSummary }}<template v-if="!layoutIsFactory">{{ $t('settings.7e86a115') }}</template>
                </div>
              </div>
              <el-button @click="goEditLayout">{{ $t('settings.c2c12eb9') }}</el-button>
            </div>
          <UiLanguageOption /></div>

          <h3 class="set-group-title">{{ $t('settings.94d05a6f') }}</h3>
          <div class="panel pref-panel pref-panel-group">
            <!-- 卡片时间（2026-12-08 用户需求；2026-12-11 拆两组独立设置） -->
            <div class="pref-row">
              <div class="pref-text">
                <div class="pref-title">{{ $t('settings.2f407be3') }}</div>
                <div class="pref-desc">
                  <b>{{ $t('settings.81456bfe') }}</b>{{ $t('settings.ec991a8d') }}<b>{{ $t('settings.aea5c93b') }}</b>{{ $t('settings.86ab3a08') }}<b>{{ $t('settings.fa45d26f') }}</b>{{ $t('settings.bb8f8608') }}
                </div>
              </div>
              <el-select v-model="uiPrefs.cardTimeMode" style="width: 170px" :aria-label="$t('settings.2f407be3')">
                <el-option :label="$t('settings.aea5c93b')" value="published" />
                <el-option :label="$t('settings.fa45d26f')" value="created" />
              </el-select>
            </div>
            <div class="pref-row">
              <div class="pref-text">
                <div class="pref-title">{{ $t('settings.64d4b3fe') }}</div>
                <div class="pref-desc">
                  {{ $t('settings.b3f5ff7c') }}<b>{{ $t('settings.4fe2d67e') }}</b>{{ $t('settings.9134f070') }}<b>{{ $t('settings.631df18b') }}</b>{{ $t('settings.77bf6712') }}
                  <b>{{ $t('settings.aea5c93b') }}</b>{{ $t('settings.0625c0de') }}<b>{{ $t('settings.37e45bdd') }}</b>{{ $t('settings.dead8489') }}
                </div>
              </div>
              <el-select v-model="uiPrefs.cardTimeModeFollow" style="width: 170px" :aria-label="$t('settings.3b5ba054')">
                <el-option :label="$t('settings.aea5c93b')" value="published" />
                <el-option :label="$t('settings.a710b544')" value="created" />
              </el-select>
            </div>
            <!-- 生成时选择总结模板 / 任务状态提示 / 卡片显示分类标签 / 分类显示卡片数量 已移入页尾「高级设置」折叠（2026-12-14） -->
            <!-- 显示筛选器（2026-12-08 用户需求，默认关）：全局总闸，作用于工作台 / 订阅创作者页 / 笔记页 -->
            <div class="pref-row">
              <div class="pref-text">
                <div class="pref-title">{{ $t('settings.6ec8dc19') }}</div>
                <div class="pref-desc">
                  {{ $t('settings.4b1e9b26') }}
                </div>
              </div>
              <el-switch v-model="uiPrefs.showFilters" />
            </div>
            <!-- 难度显示（2026-12-14 用户要求合并旧「卡片显示难度」总开关 + 「难度等级」）：
                 不展示=旧总开关关（卡片不显示难度徽标、筛选弹层隐藏难度档，只留语言/时长/平台）；
                 其余三档=旧总开关开 + 对应展示口径。一个下拉即全部口径，避免两个 off 语义重复。 -->
            <div class="pref-row">
              <div class="pref-text">
                <div class="pref-title">{{ $t('settings.b1a81929') }}</div>
                <div class="pref-desc">{{ $t('settings.8c105497') }}</div>
              </div>
              <el-select v-model="uiPrefs.levelDisplay" style="width: 150px" :aria-label="$t('settings.b1a81929')">
                <el-option :label="$t('settings.f5902167')" value="off" />
                <el-option :label="$t('settings.ecb5df88')" value="star" />
                <el-option :label="$t('settings.e8b0705a')" value="plain" />
                <el-option :label="$t('settings.aa8638c0')" value="cefr" />
              </el-select>
            </div>
            <div class="pref-row">
              <div class="pref-text">
                <div class="pref-title">{{ $t('settings.6b6c287a') }}</div>
                <div class="pref-desc">{{ $t('settings.d98ee3fe') }}</div>
              </div>
              <el-switch v-model="uiPrefs.showArchived" />
            </div>
            <div class="pref-row">
              <div class="pref-text">
                <div class="pref-title">{{ $t('settings.c3466252') }}</div>
                <div class="pref-desc">{{ $t('settings.b8269340') }}</div>
              </div>
              <el-switch v-model="uiPrefs.showGroups" />
            </div>
          </div>

          <h3 class="set-group-title">{{ $t('settings.ec29385d') }}</h3>
          <div class="panel pref-panel pref-panel-group">
            <div class="pref-row">
              <div class="pref-text">
                <div class="pref-title">{{ $t('settings.e1cd7688') }}</div>
                <div class="pref-desc">
                  {{ $t('settings.78781b9e') }}
                </div>
              </div>
              <el-switch v-model="uiPrefs.speakerHints" />
            </div>
            <!-- 文字大小（2026-11-15）：字幕（主/副行）与总结正文缩放 + 实时预览 + 重置；用户场景同样可用 -->
            <div class="pref-row">
              <div class="pref-text">
                <div class="pref-title">{{ $t('settings.0100527e') }}</div>
                <div class="pref-desc">{{ $t('settings.f799702d') }}</div>
              </div>
              <el-button size="small" @click="resetTextScale">{{ $t('settings.48ec55ec') }}</el-button>
            </div>
            <div class="text-size-panel">
              <div class="ts-row">
                <span class="ts-label">{{ $t('settings.e61b5232') }}</span>
                <el-slider v-model="uiPrefs.textScaleSub" :min="0.7" :max="1.6" :step="0.05" class="ts-slider" />
                <span class="ts-val">{{ Math.round(uiPrefs.textScaleSub * 100) }}%</span>
              </div>
              <div class="ts-sub-preview" :style="{ fontSize: 16 * uiPrefs.textScaleSub + 'px' }">
                <span class="ts-main-line">{{ $t('settings.15545909') }}</span>
                <span class="ts-sec-line">{{ $t('settings.293f5288') }}</span>
              </div>
              <div class="ts-row">
                <span class="ts-label">{{ $t('settings.a4e2c549') }}</span>
                <el-slider v-model="uiPrefs.textScaleTranscript" :min="0.7" :max="1.6" :step="0.05" class="ts-slider" />
                <span class="ts-val">{{ Math.round(uiPrefs.textScaleTranscript * 100) }}%</span>
              </div>
              <div class="ts-tx-preview" :style="{ fontSize: 13.5 * uiPrefs.textScaleTranscript + 'px' }">
                <span class="ts-tx-time">0:12</span>
                <span class="ts-tx-text">{{ $t('settings.ef10416a') }}</span>
              </div>
              <div class="ts-row">
                <span class="ts-label">{{ $t('settings.ccf560fa') }}</span>
                <el-slider v-model="uiPrefs.textScaleSummary" :min="0.7" :max="1.6" :step="0.05" class="ts-slider" />
                <span class="ts-val">{{ Math.round(uiPrefs.textScaleSummary * 100) }}%</span>
              </div>
              <div class="ts-sum-preview" :style="{ fontSize: 14 * uiPrefs.textScaleSummary + 'px' }">
                <div class="ts-sum-h">{{ $t('settings.535b2910') }}</div>
                <p>{{ $t('settings.1b897405') }}</p>
              </div>
            </div>
          </div>

          <h3 class="set-group-title">{{ $t('settings.c4b4a3e2') }}</h3>
          <div class="panel pref-panel pref-panel-group">
            <!-- 点击任务卡片标题打开原视频（2026-12-24 用户需求，默认关）：卡片视图标题渲染为链接 -->
            <div class="pref-row">
              <div class="pref-text">
                <div class="pref-title">{{ $t('settings.1293aa82') }}</div>
                <div class="pref-desc">
                  {{ $t('settings.3a7ba840') }}
                </div>
              </div>
              <el-switch v-model="uiPrefs.cardTitleOpenSource" :aria-label="$t('settings.1293aa82')" />
            </div>
            <!-- 点击链接输入框自动粘贴（2026-12-14 用户需求，默认开）：工作台创建框 + 订阅页粘贴框统一控制 -->
            <div class="pref-row">
              <div class="pref-text">
                <div class="pref-title">{{ $t('settings.4520997c') }}</div>
                <div class="pref-desc">
                  {{ $t('settings.49cfd4a7') }}
                </div>
              </div>
              <el-switch v-model="uiPrefs.autoPasteLink" />
            </div>
            <div class="pref-row">
              <div class="pref-text">
                <div class="pref-title">{{ $t('settings.f8e3cf8a') }}</div>
                <div class="pref-desc">{{ $t('settings.661a7444') }}</div>
              </div>
              <el-switch v-model="uiPrefs.dragHint" />
            </div>
            <!-- 拖动建组命名 / 记住窗口大小 已移入页尾「高级设置」折叠（2026-12-14） -->
            <div class="pref-row">
              <div class="pref-text">
                <div class="pref-title">{{ $t('settings.faf99d31') }}</div>
                <div class="pref-desc">{{ $t('settings.d366f520') }}</div>
              </div>
              <el-switch v-model="uiPrefs.groupDisbandConfirm" />
            </div>
            <div class="pref-row">
              <div class="pref-text">
                <div class="pref-title">{{ $t('settings.5b2799c6') }}</div>
                <div class="pref-desc">{{ $t('settings.8ddbcb27') }}</div>
              </div>
              <el-switch v-model="uiPrefs.groupDeleteConfirm" />
            </div>
          </div>

          <h3 class="set-group-title">{{ $t('settings.3860921f') }}</h3>
          <div class="panel pref-panel pref-panel-group">
            <div class="pref-row">
              <div class="pref-text">
                <div class="pref-title">{{ $t('settings.d980a5c0') }}</div>
                <div class="pref-desc">{{ $t('settings.7024768f') }}</div>
              </div>
              <el-switch v-model="pref.regenOldHintOff" @change="savePrefs" />
            </div>
            <div class="pref-row">
              <div class="pref-text">
                <div class="pref-title">{{ $t('settings.ec4552bb') }}</div>
                <div class="pref-desc">{{ $t('settings.ab87e9d6') }}</div>
              </div>
              <el-switch v-model="pref.regenClearLearn" @change="savePrefs" />
            </div>
            <div v-if="pref.regenClearLearn" class="pref-row">
              <div class="pref-text">
                <div class="pref-title">{{ $t('settings.3fbff192') }}</div>
                <div class="pref-desc">{{ $t('settings.9062d3ed') }}</div>
              </div>
              <el-switch v-model="pref.regenClearPrompt" @change="savePrefs" />
            </div>
          </div>

          <h3 class="set-group-title">{{ $t('settings.c7ed6c90') }}</h3>
          <div class="panel pref-panel pref-panel-group">
            <div class="pref-row">
              <div class="pref-text">
                <div class="pref-title">{{ $t('settings.35286244') }}</div>
                <div class="pref-desc">{{ $t('settings.b5b066f4') }}</div>
              </div>
              <el-switch v-model="uiPrefs.aiAssistant" />
            </div>
            <!-- AI 操作确认方式（2026-12-20 用户需求，默认变更前确认、下拉首项）：
                 控制 AI 执行写操作（改设置/任务整理/建任务）前是否弹确认卡片；账号级同步。 -->
            <div class="pref-row">
              <div class="pref-text">
                <div class="pref-title">{{ $t('settings.6f485bd8') }}</div>
                <div class="pref-desc">
                  {{ $t('settings.586d90fb') }}<b>{{ $t('settings.e0469ddf') }}</b>{{ $t('settings.9ea3d408') }}
                  <b>{{ $t('settings.c452e18e') }}</b>{{ $t('settings.3cc2c8db') }}<b>{{ $t('settings.51c63439') }}</b>{{ $t('settings.ba2ed11a') }}
                </div>
              </div>
              <el-select v-model="uiPrefs.aiPermMode" style="width: 170px" :aria-label="$t('settings.6f485bd8')">
                <el-option :label="$t('settings.e0469ddf')" value="confirm" />
                <el-option :label="$t('settings.c452e18e')" value="auto" />
                <el-option :label="$t('settings.51c63439')" value="full" />
              </el-select>
            </div>
            <!-- AI 窗口展开/收起动效（2026-12-18 用户需求，默认开） -->
            <div class="pref-row">
              <div class="pref-text">
                <div class="pref-title">{{ $t('settings.33377974') }}</div>
                <div class="pref-desc">{{ $t('settings.8677c9b7') }}</div>
              </div>
              <el-switch v-model="uiPrefs.aiPanelAnim" :aria-label="$t('settings.33377974')" />
            </div>
            <div class="pref-row">
              <div class="pref-text">
                <div class="pref-title">{{ $t('settings.8ddd5085') }}</div>
                <div class="pref-desc">{{ $t('settings.6922e270') }}</div>
              </div>
              <el-switch v-model="uiPrefs.aiPauseVideo" />
            </div>
            <!-- 回复生成中继续发送消息（2026-12-11 用户需求，默认排队）：
                 对标主流 AI 聊天：排队=等本轮回复结束逐条发送；引导=中断本轮并立即按新指令继续。 -->
            <div class="pref-row">
              <div class="pref-text">
                <div class="pref-title">{{ $t('settings.9bee0a87') }}</div>
                <div class="pref-desc">
                  {{ $t('settings.77836c86') }}
                  <b>{{ $t('settings.89af5d75') }}</b>{{ $t('settings.8c22f4f8') }}
                  <b>{{ $t('settings.e95c9f01') }}</b>{{ $t('settings.5b8cf5f6') }}
                </div>
              </div>
              <el-select v-model="uiPrefs.aiStreamSendMode" style="width: 170px" :aria-label="$t('settings.9bee0a87')">
                <el-option :label="$t('settings.89af5d75')" value="queue" />
                <el-option :label="$t('settings.e95c9f01')" value="guide" />
              </el-select>
            </div>
            <!-- 打开 AI 助手自动聚焦输入框（2026-12-15 用户需求）：电脑端默认开、手机端默认关，两端独立。 -->
            <div class="pref-row">
              <div class="pref-text">
                <div class="pref-title">{{ $t('settings.371ee1f9') }}</div>
                <div class="pref-desc">
                  {{ $t('settings.cadad95f') }}
                </div>
              </div>
              <div class="focus-switches">
                <label class="mini-switch">
                  {{ $t('settings.1cf2a576') }}
                  <el-switch v-model="uiPrefs.aiFocusInputDesktop" size="small" :aria-label="$t('settings.452d8a67')" />
                </label>
                <label class="mini-switch">
                  {{ $t('settings.903b2647') }}
                  <el-switch v-model="uiPrefs.aiFocusInputMobile" size="small" :aria-label="$t('settings.77f2de7c')" />
                </label>
              </div>
            </div>
            <div class="pref-row">
              <div class="pref-text"><div class="pref-title">{{ $t('settings.e7c00b14') }}</div><div class="pref-desc">{{ $t('settings.4522405d') }}<b>{{ $t('settings.3256f7cf') }}</b>{{ $t('settings.202c9f20') }}</div></div>
              <el-switch v-model="uiPrefs.showCollectionInFollow" />
            </div>
            <!-- 进入工作台自动检查订阅动态（2026-12-11 用户需求，默认开）：
                 进工作台时在后台跑一次批量检查，不打断当前操作；有新内容只更新订阅角标。
                 账号级同步（与其它界面偏好一致）。 -->
            <div class="pref-row">
              <div class="pref-text">
                <div class="pref-title">{{ $t('settings.cffe5dc5') }}</div>
                <div class="pref-desc">
                  {{ $t('settings.d494f37a') }}
                </div>
              </div>
              <el-switch v-model="uiPrefs.showFollowBadge" />
            </div>
            <div class="pref-row">
              <div class="pref-text">
                <div class="pref-title">{{ $t('settings.f300c056') }}</div>
                <div class="pref-desc">{{ $t('settings.6c8d9738') }}</div>
              </div>
              <el-switch v-model="uiPrefs.followAutoView" :aria-label="$t('settings.f300c056')" />
            </div>
            <div v-if="hasSubs" class="pref-row">
              <div class="pref-text">
                <div class="pref-title">{{ $t('settings.3f608995') }}</div>
                <div class="pref-desc">
                  {{ $t('settings.37efd225') }}
                  <b>{{ $t('settings.c4f9d385') }}</b>{{ $t('settings.443aae86') }}
                </div>
              </div>
              <el-switch v-model="uiPrefs.autoCheckFollow" />
            </div>
            <!-- 订阅回填条数（#47 2026-12-05 用户需求，原「关注」已全局改名订阅）：创作者与合集共用默认回填 N 条 -->
            <div class="pref-row">
              <div class="pref-text">
                <div class="pref-title">{{ $t('settings.e456f2bc') }}</div>
                <div class="pref-desc">{{ $t('settings.02df7f03') }}</div>
              </div>
              <el-select
                :model-value="settings.followBackfill"
                style="width: 150px"
                :aria-label="$t('settings.e456f2bc')"
                @update:model-value="saveFollowBackfill"
              >
                <el-option :value="10" :label="$t('settings.72ac27e3')" />
                <el-option :value="20" :label="$t('settings.c12ffe95')" />
                <el-option :value="30" :label="$t('settings.d49a4041')" />
                <el-option :value="50" :label="$t('settings.c50035bb')" />
              </el-select>
            </div>
          </div>

          <!-- 高级设置（2026-12-14 用户要求：低频选项折叠，默认收起；功能不删） -->
          <h3 class="set-group-title adv-title" @click="advOpen = !advOpen">
            <span>{{ $t('settings.e3823966') }}</span>
            <span class="adv-sub">{{ advOpen ? $t('settings.5411909f') : $t('settings.7b5d3089') }}</span>
            <el-icon class="adv-arrow" :class="{ open: advOpen }"><ArrowDown /></el-icon>
          </h3>
          <div v-show="advOpen" class="panel pref-panel pref-panel-group">
            <!-- 生成时选择总结模板（2026-12-08） -->
            <div class="pref-row">
              <div class="pref-text">
                <div class="pref-title">{{ $t('settings.43b10a74') }}</div>
                <div class="pref-desc">
                  {{ $t('settings.ab3230dc') }}<b>{{ $t('settings.b527e077') }}</b>{{ $t('settings.82ac1988') }}
                </div>
              </div>
              <el-switch v-model="uiPrefs.followTemplatePick" />
            </div>
            <div class="pref-row">
              <div class="pref-text">
                <div class="pref-title">{{ $t('settings.5abe8ca5') }}</div>
                <div class="pref-desc">{{ $t('settings.89231e43') }}</div>
              </div>
              <el-switch v-model="uiPrefs.dragGroupPrompt" />
            </div>
            <div class="pref-row">
              <div class="pref-text">
                <div class="pref-title">{{ $t('settings.2ebcf901') }}</div>
                <div class="pref-desc">{{ $t('settings.82636e70') }}</div>
              </div>
              <el-switch v-model="uiPrefs.dialogResizeRemember" />
            </div>
            <div class="pref-row">
              <div class="pref-text">
                <div class="pref-title">{{ $t('settings.c04eaaba') }}</div>
                <div class="pref-desc">{{ $t('settings.4a34ca5b') }}</div>
              </div>
              <el-switch v-model="uiPrefs.showCatTag" />
            </div>
            <div class="pref-row">
              <div class="pref-text">
                <div class="pref-title">{{ $t('settings.959f8c58') }}</div>
                <div class="pref-desc">{{ $t('settings.0dfdcc7f') }}</div>
              </div>
              <el-switch v-model="uiPrefs.catCounts" />
            </div>
            <div class="pref-row">
              <div class="pref-text">
                <div class="pref-title">{{ $t('settings.934c72b8') }}</div>
                <div class="pref-desc">{{ $t('settings.ff3a2371') }}</div>
              </div>
              <el-switch v-model="uiPrefs.statusTag" />
            </div>
          </div>
        </el-tab-pane>
        <!-- 供应商设置（2026-12-21 参考 Mika：大模型 + 语音识别整合、一个供应商多模型、用途分配） -->
        <el-tab-pane :label="$t('settings.db6146ee')" name="providers">
          <ProvidersPane :active-tab="activeTab" />
        </el-tab-pane>

        <!-- 总结模板 -->
        <el-tab-pane :label="$t('settings.4f1218db')" name="template">
          <div class="list-head">
            <h3 style="margin: 0">{{ $t('settings.69bd1f66') }}</h3>
          </div>
          <p class="muted" style="margin: 4px 0 0; font-size: 13px">
            {{ $t('settings.0d4cd82b') }}
          </p>
          <div
            v-for="(t, i) in builtinTpls"
            :key="t.id"
            class="prov-card"
            :class="{ 'prov-builtin': true }"
          >
            <div class="avatar" :style="tplAvatar(t, i).style">{{ tplAvatar(t, i).glyph }}</div>
            <div class="prov-main">
              <div class="prov-name">
                {{ t.name }}<el-tag v-if="t.modified" size="small" type="warning" style="margin-left: 8px">{{ $t('settings.5382d898') }}</el-tag>
              </div>
              <div class="prov-sub tpl-preview">{{ t.content }}</div>
            </div>
            <div class="prov-actions">
              <el-button circle text :icon="Edit" :title="$t('settings.4de58ed5')" @click="openTplEdit(t)" />
              <el-button v-if="t.modified" circle text :icon="RefreshLeft" :title="$t('settings.a3f89a76')" @click="resetTpl(t)" />
            </div>
          </div>

          <div class="list-head" style="margin-top: 18px">
            <h3 style="margin: 0">{{ $t('settings.a9b02844') }}{{ templates.length }}{{ $t('common.punct.rparen') }}</h3>
            <el-button type="primary" round :icon="Plus" @click="openTplNew">{{ $t('settings.17b37dd9') }}</el-button>
          </div>
          <p class="muted" style="margin: 4px 0 0; font-size: 13px">
            {{ $t('settings.4b0ce24f') }} <b>⠿</b> {{ $t('settings.c1e7b8f9') }}
          </p>

          <div v-if="!templates.length" class="empty-card">
            {{ $t('settings.aeb1ccd5') }}
          </div>

          <div
            v-for="(t, i) in templates"
            :key="t.id"
            class="prov-card"
            :class="{ 'prov-drag-float': cardDrag?.kind === 'tpl' && cardDrag.index === i }"
          >
            <span class="drag-handle" :title="$t('settings.8c0ba569')" @pointerdown="onGrabDown($event, 'tpl', i)">⠿</span>
            <div class="avatar" :style="tplAvatar(t, i).style">{{ tplAvatar(t, i).glyph }}</div>
            <div class="prov-main">
              <div class="prov-name">{{ t.name }}</div>
              <div class="prov-sub tpl-preview">{{ t.content }}</div>
            </div>
            <div class="prov-actions">
              <el-button circle text :icon="Edit" :title="$t('settings.4de58ed5')" @click="openTplEdit(t)" />
              <el-button circle text :icon="Delete" :title="$t('settings.ac19f557')" @click="removeTpl(t)" />
            </div>
          </div>
        
          <el-alert type="info" :closable="false" class="set-note">
            <p style="margin: 0">
              {{ $t('settings.264e061c') }}<b>{{ $t('settings.c5dca502') }}</b>{{ $t('settings.fdd2bdbf') }}
              <b>{{ $t('settings.da64e5f2') }}</b>{{ $t('settings.e38ba3e0') }}<b>{{ $t('settings.7e8e044c') }}</b>{{ $t('settings.f41e9ae3') }}
            </p>
          </el-alert>
        </el-tab-pane>

        <!-- 播放器快捷键 -->
        <el-tab-pane :label="$t('settings.799ecb9b')" name="keys">
          <div class="panel pref-panel">
            <div class="pref-row sk-intro">
              <div class="pref-text">
                <div class="pref-title">{{ $t('settings.799ecb9b') }}</div>
                <div class="pref-desc">{{ $t('settings.ed2acc78') }}</div>
              </div>
              <el-button size="small" @click="onResetAllKeys">{{ $t('settings.08ee5780') }}</el-button>
            </div>
            <template v-for="g in shortcutGroups" :key="g.name">
              <div class="sk-group">{{ g.name }}</div>
              <div
                v-for="a in g.items"
                :key="a.id"
                class="sk-row"
                :class="{ recording: recordingKeyId === a.id }"
                @click="startKeyRecord(a.id)"
              >
                <div class="sk-text">
                  <div class="sk-label">
                    {{ a.label }}
                    <span v-if="!bindingOf(a.id)" class="sk-tag">{{ $t('settings.167df7ff') }}</span>
                    <span v-else-if="isCustomBinding(a.id)" class="sk-tag custom">{{ $t('settings.c27299c0') }}</span>
                  </div>
                  <div v-if="a.desc" class="sk-desc">{{ a.desc }}</div>
                </div>
                <button class="sk-key" type="button" @click.stop="startKeyRecord(a.id)">
                  <template v-if="recordingKeyId === a.id">{{ $t('settings.03caefa1') }}</template>
                  <template v-else>{{ bindingLabel(bindingOf(a.id)) }}</template>
                </button>
              </div>
            </template>
          </div>
        </el-tab-pane>

        <!-- 查词/翻译（语言学习模式） -->
        <el-tab-pane :label="$t('settings.37a5f096')" name="learn">
          <!-- 词典库/查词来源仅员工：管理操作与保存均走员工接口（买家 40301/白名单丢弃）；买家查词自动走平台内置词典 -->
          <div class="panel">
            <h3 style="margin: 0 0 12px">{{ $t('settings.641fd4eb') }}</h3>
            <el-alert type="info" :closable="false" class="set-note" style="margin-bottom: 12px">
              <p style="margin: 0">
                {{ $t('settings.94f4a159') }} <b>{{ $t('settings.87c75a79') }}</b>{{ $t('settings.35a2b9c0') }}
              </p>
            </el-alert>
            <div v-loading="dictsLoading">
              <!-- 内置词典 -->
              <div v-if="!builtinDict" class="dict-row">
                <div class="dict-main">
                  <span class="dict-name">{{ $t('settings.5af007c6') }}</span>
                  <span class="muted" style="font-size: 12px">{{ $t('settings.eeeab611') }}</span>
                </div>
                <el-button size="small" type="primary" plain :disabled="dicts.some((d) => d.status === 'building')" @click="onDownloadBuiltin">
                  {{ $t('settings.c072e39e') }}
                </el-button>
              </div>
              <!-- LLM 生成词典 -->
              <div v-if="!llmDict" class="dict-row">
                <div class="dict-main">
                  <span class="dict-name">{{ $t('settings.2bb58f5e') }}</span>
                  <span class="muted" style="font-size: 12px">{{ $t('settings.a5a99e10') }}</span>
                </div>
                <el-button size="small" type="primary" plain :disabled="dicts.some((d) => d.status === 'building')" @click="onGenerateLlmDict">
                  {{ $t('settings.e494e464') }}
                </el-button>
              </div>
              <div
                v-for="d in dicts"
                :key="d.id"
                class="dict-row"
                :class="{ dim: !d.enabled }"
              >
                <div class="dict-main">
                  <span class="dict-name">
                    {{ d.name }}
                    <el-tag v-if="d.isDefault" size="small" type="primary" effect="light">{{ $t('settings.586d90fb') }}</el-tag>
                    <el-tag v-else-if="d.enabled" size="small" type="info" effect="plain">{{ $t('settings.d16adf14') }}</el-tag>
                  </span>
                  <span class="muted" style="font-size: 12px">
                    <template v-if="d.status === 'building'">{{ d.errorMsg || $t('settings.1e126806') }}{{ $t('settings.687f88f6') }}</template>
                    <template v-else-if="d.status === 'error'">{{ $t('settings.79d27388') }}{{ d.errorMsg || $t('settings.fc2466f7') }}</template>
                    <template v-else>{{ d.wordCount }} {{ $t('settings.6a9d8f11') }}{{ d.kind === 'custom' ? $t('settings.76f571d8') : d.kind === 'llm' ? $t('settings.73642c5d') : $t('settings.c5190492') }}</template>
                  </span>
                </div>
                <div class="dict-ops">
                  <el-button v-if="!d.isDefault && d.status === 'ready'" size="small" text type="primary" @click="onDictDefault(d)">{{ $t('settings.c71e22cb') }}</el-button>
                  <el-button v-if="d.kind === 'llm' && d.status === 'error'" size="small" text type="primary" @click="onGenerateLlmDict">{{ $t('settings.3860921f') }}</el-button>
                  <el-switch
                    :model-value="d.enabled"
                    :disabled="d.status !== 'ready'"
                    size="small"
                    @change="(v: boolean) => onDictEnabled(d, v)"
                  />
                  <el-button size="small" text type="danger" @click="onDictDelete(d)">{{ $t('settings.ac19f557') }}</el-button>
                </div>
              </div>
              <!-- 上传自定义词典 -->
              <div class="dict-upload">
                <el-upload
                  :show-file-list="false"
                  accept=".csv"
                  :auto-upload="false"
                  :on-change="(f: any) => f.raw && onUploadDict({ file: f.raw as File })"
                >
                  <el-button size="small" :loading="dictUploading">{{ $t('settings.aca1bd40') }}</el-button>
                </el-upload>
                <span class="muted" style="font-size: 12px">{{ $t('settings.10e6efa6') }}</span>
              </div>
            </div>
          </div>

          <LanguageSettingsPanel :native-lang="learn.nativeLang" :second-lang="learn.secondLang" :video-language-default="learn.summaryVideoLanguageDefault" :translation-auto-sync="learn.translationAutoSync" @save="onLearnPatch" />

          <div class="panel">
            <h3 style="margin: 0 0 12px">{{ $t('settings.860d0aa7') }}</h3>
            <div class="learn-set-row">
              <span class="learn-set-label">{{ $t('settings.89b97ed8') }}</span>
              <el-select v-model="learn.repeatCount" style="width: 240px" @change="saveLearn">
                <el-option :label="$t('settings.dba4eb23')" :value="0" />
                <el-option :label="$t('settings.af52e44b')" :value="2" />
                <el-option :label="$t('settings.82d4ee65')" :value="3" />
                <el-option :label="$t('settings.6e98cf23')" :value="5" />
              </el-select>
            </div>
            <div class="learn-set-row">
              <span class="learn-set-label">{{ $t('settings.ac57d591') }}</span>
              <el-input-number
                v-model="learn.repeatPauseSec"
                :min="0"
                :max="30"
                :step="0.1"
                :precision="1"
                :value-on-clear="0"
                step-strictly
                controls-position="right"
                style="width: 160px"
                @change="saveLearn"
              />
              <span class="muted" style="font-size: 13px">{{ $t('settings.7ae099e4') }}</span>
            </div>
            <div class="learn-set-row">
              <span class="learn-set-label">{{ $t('settings.16e7c0e4') }}</span>
              <el-switch v-model="learn.pauseHidden" @change="saveLearn" />
            </div>
            <div class="learn-set-row">
              <span class="learn-set-label">{{ $t('settings.1b4caf8c') }}</span>
              <el-radio-group v-model="learn.pronVoice" @change="saveLearn">
                <el-radio value="us">{{ $t('settings.ff21c8da') }}</el-radio>
                <el-radio value="uk">{{ $t('settings.ab432cc9') }}</el-radio>
                <el-radio value="off">{{ $t('settings.63c2ea71') }}</el-radio>
              </el-radio-group>
            </div>
            <div class="learn-set-row">
              <span class="learn-set-label">{{ $t('settings.cf1f72de') }}</span>
              <el-switch v-model="learn.sentIpa" @change="saveLearn" />
            </div>
            <div class="learn-set-row">
              <span class="learn-set-label">{{ $t('settings.9eaeaed2') }}</span>
              <el-switch v-model="learn.chunkHints" @change="saveLearn" />
            </div>
            <div class="learn-set-row">
              <span class="learn-set-label">{{ $t('settings.ded3b13b') }}</span>
              <el-switch v-model="learn.vocabAutoPron" @change="saveLearn" />
            </div>
            <p class="muted" style="margin: 10px 0 0; font-size: 13px">{{ $t('settings.e375c567') }}</p>
          </div>

          <div class="panel">
            <h3 style="margin: 0 0 12px">{{ $t('settings.97912941') }}</h3>
            <el-radio-group v-model="dict.provider" @change="saveDictProvider">
              <el-radio value="llm">{{ $t('settings.f3ad8149') }}</el-radio>
              <el-radio value="youdao">{{ $t('settings.320a4c0c') }}</el-radio>
              <el-radio value="baidu">{{ $t('settings.a645213d') }}</el-radio>
            </el-radio-group>
            <p class="muted" style="margin: 10px 0 0; font-size: 13px">
              <template v-if="dict.provider === 'llm'">{{ $t('settings.a137df19') }}</template>
              <template v-else-if="dict.provider === 'youdao'">{{ $t('settings.5250beb7') }}<a href="https://ai.youdao.com/" target="_blank" rel="noopener">{{ $t('settings.d3ae62af') }}</a>{{ $t('settings.79f3a87c') }}</template>
              <template v-else>{{ $t('settings.5250beb7') }}<a href="https://fanyi-api.baidu.com/" target="_blank" rel="noopener">{{ $t('settings.71d1bce1') }}</a>{{ $t('settings.71a7da13') }}</template>
            </p>
          </div>

          <div v-if="dict.provider === 'youdao'" class="panel">
            <h3 style="margin: 0 0 12px">{{ $t('settings.29d50f99') }}</h3>
            <el-form label-position="top" style="max-width: 420px">
              <el-form-item :label="$t('settings.e3fc851a')">
                <el-input v-model="dict.youdaoKey" :placeholder="dict.hasYoudao ? $t('settings.e993a4ad') : $t('settings.8c6c39fc')" autocomplete="off" />
              </el-form-item>
              <el-form-item :label="$t('settings.f68a2d87')">
                <el-input
                  v-model="dict.youdaoSecret"
                  type="password"
                  show-password
                  autocomplete="new-password"
                  :placeholder="dict.hasYoudao ? $t('settings.01c1258c') : $t('settings.ed437623')"
                />
              </el-form-item>
              <div class="set-actions">
                <el-button type="primary" :disabled="!dict.youdaoKey && !dict.youdaoSecret" @click="saveYoudaoDict">{{ $t('settings.26a6641a') }}</el-button>
                <el-button v-if="dict.hasYoudao" type="danger" plain @click="clearYoudaoDict">{{ $t('settings.1b7a0428') }}</el-button>
              </div>
            </el-form>
          </div>

          <div v-if="dict.provider === 'baidu'" class="panel">
            <h3 style="margin: 0 0 12px">{{ $t('settings.3ff34158') }}</h3>
            <el-form label-position="top" style="max-width: 420px">
              <el-form-item label="APP ID">
                <el-input v-model="dict.baiduAppId" :placeholder="dict.hasBaidu ? $t('settings.e993a4ad') : $t('settings.0965dde0')" autocomplete="off" />
              </el-form-item>
              <el-form-item :label="$t('settings.cd716603')">
                <el-input
                  v-model="dict.baiduSecret"
                  type="password"
                  show-password
                  autocomplete="new-password"
                  :placeholder="dict.hasBaidu ? $t('settings.01c1258c') : $t('settings.0f901768')"
                />
              </el-form-item>
              <div class="set-actions">
                <el-button type="primary" :disabled="!dict.baiduAppId && !dict.baiduSecret" @click="saveBaiduDict">{{ $t('settings.26a6641a') }}</el-button>
                <el-button v-if="dict.hasBaidu" type="danger" plain @click="clearBaiduDict">{{ $t('settings.1b7a0428') }}</el-button>
              </div>
            </el-form>
          </div>

          <div class="panel">
            <h3 style="margin: 0 0 12px">{{ $t('settings.54c3569c') }}</h3>
            <div class="set-actions">
              <el-button type="primary" plain :loading="dictTesting" @click="testDict">{{ $t('settings.4cb4013f') }}</el-button>
              <span class="set-hint">{{ $t('settings.3b3d96d8') }}</span>
            </div>
            <el-alert
              v-if="dictTestResult"
              :type="dictTestResult.ok ? 'success' : 'error'"
              :title="dictTestResult.ok ? $t('settings.804a0095') : $t('settings.76fda22b')"
              :description="dictTestResult.msg"
              show-icon
              style="margin-top: 12px"
              :closable="false"
            />
          </div>
        
          <el-alert type="info" :closable="false" class="set-note">
            <p style="margin: 0">
              {{ $t('settings.7ff79298') }} <b>{{ $t('settings.8006d7e9') }}</b>{{ $t('settings.b8cad0fd') }}
            </p>
          </el-alert>
        </el-tab-pane>

        <!-- 下载设置：下载弹窗开关 + 各类型默认选项 + 批量下载默认（dlPrefs，播放器/工作台下载弹窗共享读写） -->
        <el-tab-pane :label="$t('settings.cc0ad6b8')" name="download">
          <!-- 本地媒体库目录（2026-12-06 从「大模型」页签移入：它是磁盘路径/文件来源配置，
               与模型无关；放在这里与「视频清晰度/容器/音频格式」同属文件相关设置） -->
          <h3 class="set-group-title">{{ $t('settings.d5f08918') }}</h3>
          <div class="panel pref-panel pref-panel-group">
            <div class="pref-row" style="display: block">
              <div class="pref-text">
                <div class="pref-title">{{ $t('settings.ef0be61a') }}</div>
                <div class="pref-desc">
                  {{ $t('settings.9402e1c7') }}<b>{{ $t('settings.449dd778') }}</b> {{ $t('settings.513e7f07') }} <b>{{ $t('settings.123bc050') }}</b>{{ $t('settings.e1744ddb') }}<b>{{ $t('settings.b7b96469') }}</b>{{ $t('settings.fd36a392') }} <b>D:\Videos</b>{{ $t('settings.fbe5c082') }}
                </div>
                <el-input
                  v-model="mediaRootsText"
                  type="textarea"
                  :rows="3"
                  :placeholder="$t('settings.6fdddaee')"
                  style="margin-top: 10px; max-width: 520px"
                />
                <el-button
                  type="primary"
                  size="small"
                  style="margin-top: 10px"
                  :loading="mediaRootsSaving"
                  @click="saveMediaRoots"
                >{{ $t('settings.d6f3bcab') }}</el-button>
              </div>
            </div>
          </div>

          <h3 class="set-group-title">{{ $t('settings.508517c8') }}</h3>
          <div class="panel pref-panel">
            <div class="pref-row">
              <div class="pref-text">
                <div class="pref-title">{{ $t('settings.6fdd4579') }}</div>
                <div class="pref-desc">
                  {{ $t('settings.2067e2f8') }}
                </div>
              </div>
              <el-switch v-model="dlPrefs.confirm" />
            </div>
          </div>
          <!-- 常用默认值（2026-12-14 瘦身：只留视频清晰度/音频格式；其余导出格式收进下方「高级」折叠） -->
          <div class="panel pref-panel">
            <div class="pref-row">
              <div class="pref-text">
                <div class="pref-title">{{ $t('settings.772d8310') }}</div>
                <div class="pref-desc">
                  {{ $t('settings.a8802868') }}
                </div>
              </div>
              <el-select v-model="dlPrefs.videoQ" style="width: 150px" :aria-label="$t('settings.772d8310')">
                <el-option :label="$t('settings.08d600f7')" :value="0" />
                <el-option :label="$t('settings.275cc703')" :value="1080" />
                <el-option :label="$t('settings.4d142b70')" :value="720" />
                <el-option :label="$t('settings.9f71e500')" :value="480" />
                <el-option :label="$t('settings.6f1e35b4')" :value="360" />
              </el-select>
            </div>
            <div class="pref-row">
              <div class="pref-text">
                <div class="pref-title">{{ $t('settings.c4c73c06') }}</div>
                <div class="pref-desc">
                  {{ $t('settings.f2d9f3a4') }}
                </div>
              </div>
              <el-select v-model="dlPrefs.audioFmt" style="width: 200px" :aria-label="$t('settings.c4c73c06')">
                <el-option :label="$t('settings.7398ebce')" value="source" />
                <el-option :label="$t('settings.363f7b0e')" value="m4a" />
                <el-option :label="$t('settings.c459e762')" value="mp3" />
                <el-option :label="$t('settings.5bdbba5d')" value="wav" />
              </el-select>
            </div>
          </div>
          <!-- 导出默认值（高级，2026-12-14 折叠；格式/双语/PDF 样式/范围等低频项） -->
          <h3 class="set-group-title adv-title" @click="dlAdvOpen = !dlAdvOpen">
            <span>{{ $t('settings.95b5f639') }}</span>
            <span class="adv-sub">{{ dlAdvOpen ? $t('settings.5411909f') : $t('settings.0f37f77d') }}</span>
            <el-icon class="adv-arrow" :class="{ open: dlAdvOpen }"><ArrowDown /></el-icon>
          </h3>
          <div v-show="dlAdvOpen" class="panel pref-panel">
            <div class="pref-row" style="display: block">
              <div class="pref-text" style="margin-bottom: 8px">
                <div class="pref-title">{{ $t('settings.ab872887') }}</div>
                <div class="pref-desc">
                  {{ $t('settings.9ab02e35') }}
                </div>
              </div>
              <div style="display: flex; flex-wrap: wrap; gap: 4px 14px">
                <el-checkbox v-model="dlPrefs.biTxt">{{ $t('settings.0fa8249a') }}</el-checkbox>
                <el-checkbox v-model="dlPrefs.biArticle">{{ $t('settings.6fd6e817') }}</el-checkbox>
                <el-checkbox v-model="dlPrefs.biSrt">{{ $t('settings.7b78cacd') }}</el-checkbox>
              </div>
            </div>
            <div class="pref-row">
              <div class="pref-text">
                <div class="pref-title">{{ $t('settings.ee411f0d') }}</div>
                <div class="pref-desc">{{ $t('settings.999e7af7') }}</div>
              </div>
              <el-switch v-model="dlPrefs.txtTs" />
            </div>
            <div class="pref-row">
              <div class="pref-text">
                <div class="pref-title">{{ $t('settings.a8a72c29') }}</div>
                <div class="pref-desc">
                  {{ $t('settings.161db00d') }}
                </div>
              </div>
              <el-switch v-model="dlPrefs.txtSpk" />
            </div>
            <div class="pref-row">
              <div class="pref-text">
                <div class="pref-title">{{ $t('settings.cdcd3d66') }}</div>
                <div class="pref-desc">{{ $t('settings.a2fadeeb') }}</div>
              </div>
              <el-switch v-model="dlPrefs.mdKeepTs" />
            </div>
            <div class="pref-row"><div class="pref-text"><div class="pref-title">{{ $t('settings.cf06608d') }}</div><div class="pref-desc">{{ $t('settings.dca3c767') }}</div></div><div style="display:flex;gap:14px;align-items:center"><span>{{ $t('settings.ccf560fa') }} <el-switch v-model="dlPrefs.mdTrans" /></span><span>{{ $t('settings.fc56e594') }} <el-switch v-model="dlPrefs.mapTrans" /></span></div></div>
            <div class="pref-row">
              <div class="pref-text">
                <div class="pref-title">{{ $t('settings.d3869103') }}</div>
                <div class="pref-desc">
                  {{ $t('settings.14984151') }}
                </div>
              </div>
              <el-select v-model="dlPrefs.docFmt" style="width: 150px" :aria-label="$t('settings.d3869103')">
                <el-option :label="$t('settings.4fd5f488')" value="txt" />
                <el-option :label="$t('settings.57e3935c')" value="docx" />
              </el-select>
            </div>
            <div class="pref-row">
              <div class="pref-text">
                <div class="pref-title">{{ $t('settings.3d1775e0') }}</div>
                <div class="pref-desc">{{ $t('settings.888e5f13') }}</div>
              </div>
              <el-select v-model="dlPrefs.mapFmt" style="width: 150px" :aria-label="$t('settings.3d1775e0')">
                <el-option :label="$t('settings.3f971f91')" value="png" />
                <el-option :label="$t('settings.760bbb24')" value="svg" />
              </el-select>
            </div>
            <div class="pref-row">
              <div class="pref-text">
                <div class="pref-title">{{ $t('settings.a46e1b3a') }}</div>
                <div class="pref-desc">
                  {{ $t('settings.fe2d4ce5') }}
                </div>
              </div>
              <el-select v-model="dlPrefs.videoFmt" style="width: 150px" :aria-label="$t('settings.a46e1b3a')">
                <el-option label="MP4" value="mp4" />
                <el-option label="MKV" value="mkv" />
                <el-option label="TS" value="ts" />
              </el-select>
            </div>
          </div>
          <div v-show="dlAdvOpen" class="panel pref-panel">
            <div class="pref-row" style="display: block">
              <div class="pdf-pref-head">
              <div class="pref-text" style="margin-bottom: 10px">
                <div class="pref-title">{{ $t('settings.537da33c') }}</div>
                <div class="pref-desc">
                  {{ $t('settings.613af9f2') }}
                </div>
              </div>
                <el-button text type="primary" size="small" class="pdf-pref-reset" @click="resetPdfStyle">{{ $t('settings.48ec55ec') }}</el-button>
              </div>
              <div class="pdf-pref-sliders">
                <div class="pdf-pref-slider">
                  <span>{{ $t('settings.64ef60dc') }}</span>
                  <el-slider v-model="dlPrefs.pdfMainSize" :min="10" :max="22" :step="1" />
                  <b>{{ dlPrefs.pdfMainSize }}px</b>
                </div>
                <div class="pdf-pref-slider">
                  <span>{{ $t('settings.a86068ef') }}</span>
                  <el-slider v-model="dlPrefs.pdfSubSize" :min="9" :max="18" :step="1" />
                  <b>{{ dlPrefs.pdfSubSize }}px</b>
                </div>
                <div class="pdf-pref-slider">
                  <span>{{ $t('settings.1eb4424d') }}</span>
                  <el-slider v-model="dlPrefs.pdfLineGap" :min="4" :max="24" :step="1" />
                  <b>{{ dlPrefs.pdfLineGap }}px</b>
                </div>
              </div>
              <div class="pdf-pref-checks">
                <el-checkbox v-model="dlPrefs.pdfShowNo">{{ $t('settings.eb670e1b') }}</el-checkbox>
                <el-checkbox v-model="dlPrefs.pdfShowTime">{{ $t('settings.358e5789') }}</el-checkbox>
                <el-checkbox v-model="dlPrefs.pdfShowNotes">{{ $t('settings.4157eae3') }}</el-checkbox>
                <el-checkbox v-model="dlPrefs.pdfBilingual">{{ $t('settings.621b4594') }}</el-checkbox>
                <el-checkbox v-model="dlPrefs.pdfShowSpk">{{ $t('settings.469863a2') }}</el-checkbox>
              </div>
              <div class="pdf-style-preview">
                <div class="psp-tag">{{ $t('settings.d39a64e4') }}</div>
                <div class="psp-page">
                  <div class="psp-line" :style="{ fontSize: dlPrefs.pdfMainSize + 'px', marginBottom: dlPrefs.pdfLineGap + 'px' }">
                    <span v-if="dlPrefs.pdfShowNo" class="psp-no">1.</span>
                    <span v-if="dlPrefs.pdfShowTime" class="psp-time">0:14</span>
                    <span
                      v-if="dlPrefs.pdfShowSpk"
                      class="psp-spk"
                      style="color: #409eff; background: rgba(64, 158, 255, 0.14)"
                    >{{ $t('settings.b6e5be73') }}</span>
                    <span>{{ $t('settings.89bf35f3') }}</span>
                  </div>
                  <div
                    v-if="dlPrefs.pdfBilingual"
                    class="psp-sec"
                    :style="{ fontSize: dlPrefs.pdfSubSize + 'px', marginBottom: dlPrefs.pdfLineGap + 'px' }"
                  >Hello everyone, welcome to the grad-school advice shop.</div>
                  <div class="psp-line" :style="{ fontSize: dlPrefs.pdfMainSize + 'px', marginBottom: dlPrefs.pdfLineGap + 'px' }">
                    <span v-if="dlPrefs.pdfShowNo" class="psp-no">2.</span>
                    <span v-if="dlPrefs.pdfShowTime" class="psp-time">1:02</span>
                    <span
                      v-if="dlPrefs.pdfShowSpk"
                      class="psp-spk"
                      style="color: #529b2e; background: rgba(103, 194, 58, 0.16)"
                    >{{ $t('settings.ed48f1f3') }}</span>
                    <span>{{ $t('settings.eb5033c9') }}</span>
                  </div>
                  <div
                    v-if="dlPrefs.pdfShowNotes"
                    class="psp-note"
                    :style="{ fontSize: dlPrefs.pdfSubSize + 'px', marginBottom: dlPrefs.pdfLineGap + 'px' }"
                  >{{ $t('settings.ab5c03dc') }}</div>
                </div>
              </div>
            </div>
            <div class="pref-row">
              <div class="pref-text">
                <div class="pref-title">{{ $t('settings.7f98e7e0') }}</div>
                <div class="pref-desc">{{ $t('settings.96382b90') }}</div>
              </div>
              <el-switch v-model="dlPrefs.pdfRangeFav" />
            </div>
            <div class="pref-row">
              <div class="pref-text">
                <div class="pref-title">{{ $t('settings.2a7943ff') }}</div>
                <div class="pref-desc">{{ $t('settings.008374b7') }}</div>
              </div>
              <el-switch v-model="dlPrefs.pdfRangeNoted" />
            </div>
          </div>
          <div v-show="dlAdvOpen" class="panel pref-panel">
            <div class="pref-row" style="display: block">
              <div class="pref-text" style="margin-bottom: 10px">
                <div class="pref-title">{{ $t('settings.18292476') }}</div>
                <div class="pref-desc">
                  {{ $t('settings.29f0b14d') }}
                </div>
              </div>
              <el-checkbox-group v-model="dlPrefs.batchKinds" style="display: flex; flex-wrap: wrap; gap: 4px 14px">
                <el-checkbox v-for="k in DOWNLOAD_KINDS" :key="k.key" :value="k.key">{{ k.label }}</el-checkbox>
              </el-checkbox-group>
              <div style="display: flex; align-items: center; gap: 10px; margin-top: 12px">
                <span class="muted" style="font-size: 12px">{{ $t('settings.1337bf7f') }}</span>
                <el-radio-group v-model="dlPrefs.batchLayout" size="small">
                  <el-radio-button value="video">{{ $t('settings.f9d3acc6') }}</el-radio-button>
                  <el-radio-button value="kind">{{ $t('settings.7a06a8db') }}</el-radio-button>
                </el-radio-group>
              </div>
            </div>
          </div>
        </el-tab-pane>

        <!-- Cookie管理（2026-11-20 卡片化：扫码登录/粘贴导入/自检/删除 + 有效期元数据） -->
        <el-tab-pane :label="$t('settings.83bc0c40')" name="cookie">
          <div class="panel">
            <div class="ck-grid">
              <div v-for="c in cookieCards" :key="c.platform" class="ck-card" :class="{ 'ck-card-empty': !c.has }">
                <div class="ck-head">
                  <h3 class="set-h3">{{ c.name }}</h3>
                  <div class="ck-head-right">
                    <span class="ck-state" :class="'ck-st-' + ckState(c)"><i class="ck-dot" />{{ ckStateLabel(c) }}</span>
                    <el-button size="small" text :disabled="!c.has" :title="$t('settings.70ebd093')" @click="openMeta(c)">{{ $t('settings.4de58ed5') }}</el-button>
                  </div>
                </div>
                <div v-if="!c.has" class="ck-meta ck-meta-empty">
                  <p class="ck-empty-title">{{ $t('settings.4f8a3285') }}</p>
                  <p class="ck-empty-desc">{{ $t('settings.45042c91') }}</p>
                </div>
                <div v-else class="ck-meta">
                  <div class="ck-meta-row">
                    <span class="ck-meta-k">{{ $t('settings.2f339217') }}</span>
                    <span class="ck-meta-v">{{ fmtDateTime(c.savedAt) || '—' }}</span>
                  </div>
                  <div class="ck-meta-row">
                    <span class="ck-meta-k">{{ $t('settings.8eaeac77') }}</span>
                    <span class="ck-meta-v">
                      {{ c.expiresAt ? fmtDay(c.expiresAt) : $t('settings.c4d97d3d') }}
                      <span v-if="!c.expiresAt" class="ck-meta-hint">{{ $t('settings.7d0453f4') }}</span>
                      <i v-if="ckState(c) === 'expired'" class="ck-check bad">{{ $t('settings.b8c36b2c') }}</i>
                    </span>
                  </div>
                  <div class="ck-meta-row">
                    <span class="ck-meta-k">{{ $t('settings.bb41614b') }}</span>
                    <span class="ck-meta-v">{{ c.expireNote || $t('settings.c4d97d3d') }}</span>
                  </div>
                  <div class="ck-meta-row">
                    <span class="ck-meta-k">{{ $t('settings.1477932b') }}</span>
                    <span class="ck-meta-v">
                      {{ fmtDateTime(c.checkedAt) || '—' }}
                      <i v-if="c.checkedAt" class="ck-check" :class="c.checkOk ? 'ok' : 'bad'">{{ c.checkMsg }}</i>
                    </span>
                  </div>
                </div>
                <div class="ck-actions">
                  <el-button
                    size="small"
                    :type="c.qrSupported ? 'primary' : 'default'"
                    :disabled="!c.qrSupported"
                    :title="c.qrSupported ? $t('settings.334ba69a') : $t('settings.a791d3a0')"
                    @click="openQr(c)"
                  >{{ $t('settings.9d3cdf66') }}</el-button>
                  <el-button size="small" @click="openImport(c)">{{ $t('settings.af457ea5') }}</el-button>
                  <el-button
                    size="small"
                    :disabled="!c.has || !c.checkSupported"
                    :title="c.checkSupported ? $t('settings.52cc0e78') : $t('settings.e3db00c9')"
                    :loading="checkingId === c.platform"
                    @click="doCheck(c)"
                  >{{ $t('settings.2adf386f') }}</el-button>
                  <el-button size="small" type="danger" plain :disabled="!c.has" @click="removeCookie(c)">{{ $t('settings.72c49aea') }}</el-button>
                </div>
              </div>
            </div>
            <el-alert type="info" :closable="false" class="set-note">
              <p style="margin: 0">
                {{ $t('settings.36da3aa6') }}<b>{{ $t('settings.a7e2f7e5') }}</b>{{ $t('settings.5974a7db') }}
              </p>
            </el-alert>
          </div>

          <!-- 粘贴导入弹窗 -->
          <el-dialog v-model="importVisible" :title="$t('settings.a94cb13f', [importCard?.name ?? ''])" width="560px" :persistent="false">
            <p class="set-desc" style="margin-top: 0">{{ CK_TIPS[importCard?.platform ?? ''] }}</p>
            <el-input
              v-model="importText"
              type="textarea"
              :rows="6"
              :placeholder="$t('settings.b2b43c65')"
            />
            <div class="ck-import-row">
              <span class="ck-import-label">{{ $t('settings.8eaeac77') }}</span>
              <el-date-picker
                v-model="importExpires"
                type="date"
                value-format="YYYY-MM-DD"
                :placeholder="$t('settings.db9040e6')"
                style="width: 160px"
              />
              <span class="ck-import-label">{{ $t('settings.bb41614b') }}</span>
              <el-input v-model="importNote" :placeholder="$t('settings.301e7762')" style="flex: 1" maxlength="60" />
            </div>
            <template #footer>
              <el-button @click="importVisible = false">{{ $t('settings.0764d69a') }}</el-button>
              <el-button type="primary" :disabled="!importText.trim()" @click="confirmImport">{{ $t('settings.26a6641a') }}</el-button>
            </template>
          </el-dialog>

          <!-- 扫码登录弹窗（B站） -->
          <el-dialog v-model="qrVisible" :title="$t('settings.6813fef5', [qrCard?.name ?? ''])" width="360px" align-center :persistent="false">
            <div class="ck-qr">
              <img v-if="qrImg" :src="qrImg" :alt="$t('settings.12cd5cf8')" />
              <div v-else class="ck-qr-empty">{{ $t('settings.ef4fe2b7') }}</div>
              <p class="ck-qr-state" :class="{ ok: qrOk }">{{ qrStateText }}</p>
              <p class="ck-qr-tip">{{ $t('settings.96ac560c') }} {{ qrCard?.name }} {{ $t('settings.a9cb4940') }}</p>
            </div>
          </el-dialog>

          <!-- 有效期/过期提示编辑弹窗 -->
          <el-dialog v-model="metaVisible" :title="$t('settings.b34eb502', [metaCard?.name ?? ''])" width="480px" :persistent="false">
            <div class="ck-import-row">
              <span class="ck-import-label">{{ $t('settings.8eaeac77') }}</span>
              <el-date-picker
                v-model="metaExpires"
                type="date"
                value-format="YYYY-MM-DD"
                :placeholder="$t('settings.7748e65b')"
                style="width: 160px"
              />
            </div>
            <div class="ck-import-row">
              <span class="ck-import-label">{{ $t('settings.bb41614b') }}</span>
              <el-input v-model="metaNote" :placeholder="$t('settings.f1a5ed8e')" style="flex: 1" maxlength="60" />
            </div>
            <template #footer>
              <el-button @click="metaVisible = false">{{ $t('settings.0764d69a') }}</el-button>
              <el-button type="primary" @click="confirmMeta">{{ $t('settings.26a6641a') }}</el-button>
            </template>
          </el-dialog>
        </el-tab-pane>

        <!-- 使用指南（速查 + 图文分步教程，截图在 public/guide/） -->
        <el-tab-pane :label="$t('settings.3e7f9a58')" name="guide">
          <SettingsGuidePane />
        </el-tab-pane>
      </el-tabs>
      </div>
    </div>

    <!-- 新建/编辑总结模板（内置模板编辑：名称固定，仅改结构文案） -->
    <el-dialog v-model="tplDialogVisible" :title="tplEditing ? (tplEditing.builtin ? $t('settings.58a045ad', [tplEditing.name]) : $t('settings.712973c2')) : $t('settings.17b37dd9')" width="620px" :persistent="false">
      <el-form label-position="top">
        <el-form-item :label="$t('settings.c7126558')">
          <el-input v-model="tplForm.name" maxlength="32" :disabled="!!tplEditing && tplEditing.builtin" :placeholder="$t('settings.032fbcdc')" />
        </el-form-item>
        <el-form-item :label="$t('settings.ed5e69ff')">
          <el-input
            v-model="tplForm.content"
            type="textarea"
            :rows="12"
            :placeholder="TPL_PLACEHOLDER"
          />
        </el-form-item>
        <el-alert v-if="tplEditing && tplEditing.builtin" type="info" :closable="false">
          <p style="margin: 0">
            {{ $t('settings.b957de53') }}
          </p>
        </el-alert>
      </el-form>
      <template #footer>
        <el-button @click="tplDialogVisible = false">{{ $t('settings.0764d69a') }}</el-button>
        <el-button type="primary" :loading="tplSaving" :disabled="!tplForm.name.trim() || !tplForm.content.trim()" @click="saveTpl">
          {{ $t('settings.26a6641a') }}
        </el-button>
      </template>
    </el-dialog>
  </div>
</template>

<style scoped src="./settings.css"></style>
