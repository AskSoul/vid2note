<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, reactive, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import { ArrowDown, CircleClose, Connection, CopyDocument, Delete, Download, Edit, Microphone, Monitor, Moon, Plus, Refresh, RefreshLeft, Sunny, Upload, VideoPlay } from '@element-plus/icons-vue'
import BrandLogo from '@/components/BrandLogo.vue'
import { listTasks, startBackfillPublishedAt, getBackfillPublishedAtStatus } from '@/api/tasks'
import { listFollowSubs } from '@/api/follow'
import { updateMe } from '@/api/profile'
import {
  activateLocalExtension,
  cancelLocalExtension,
  fetchLocalExtensionStatus,
  installLocalExtension,
  startLocalSidecar,
  stopLocalSidecar,
  uninstallLocalExtension,
  uploadLocalExtension,
  type AsrLocalExtensionStatus,
} from '@/api/asr'
import {
  checkCookie,
  getCookieCards,
  getSettings,
  pollCookieQr,
  saveCookieMeta,
  saveSettings,
  startCookieQr,
  testAsr,
  testLlm,
} from '@/api/settings'
import { PANEL_KEYS, PANEL_LABELS, SLOT_LABELS, isFactoryDefault, loadDefaultSlots, type PanelKey } from '@/stores/playerLayout'
import { listMemories, createMemory, updateMemory, deleteMemory, clearMemories } from '@/api/aiMemory'
import { lookupWord } from '@/api/learn'
import {
  createProvider,
  deleteProvider as apiDeleteProvider,
  enableProvider,
  listProviders,
  reorderProviders,
  testProvider,
  updateProvider,
  type ProviderKind,
} from '@/api/providers'
import { avatarOf, presetOf, presetsOfKind, type ProviderPreset } from '@/presets/providers'
import { createTemplate, deleteTemplate, listTemplates, reorderTemplates, updateTemplate } from '@/api/templates'
import { useAuthStore } from '@/stores/auth'
import { useThemeStore, type ThemeMode } from '@/stores/theme'
import { uiPrefs } from '@/stores/uiPrefs'
import { dlPrefs, DOWNLOAD_KINDS } from '@/stores/dlPrefs'
import { isNarrow } from '@/composables/useDevice'

import {
  SHORTCUT_DEFS,
  bindingLabel,
  bindingOf,
  eventBinding,
  isModifierKey,
  resetAllBindings,
  setBinding,
  shortcuts,
  type ShortcutDef,
} from '@/stores/shortcuts'

/* ---------- 快捷键设置（设置→快捷键）：点击行进入录制，捕获阶段拦下一按键写回绑定 ---------- */
const shortcutGroups = computed<{ name: ShortcutDef['group']; items: ShortcutDef[] }[]>(() => {
  const groups: { name: ShortcutDef['group']; items: ShortcutDef[] }[] = []
  for (const d of SHORTCUT_DEFS) {
    let g = groups.find((x) => x.name === d.group)
    if (!g) {
      g = { name: d.group, items: [] }
      groups.push(g)
    }
    g.items.push(d)
  }
  return groups
})
const recordingKeyId = ref<string | null>(null)
function isCustomBinding(id: string): boolean {
  return id in shortcuts.custom
}
function startKeyRecord(id: string) {
  recordingKeyId.value = recordingKeyId.value === id ? null : id
}
function onRecordKeydown(e: KeyboardEvent) {
  const id = recordingKeyId.value
  if (!id) return
  e.preventDefault()
  e.stopPropagation()
  if (e.key === 'Escape') {
    recordingKeyId.value = null
    return
  }
  if (e.key === 'Backspace' || e.key === 'Delete') {
    setBinding(id, null)
    recordingKeyId.value = null
    ElMessage.success('已清除该快捷键（功能将不再响应键盘）')
    return
  }
  if (isModifierKey(e)) return
  const key = eventBinding(e)
  const displaced = SHORTCUT_DEFS.filter((d) => d.id !== id && bindingOf(d.id) === key)
  setBinding(id, key)
  recordingKeyId.value = null
  ElMessage.success(
    displaced.length
      ? `已设置 ${bindingLabel(key)}（${displaced.map((d) => d.label).join('、')} 的原按键已让位）`
      : `已设置 ${bindingLabel(key)}`,
  )
}
watch(recordingKeyId, (v, old) => {
  if (v && !old) window.addEventListener('keydown', onRecordKeydown, true)
  else if (!v && old) window.removeEventListener('keydown', onRecordKeydown, true)
})
function onResetAllKeys() {
  resetAllBindings()
  recordingKeyId.value = null
  ElMessage.success('已恢复全部默认快捷键')
}
onBeforeUnmount(() => window.removeEventListener('keydown', onRecordKeydown, true))
import { applyLearnPrefs, loadLearnPrefs } from '@/stores/learnPrefs'
import { subPrefs } from '@/stores/subPrefs'
import {
  deleteDict,
  downloadBuiltinDict,
  generateLlmDict,
  listDicts,
  setDictDefault,
  setDictEnabled,
  uploadDict,
  type DictLibraryVO,
} from '@/api/learn'
import type { CookieCardVO, ProviderTestResult, ProviderVO, SummaryTemplateVO } from '@/api/types'
import { backLabelOf, readBack } from '@/utils/nav'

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

/** 存量「视频发布时间」回填（2026-12-08）：老任务卡片只能显示创建时间，这里按平台补。
 *  后端异步执行（每条 probe 约 5s，20 条 ≈1m40s），这里 1.5s 轮询进度，完成后提示。 */
const backfillingPub = ref(false)
const pubBackfillMsg = ref('')
let pubPollTimer: number | undefined
async function onBackfillPublishedAt() {
  if (backfillingPub.value) return
  backfillingPub.value = true
  pubBackfillMsg.value = '正在补全…'
  try {
    const st = await startBackfillPublishedAt(20)
    if (!st.running && st.total === 0) {
      ElMessage.info('没有可补的条目（本地视频或平台未提供发布时间）')
      backfillingPub.value = false
      pubBackfillMsg.value = ''
      return
    }
    // 轮询直到 running=false
    const poll = async () => {
      try {
        const s = await getBackfillPublishedAtStatus()
        pubBackfillMsg.value = s.running ? `补全中 ${s.done + s.failed}/${s.total}` : ''
        if (s.running) {
          pubPollTimer = window.setTimeout(poll, 1500)
        } else {
          backfillingPub.value = false
          if (s.done > 0) ElMessage.success(`已补全 ${s.done} 条历史视频的发布时间，回工作台即可看到`)
          else ElMessage.info('本次没有补到新数据（平台未提供发布时间）')
        }
      } catch {
        // 轮询失败不阻塞用户：停止轮询，允许重新点击
        backfillingPub.value = false
        pubBackfillMsg.value = ''
      }
    }
    pubPollTimer = window.setTimeout(poll, 1200)
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : '补全失败')
    backfillingPub.value = false
    pubBackfillMsg.value = ''
  }
}
onBeforeUnmount(() => {
  if (pubPollTimer) window.clearTimeout(pubPollTimer)
})

/** 文字大小重置（设置→常规「文字大小」）：字幕/总结缩放恢复 100%（uiPrefs watch 自动落 localStorage，播放器即时生效） */
function resetTextScale() {
  uiPrefs.textScaleSub = 1
  uiPrefs.textScaleTranscript = 1
  uiPrefs.textScaleSummary = 1
}

/** 主题模式（系统/浅色/深色）：与播放器的主题按钮读写同一 pinia store，两处即时互相同步 */
const themeModes: { value: ThemeMode; label: string }[] = [
  { value: 'system', label: '系统' },
  { value: 'light', label: '浅色' },
  { value: 'dark', label: '深色' },
]
/** 主题选择框前缀图标跟随当前模式（Monitor=跟随系统 / Sunny=白天 / Moon=黑夜） */
const themeIcon = computed(() => (theme.mode === 'light' ? Sunny : theme.mode === 'dark' ? Moon : Monitor))
/** 「生成总结」开关 = 后端 noSummary（仅生成文稿）取反显示：默认开=生成总结；存量设置无缝对应 */
const genSummary = computed({
  get: () => !pref.noSummary,
  set: (v: boolean) => {
    pref.noSummary = !v
    savePrefs()
  },
})

/** 页签：开源单用户版（2026-12-15）已删批量报价/账号安全/管理后台入口 */
const STAFF_TABS = ['general', 'llm', 'asr', 'template', 'learn', 'download', 'cookie', 'guide']
const tabNames = computed(() => STAFF_TABS)
// 旧链接 ?tab=dict（查词设置已并入「学习模式」板块）
const qtabRaw = (route.query.tab as string) === 'dict' ? 'learn' : (route.query.tab as string)
const qtab = tabNames.value.includes(qtabRaw) ? qtabRaw : 'general'
// 默认打开「常规」板块（URL 无 tab 参数时）
const activeTab = ref(qtab)
watch(activeTab, (t) => router.replace({ query: { ...route.query, tab: t } }))

/** 字幕 PDF 样式滑条恢复默认值（14/12/10，与 ExportPdfDialog 出厂默认一致） */
function resetPdfStyle() {
  dlPrefs.pdfMainSize = 14
  dlPrefs.pdfSubSize = 12
  dlPrefs.pdfLineGap = 10
}

/* ---------------- 供应商（大模型 / 语音识别）：卡片列表 + 启用切换 ---------------- */
const llmProviders = ref<ProviderVO[]>([])
const asrProviders = ref<ProviderVO[]>([])
/** AI 助手（对话）专用卡（2026-11-16 二期）：kind=chat 独立槽位，聊天取卡缺省回退 LLM 启用卡 */
const chatProviders = ref<ProviderVO[]>([])

/** 当前启用的 ASR 卡：说话人分离只在火山 ASR 或本地 FunASR 回退路径生效，百炼等其它云端卡不支持。
 *  2026-12-14 用户要求：不支持时置灰开关并注明原因，避免哑开关。 */
const activeAsrCard = computed(() => asrProviders.value.find((p) => p.enabled) ?? null)
const asrDiarizationSupported = computed(() => {
  const a = activeAsrCard.value
  return !a || a.preset === 'volcano' // 无云端卡=走本地 FunASR，支持
})
const asrDiarizationReason = computed(() => {
  const a = activeAsrCard.value
  if (!a || a.preset === 'volcano') return ''
  return `当前语音识别卡「${a.name}」不支持说话人分离；只有火山 ASR 或本地 FunASR 回退路径支持。`
})
// 切到不支持的 ASR 卡时，把已开着的说话人分离关掉（否则开关亮着但完全不生效）
watch(asrDiarizationSupported, (ok) => {
  if (!ok && pref.speakerDiarization) {
    pref.speakerDiarization = false
    savePrefs()
  }
})

async function loadProviders() {
  try {
    const [llm, asr, chat] = await Promise.all([listProviders('llm'), listProviders('asr'), listProviders('chat')])
    llmProviders.value = llm
    asrProviders.value = asr
    chatProviders.value = chat
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : '加载供应商失败')
  }
}

/* ---------------- 便携版本地语音识别（FunASR）扩展包（仅 portable 显示） ---------------- */
const asrExt = ref<AsrLocalExtensionStatus | null>(null)
const asrExtActing = ref(false)
const asrExtUploading = ref(false)
const asrExtUploadPct = ref(0)
const asrExtFileInput = ref<HTMLInputElement | null>(null)
let asrExtTimer: number | undefined
const ASR_EXT_BUSY = ['DOWNLOADING', 'VERIFYING', 'EXTRACTING']
const asrExtPortable = computed(() => asrExt.value?.portable === true)
const asrExtInstalled = computed(() => asrExt.value?.installed === true)
const asrExtBusy = computed(() => !!asrExt.value && ASR_EXT_BUSY.includes(asrExt.value.state))
const asrExtStateText = computed(() => {
  const s = asrExt.value
  if (!s) return ''
  if (s.state === 'DOWNLOADING') return `下载中 ${s.progress}%`
  if (s.state === 'VERIFYING') return '校验中'
  if (s.state === 'EXTRACTING') return '解压安装中'
  if (s.state === 'INSTALLED') return '已安装'
  if (s.state === 'FAILED') return '安装失败'
  return '未安装'
})
const asrExtTagType = computed<'info' | 'primary' | 'success' | 'danger'>(() => {
  const st = asrExt.value?.state
  if (st === 'INSTALLED') return 'success'
  if (st === 'FAILED') return 'danger'
  if (st && ASR_EXT_BUSY.includes(st)) return 'primary'
  return 'info'
})
function asrExtBytes(n: number | null | undefined): string {
  if (!n || n <= 0) return '0 MB'
  if (n >= 1073741824) return (n / 1073741824).toFixed(2) + ' GB'
  return (n / 1048576).toFixed(1) + ' MB'
}
async function refreshAsrExt() {
  try {
    const wasInstalled = asrExt.value?.installed === true
    const s = await fetchLocalExtensionStatus()
    asrExt.value = s
    if (s.installed && !wasInstalled) {
      void loadProviders()
    }
    if (!s.portable) {
      stopAsrExtPoll()
    }
  } catch {
    /* 接口不可用（旧后端/非便携）：不显示卡片 */
  }
}
function startAsrExtPoll() {
  if (asrExtTimer) return
  asrExtTimer = window.setInterval(() => {
    if (activeTab.value !== 'asr') return
    void refreshAsrExt()
  }, 1500)
}
function stopAsrExtPoll() {
  if (asrExtTimer) {
    window.clearInterval(asrExtTimer)
    asrExtTimer = undefined
  }
}
watch(activeTab, (t) => {
  if (t === 'asr') {
    void refreshAsrExt()
    startAsrExtPoll()
  } else {
    stopAsrExtPoll()
  }
})
async function onAsrExtInstall() {
  if (asrExtActing.value) return
  asrExtActing.value = true
  try {
    asrExt.value = await installLocalExtension()
    startAsrExtPoll()
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : '启动下载失败')
  } finally {
    asrExtActing.value = false
  }
}
async function onAsrExtCancel() {
  try {
    asrExt.value = await cancelLocalExtension()
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : '取消失败')
  }
}
async function onAsrExtUninstall() {
  try {
    await ElMessageBox.confirm(
      '卸载将删除本地语音识别扩展包与已下载的模型缓存（约 1~2GB），之后仅能使用云端 ASR 或重新下载安装。',
      '卸载本地语音识别',
      { type: 'warning', confirmButtonText: '卸载', cancelButtonText: '取消' },
    )
  } catch {
    return
  }
  asrExtActing.value = true
  try {
    asrExt.value = await uninstallLocalExtension()
    void loadProviders()
    ElMessage.success('已卸载本地语音识别扩展包')
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : '卸载失败')
  } finally {
    asrExtActing.value = false
  }
}
async function onAsrExtActivate() {
  try {
    asrExt.value = await activateLocalExtension()
    void loadProviders()
    ElMessage.success('已启用本地语音识别')
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : '启用失败')
  }
}
async function onAsrExtSidecar(start: boolean) {
  try {
    asrExt.value = start ? await startLocalSidecar() : await stopLocalSidecar()
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : '操作失败')
  }
}
function pickAsrExtFile() {
  asrExtFileInput.value?.click()
}
async function onAsrExtFileChange(e: Event) {
  const input = e.target as HTMLInputElement
  const file = input.files?.[0]
  input.value = ''
  if (!file) return
  if (!/\.zip$/i.test(file.name)) {
    ElMessage.warning('请选择扩展包 zip 文件')
    return
  }
  asrExtUploading.value = true
  asrExtUploadPct.value = 0
  try {
    asrExt.value = await uploadLocalExtension(file, (p) => {
      asrExtUploadPct.value = p
    })
    startAsrExtPoll()
  } catch (err) {
    ElMessage.error(err instanceof Error ? err.message : '上传失败')
  } finally {
    asrExtUploading.value = false
  }
}
onBeforeUnmount(() => stopAsrExtPoll())

/** #65 长期记忆面板：L2 记忆条目列表与增删改 */
interface MemoryItem { id: number; scope: string; title: string; content: string; tags: string | null; source: string; hitCount: number; createdAt: string | null }
const memories = ref<MemoryItem[]>([])
const memLoading = ref(false)
function memScopeLabel(scope: string) {
  if (scope === 'global') return '全局'
  if (scope.startsWith('task:')) return '视频 ' + scope.slice(5)
  if (scope.startsWith('page:')) return '页面 ' + scope.slice(5)
  if (scope.startsWith('topic:')) return '主题 ' + scope.slice(6)
  return scope
}
async function loadMemories() {
  memLoading.value = true
  try {
    memories.value = await listMemories()
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : '加载记忆失败')
  } finally {
    memLoading.value = false
  }
}
async function removeMemory(m: MemoryItem) {
  try {
    await deleteMemory(m.id)
    memories.value = memories.value.filter((x) => x.id !== m.id)
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : '删除失败')
  }
}
async function clearAllMemories() {
  try {
    await ElMessageBox.confirm('清空全部长期记忆？AI 助手将不再记得此前任何偏好。', '清空全部记忆', {
      confirmButtonText: '清空', cancelButtonText: '取消', type: 'warning',
    })
    await clearMemories()
    memories.value = []
    ElMessage.success('已清空全部记忆')
  } catch { /* 取消 */ }
}
async function editMemory(m: MemoryItem) {
  try {
    const r = await ElMessageBox.prompt('修改记忆内容（≤500 字）', '编辑记忆', {
      inputValue: m.content, inputType: 'textarea',
      inputValidator: (v: string) => (v && v.trim() ? true : '内容不能为空'),
      confirmButtonText: '保存', cancelButtonText: '取消',
    })
    const updated = await updateMemory(m.id, { content: String(r.value).trim() })
    const i = memories.value.findIndex((x) => x.id === m.id)
    if (i >= 0) memories.value[i] = updated
  } catch { /* 取消 */ }
}

/** AI 助手人设草稿（#65 L3）：从账号设置载入，点保存写回；settings.aiPersona 是已落库值 */
const personaDraft = ref('')
const personaSaving = ref(false)
const personaSavedHint = ref('')
const settings = reactive<{ aiPersona: string | null; followBackfill: number }>({ aiPersona: null, followBackfill: 10 })


/* ---------- 修改默认布局（2026-12-05-9/-10/-17）：进入播放器页内编辑默认版式 ---------- */
/** 当前默认版式摘要（设置行描述用）与「是否已自定义」。
 *  2026-12-05-17：改成「现读 + 路由回到本页时刷新」——从播放器编辑保存后返回，
 *  摘要与「已自定义」标记要立即反映最新值（computed 里 loadDefaultSlots() 无响应式依赖，
 *  只会在依赖变化时重算，故用 route.path 作为刷新触发器）。 */
const layoutIsFactory = computed(() => isFactoryDefault())
const layoutSummary = computed(() => {
  // eslint-disable-next-line @typescript-eslint/no-unused-expressions
  route.path // 路由回到设置页时触发重算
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
      ElMessage.warning('还没有任何任务，请先在工作台创建一个笔记，再来设置布局')
      return
    }
    // 2026-12-08：back 指向本页（保留 back 与所在页签），播放器返回时原样回设置
    router.push({
      path: `/player/${t.id}`,
      query: { layoutEdit: '1', from: 'settings', back: route.fullPath },
    })
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : '打开布局编辑失败')
  }
}

/** 订阅回填条数（#47，默认 10）：改动即保存（同其他常规偏好） */
async function saveFollowBackfill(v: number) {
  try {
    await saveSettings({ followBackfill: v })
    settings.followBackfill = v
    ElMessage.success('已保存')
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : '保存失败')
  }
}

async function savePersona() {
  personaSaving.value = true
  try {
    await saveSettings({ aiPersona: personaDraft.value.trim() })
    settings.aiPersona = personaDraft.value.trim() || null
    personaSavedHint.value = '已保存（新对话立即生效）'
    setTimeout(() => (personaSavedHint.value = ''), 3000)
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : '保存人设失败')
  } finally {
    personaSaving.value = false
  }
}

async function resetPersona() {
  personaDraft.value = ''
  await savePersona()
}

/** 行为开关（保存于基础设置，对启用的供应商生效）；summaryTsMode=总结定位时间戳格式（point 单点默认 / range 时间段） */const pref = reactive({
  noThinking: false,
  noSummary: false,
  regenOldHintOff: false,
  bilingualSubAuto: false,
  summaryTsMode: 'point' as 'point' | 'range',
  regenClearLearn: true,
  regenClearPrompt: true,
  /** 双语字幕关联（默认开）：开=视频画面字幕与文稿/全屏板块双语开关联动；关=分开控制 */
  subBilingualLink: true,
  /** 转写说话人分离（默认关）：开=豆包转写时区分不同声音（重生成文稿生效） */
  speakerDiarization: false,
  /** 词块标注生成开关（默认开）：关=新任务/重新生成不标注词块（播放器打开显示开关时按需补标） */
  chunkAnnotation: true,
  /** 文稿标点优先（2026-12-09，默认关）：开=平台字幕无标点时改走语音识别，文稿才有句读；关=沿用字幕原文 */
  punctPreferAsr: false,
})

/** 双语字幕关联开关：开启时把文稿双语立即对齐视频画面双语（此后菜单里任一开关写透同步） */
function setSubBilingualLink(v: string | number | boolean) {
  pref.subBilingualLink = !!v
  subPrefs.link = pref.subBilingualLink
  if (subPrefs.link) subPrefs.transcriptDual = subPrefs.dual
  savePrefs()
}

/** 总结定位时间戳格式开关：关=单点（默认），开=时间段 */
function setTsMode(v: string | number | boolean) {
  pref.summaryTsMode = v ? 'range' : 'point'
  savePrefs()
}

async function savePrefs() {  try {
    await saveSettings({
      noThinking: pref.noThinking,
      noSummary: pref.noSummary,
      regenOldHintOff: pref.regenOldHintOff,
      bilingualSubAuto: pref.bilingualSubAuto,
      summaryTsMode: pref.summaryTsMode,
      regenClearLearn: pref.regenClearLearn,
      regenClearPrompt: pref.regenClearPrompt,
      subBilingualLink: pref.subBilingualLink,
      speakerDiarization: pref.speakerDiarization,
      chunkAnnotation: pref.chunkAnnotation,
      punctPreferAsr: pref.punctPreferAsr,
    })
    ElMessage.success('已保存')
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : '保存失败')
  }
}

/** 本地媒体库目录（上传对话框「本地媒体库」页签可见范围；一行一个 Windows 路径，须位于已挂载盘内） */
const mediaRootsText = ref('')
const mediaRootsSaving = ref(false)

async function saveMediaRoots() {
  mediaRootsSaving.value = true
  try {
    await saveSettings({ localMediaRoots: mediaRootsText.value })
    ElMessage.success('媒体库目录已保存')
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : '保存失败')
  } finally {
    mediaRootsSaving.value = false
  }
}

/* 供应商添加/编辑弹窗 */
const provDialog = reactive({
  visible: false,
  kind: 'llm' as ProviderKind,
  editing: null as ProviderVO | null, // null=新建，否则为编辑目标
  presetKey: '',
  form: { name: '', baseUrl: '', model: '', apiKey: '', extra: '' },
})
const provSaving = ref(false)
const provTesting = ref(false)
const provTestResult = ref<ProviderTestResult | null>(null)

const dialogPresets = computed(() => presetsOfKind(provDialog.kind))
const dialogPreset = computed(() => presetOf(provDialog.kind, provDialog.presetKey))
/** 表单形态：local=无需配置；volcano=Key+AppID+端点；其余=URL+模型+Key（llm 与 asr cloud 同构） */
const formMode = computed(() => {
  if (provDialog.kind === 'asr') {
    return dialogPreset.value?.engine ?? 'cloud'
  }
  return 'llm'
})
/** 表单文案：百炼走原生接口，提示填工作空间域名（不带 /compatible-mode/v1） */
const baseUrlLabel = computed(() => {
  if (provDialog.kind !== 'asr') return 'Base URL（OpenAI 兼容接口）'
  if (formMode.value === 'bailian') return '工作空间域名 / Base URL（百炼原生接口）'
  return 'Base URL（OpenAI 兼容 /audio/transcriptions 接口）'
})
const baseUrlPlaceholder = computed(() =>
  formMode.value === 'bailian' ? 'https://llm-xxxx.cn-beijing.maas.aliyuncs.com' : 'https://api.deepseek.com/v1',
)
const modelPlaceholder = computed(() => {
  if (provDialog.kind !== 'asr') return 'deepseek-chat'
  return formMode.value === 'bailian' ? 'qwen-audio-3.1-asr-flash' : 'whisper-large-v3'
})
const provTitle = computed(() => {
  const kindLabel = provDialog.kind === 'llm' ? '大模型' : provDialog.kind === 'chat' ? 'AI 助手（对话）' : '语音识别'
  return provDialog.editing ? `编辑${kindLabel}供应商` : `添加${kindLabel}供应商`
})
const apiKeyPlaceholder = computed(() =>
  provDialog.editing?.apiKeyMasked
    ? `已配置：${provDialog.editing.apiKeyMasked}，留空保持不变`
    : 'sk-...',
)

function resetProvForm() {
  provDialog.form = { name: '', baseUrl: '', model: '', apiKey: '', extra: '' }
  provTestResult.value = null
}

function openAdd(kind: ProviderKind) {
  provDialog.kind = kind
  provDialog.editing = null
  provDialog.presetKey = ''
  resetProvForm()
  provDialog.visible = true
}

function pickPreset(p: ProviderPreset) {
  provDialog.presetKey = p.key
  resetProvForm()
  provDialog.form.name = p.key === 'custom' ? '' : p.label
  provDialog.form.baseUrl = p.baseUrl
  provDialog.form.model = p.model
}

function openEdit(p: ProviderVO) {
  provDialog.kind = p.kind
  provDialog.editing = p
  provDialog.presetKey = p.preset || 'custom'
  provDialog.form = {
    name: p.name,
    baseUrl: p.baseUrl || '',
    model: p.model || '',
    apiKey: '',
    extra: p.extra || '',
  }
  provTestResult.value = null
  provDialog.visible = true
}

/** 复制供应商：以既有配置预填的新建弹窗（不携带 Key，需重新填写） */
function openCopy(p: ProviderVO) {
  provDialog.kind = p.kind
  provDialog.editing = null
  provDialog.presetKey = p.preset || 'custom'
  provDialog.form = {
    name: `${p.name} 副本`,
    baseUrl: p.baseUrl || '',
    model: p.model || '',
    apiKey: '',
    extra: p.extra || '',
  }
  provTestResult.value = null
  provDialog.visible = true
}

function validateProv(): string | null {
  if (!provDialog.form.name.trim()) return '请填写供应商名称'
  if (formMode.value === 'local') return null
  if (formMode.value === 'volcano') {
    if (!provDialog.editing && !provDialog.form.apiKey) return '请填写 API Key'
    return null
  }
  if (!provDialog.form.baseUrl.trim() || !provDialog.form.model.trim()) return '请填写 Base URL 和模型名'
  const needKey =
    provDialog.editing === null && dialogPreset.value?.apiKeyRequired && provDialog.presetKey !== 'custom'
  if (needKey && !provDialog.form.apiKey) return '请填写 API Key'
  return null
}

async function saveProv() {
  const err = validateProv()
  if (err) {
    ElMessage.warning(err)
    return
  }
  provSaving.value = true
  try {
    const f = provDialog.form
    if (provDialog.editing) {
      await updateProvider(provDialog.editing.id, {
        name: f.name.trim(),
        baseUrl: f.baseUrl.trim(),
        model: f.model.trim(),
        apiKey: f.apiKey || undefined,
        extra: f.extra.trim(),
      })
      ElMessage.success('已保存')
    } else {
      const isLocal = formMode.value === 'local'
      await createProvider({
        kind: provDialog.kind,
        name: f.name.trim(),
        preset: provDialog.presetKey,
        baseUrl: f.baseUrl.trim() || undefined,
        model: f.model.trim() || undefined,
        apiKey: f.apiKey || undefined,
        extra: f.extra.trim(),
      })
      ElMessage.success(isLocal ? '已添加内置 FunASR' : '已添加，点「启用」切换使用')
    }
    provDialog.visible = false
    await loadProviders()
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : '保存失败')
  } finally {
    provSaving.value = false
  }
}

async function onEnable(p: ProviderVO) {
  try {
    await enableProvider(p.id)
    ElMessage.success(`已切换：任务将使用「${p.name}」`)
    await loadProviders()
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : '操作失败')
  }
}

async function onRemove(p: ProviderVO) {
  try {
    await ElMessageBox.confirm(
      p.enabled
        ? `删除供应商「${p.name}」？它正在使用中：${
            p.kind === 'asr' ? '语音识别将回退内置 FunASR。' : '总结将停用，直到启用其他供应商。'
          }`
        : `删除供应商「${p.name}」？`,
      '删除供应商',
      { type: 'warning', confirmButtonText: '删除', cancelButtonText: '取消' },
    )
  } catch {
    return
  }
  try {
    await apiDeleteProvider(p.id)
    ElMessage.success('已删除')
    await loadProviders()
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : '删除失败')
  }
}

async function testProv() {
  provTesting.value = true
  provTestResult.value = null
  const f = provDialog.form
  try {
    if (provDialog.editing && !f.apiKey) {
      // 编辑态改了地址/模型但没重填 Key：testProvider(id) 测的是库里已存配置，不是表单当前值。
      // 先确认，避免用户拿「旧配置连通」误判新配置可用
      const stale = provDialog.editing.baseUrl !== f.baseUrl || provDialog.editing.model !== f.model
      if (stale) {
        try {
          await ElMessageBox.confirm(
            '已修改 Base URL/模型但未重填 API Key：本次测试用的是已保存的旧配置，结果不代表新配置可用。建议先保存再测试。仍要继续吗？',
            '测试已存配置',
            { type: 'warning', confirmButtonText: '继续测试', cancelButtonText: '先去保存' },
          )
        } catch {
          return
        }
      }
      provTestResult.value = await testProvider(provDialog.editing.id)
    } else if (provDialog.kind === 'llm') {
      provTestResult.value = await testLlm({ baseUrl: f.baseUrl, model: f.model, apiKey: f.apiKey || undefined })
    } else {
      provTestResult.value = await testAsr({
        baseUrl: f.baseUrl || undefined,
        apiKey: f.apiKey || undefined,
        model: f.model || undefined,
        engine: formMode.value === 'volcano' || formMode.value === 'bailian' ? formMode.value : 'cloud',
      })
    }
  } catch (e) {
    provTestResult.value = { ok: false, message: e instanceof Error ? e.message : '测试失败', latencyMs: 0 }
  } finally {
    provTesting.value = false
  }
}

/** 卡片上直接测试已存配置（服务端用加密存储的 Key 实测） */
const testingId = ref<number | null>(null)

async function testFromCard(p: ProviderVO) {
  if (testingId.value !== null) return
  testingId.value = p.id
  try {
    const r = await testProvider(p.id)
    if (r.ok) {
      ElMessage.success(r.latencyMs > 0 ? `「${p.name}」连通正常（${r.latencyMs}ms）` : `「${p.name}」${r.message}`)
    } else {
      ElMessage.error({ message: `「${p.name}」连通失败：${r.message}`, duration: 8000, showClose: true, grouping: true })
    }
  } catch (e) {
    ElMessage.error({ message: e instanceof Error ? e.message : '测试失败', duration: 8000, showClose: true, grouping: true })
  } finally {
    testingId.value = null
  }
}

/* ---------------- 卡片拖拽排序（大模型 / 语音识别 / 总结模板三列卡片通用） ---------------- */
type CardListKind = 'llm' | 'asr' | 'tpl'
/** 拖动中的卡片（kind + 数组下标），供悬浮样式响应式绑定 */
const cardDrag = ref<{ kind: CardListKind; index: number } | null>(null)

function cardsOf(kind: CardListKind) {
  return kind === 'llm' ? llmProviders : kind === 'asr' ? asrProviders : templates
}

async function persistCardOrder(kind: CardListKind) {
  const ids = cardsOf(kind).value.map((x) => x.id)
  try {
    if (kind === 'tpl') await reorderTemplates(ids)
    else await reorderProviders(kind, ids)
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : '保存顺序失败')
    if (kind === 'tpl') await loadTemplates()
    else await loadProviders()
  }
}

/** 指针事件拖拽（桌面 + 触屏）：把手按下 → 移动 4px 起拖 → 卡片悬浮跟随、占位条实时预览落点 → 松手落库 */
function onGrabDown(e: PointerEvent, kind: CardListKind, index: number) {
  if (e.pointerType === 'mouse' && e.button !== 0) return
  e.preventDefault()
  const card = (e.currentTarget as HTMLElement).closest('.prov-card') as HTMLElement
  const startY = e.clientY
  let active = false
  let baseTop = 0
  let placeholder: HTMLElement | null = null

  const restCards = () =>
    Array.from(card.parentElement!.querySelectorAll(':scope > .prov-card'))
      // 内置模板卡片固定在前、不参与拖拽排序，排除出落点计算（否则自定义卡片的落库下标会被算错）
      .filter((c) => c !== card && !c.classList.contains('prov-builtin')) as HTMLElement[]

  const startDrag = () => {
    active = true
    cardDrag.value = { kind, index }
    const rect = card.getBoundingClientRect()
    baseTop = rect.top
    placeholder = document.createElement('div')
    placeholder.className = 'prov-drop-slot'
    placeholder.style.height = `${rect.height}px`
    card.parentElement!.insertBefore(placeholder, card)
    card.style.left = `${rect.left}px`
    card.style.width = `${rect.width}px`
    card.style.top = `${rect.top}px`
  }

  const move = (ev: PointerEvent) => {
    if (!active) {
      if (Math.abs(ev.clientY - startY) < 4) return
      startDrag()
    }
    ev.preventDefault()
    card.style.top = `${baseTop + (ev.clientY - startY)}px`
    // 拖到滚动容器边缘时自动滚动
    const scroller = card.closest('.page-scroll') as HTMLElement | null
    if (scroller) {
      const sr = scroller.getBoundingClientRect()
      if (ev.clientY < sr.top + 56) scroller.scrollTop -= 10
      else if (ev.clientY > sr.bottom - 56) scroller.scrollTop += 10
    }
    // 落点预览：指针越过哪张剩余卡片的中点，占位条就移到它前面（越过最后一张中点则移到末尾）
    const rest = restCards()
    let drop = rest.length
    for (let i = 0; i < rest.length; i++) {
      const r = rest[i].getBoundingClientRect()
      if (ev.clientY < r.top + r.height / 2) {
        drop = i
        break
      }
    }
    const before = rest[drop]
    if (before) {
      if (placeholder!.nextElementSibling !== before) card.parentElement!.insertBefore(placeholder!, before)
    } else if (rest.length && placeholder!.previousElementSibling !== rest[rest.length - 1]) {
      rest[rest.length - 1].after(placeholder!)
    }
  }

  const finish = (commit: boolean) => {
    window.removeEventListener('pointermove', move)
    window.removeEventListener('pointerup', onUp)
    window.removeEventListener('pointercancel', onCancel)
    if (active) {
      // 落库下标 = 占位条之前剩余卡片的张数
      const rest = restCards()
      let toIdx = rest.length
      for (let i = 0; i < rest.length; i++) {
        if (rest[i].compareDocumentPosition(placeholder!) & Node.DOCUMENT_POSITION_PRECEDING) {
          toIdx = i
          break
        }
      }
      card.style.left = card.style.top = card.style.width = ''
      placeholder?.remove()
      placeholder = null
      if (commit && toIdx !== index) {
        // 同一响应式数组，仅按公共字段视图操作以通过联合类型检查
        const arr = cardsOf(kind).value as unknown as { id: number }[]
        const [item] = arr.splice(index, 1)
        arr.splice(toIdx, 0, item)
        persistCardOrder(kind)
      }
    }
    cardDrag.value = null
  }
  const onUp = () => finish(true)
  const onCancel = () => finish(false)
  window.addEventListener('pointermove', move)
  window.addEventListener('pointerup', onUp)
  window.addEventListener('pointercancel', onCancel)
}

/* 卡片头像/副标题 */
function avatarStyle(kind: ProviderKind, p: ProviderVO) {
  const a = avatarOf(kind, p.preset, p.name)
  return { background: `${a.color}1A`, color: a.color, border: `1px solid ${a.color}40` }
}
function avatarGlyph(kind: ProviderKind, p: ProviderVO) {
  return avatarOf(kind, p.preset, p.name).glyph
}
function subtitleOf(kind: ProviderKind, p: ProviderVO): string {
  if (kind === 'asr' && p.preset === 'local') return '本地转写 · 免费 · 无需配置'
  if (kind === 'asr' && p.preset === 'bailian' && p.baseUrl) {
    return `${p.baseUrl.replace(/\/compatible-mode\/v1\/?$/, '')} · 百炼原生接口（自动切片）`
  }
  if (p.baseUrl) return p.baseUrl
  if (kind === 'asr' && p.preset === 'volcano') return 'Plan 专属端点（默认）'
  return p.model || '—'
}
function canDelete(p: ProviderVO): boolean {
  return !(p.kind === 'asr' && p.preset === 'local')
}

/* ---------------- Cookie管理（2026-11-20 卡片化改版）：六平台卡片 + 扫码登录（B站）/粘贴导入/自检/有效期元数据 ---------------- */
const cookieCards = ref<CookieCardVO[]>([])
const checkingId = ref('')

/** 粘贴导入弹窗顶部各平台说明（沿用旧版说明文案） */
const CK_TIPS: Record<string, string> = {
  bilibili:
    'B站充电视频需账号已充电对应 UP 主。获取：登录 bilibili.com → F12 → Network → 复制 Cookie 请求头，或用「Get cookies.txt」扩展导出。',
  douyin: '抖音解析已走移动端接口，通常无需 Cookie；此处仅作备用。',
  youtube:
    '通常无需 Cookie（服务端自动过 BotGuard 风控）。仅年龄/会员限制视频需要：代理登录 youtube.com 后用「Get cookies.txt LOCALLY」导出，或 F12 → Network 复制 Cookie 请求头。',
  twitter:
    'X（twitter.com）取流需登录态：登录 x.com → F12 → Network 复制 Cookie 请求头，或用「Get cookies.txt LOCALLY」导出。',
  instagram: 'Instagram 取流需登录态：登录 instagram.com → F12 → Network 复制 Cookie 请求头。',
  facebook: 'Facebook 取流需登录态：登录 facebook.com → F12 → Network 复制 Cookie 请求头。',
}
/** saveSettings 请求体里各平台的保存/清除字段名 */
const CK_FIELD: Record<string, string> = {
  bilibili: 'bilibiliCookie', douyin: 'douyinCookie', youtube: 'youtubeCookie',
  twitter: 'twitterCookie', instagram: 'instagramCookie', facebook: 'facebookCookie',
}
const CK_CLEAR: Record<string, string> = {
  bilibili: 'clearBilibiliCookie', douyin: 'clearDouyinCookie', youtube: 'clearYoutubeCookie',
  twitter: 'clearTwitterCookie', instagram: 'clearInstagramCookie', facebook: 'clearFacebookCookie',
}

async function loadCookieCards() {
  try {
    cookieCards.value = await getCookieCards()
  } catch {
    cookieCards.value = []
  }
}

/** 卡片状态：未保存 / 已过期（有效期已过）/ 已失效（最近自检失败）/ 正常 */
function ckState(c: CookieCardVO): 'unsaved' | 'expired' | 'invalid' | 'ok' {
  if (!c.has) return 'unsaved'
  if (c.expiresAt && new Date(c.expiresAt).getTime() < Date.now()) return 'expired'
  if (c.checkedAt && c.checkOk === false) return 'invalid'
  return 'ok'
}
function ckStateLabel(c: CookieCardVO): string {
  return { unsaved: '未保存', expired: '已过期', invalid: '已失效', ok: '正常' }[ckState(c)]
}
function fmtDateTime(v: string | null): string {
  if (!v) return ''
  const d = new Date(v)
  if (isNaN(+d)) return ''
  const p = (n: number) => String(n).padStart(2, '0')
  return `${d.getFullYear()}-${p(d.getMonth() + 1)}-${p(d.getDate())} ${p(d.getHours())}:${p(d.getMinutes())}`
}
function fmtDay(v: string | null): string {
  if (!v) return ''
  const d = new Date(v)
  if (isNaN(+d)) return ''
  const p = (n: number) => String(n).padStart(2, '0')
  return `${d.getFullYear()}-${p(d.getMonth() + 1)}-${p(d.getDate())}`
}

/* ----- 粘贴导入弹窗 ----- */
const importVisible = ref(false)
const importCard = ref<CookieCardVO | null>(null)
const importText = ref('')
const importExpires = ref('')
const importNote = ref('')

function openImport(c: CookieCardVO) {
  importCard.value = c
  importText.value = ''
  importExpires.value = c.expiresAt ? fmtDay(c.expiresAt) : ''
  importNote.value = c.expireNote || ''
  importVisible.value = true
}

async function confirmImport() {
  const c = importCard.value
  const text = importText.value.trim()
  if (!c || !text) return
  try {
    const body: Parameters<typeof saveSettings>[0] = {}
    ;(body as Record<string, unknown>)[CK_FIELD[c.platform]] = text
    await saveSettings(body)
    await saveCookieMeta(c.platform, { expiresAt: importExpires.value || null, expireNote: importNote.value || null })
    ElMessage.success(`${c.name} Cookie 已保存（加密存储）`)
    importVisible.value = false
    await loadCookieCards()
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : '保存失败')
  }
}

/* ----- 扫码登录弹窗（B站）：QR 渲染 + 1.5s 轮询，确认后 Cookie 自动入库 ----- */
const qrVisible = ref(false)
const qrCard = ref<CookieCardVO | null>(null)
const qrImg = ref('')
const qrStateText = ref('')
let qrTicket = ''
let qrTimer: number | undefined

async function openQr(c: CookieCardVO) {
  qrCard.value = c
  qrImg.value = ''
  qrStateText.value = '正在生成二维码…'
  qrVisible.value = true
  try {
    const start = await startCookieQr(c.platform)
    qrTicket = start.ticket
    const QRCode = await import('qrcode')
    qrImg.value = await QRCode.toDataURL(start.qrContent, { width: 220, margin: 1 })
    qrStateText.value = '等待扫码…'
    stopQrTimer()
    qrTimer = window.setInterval(pollQr, 1500)
  } catch (e) {
    qrStateText.value = e instanceof Error ? e.message : '生成二维码失败'
  }
}

async function pollQr() {
  if (!qrTicket) return
  try {
    const st = await pollCookieQr(qrTicket)
    if (st.state === 'confirmed') {
      stopQrTimer()
      qrStateText.value = st.msg || '登录成功，Cookie 已保存'
      ElMessage.success(st.msg || 'Cookie 已保存')
      await loadCookieCards()
      window.setTimeout(() => {
        qrVisible.value = false
      }, 900)
    } else if (st.state === 'expired' || st.state === 'error') {
      stopQrTimer()
      qrStateText.value = st.msg || '登录未完成'
    } else {
      qrStateText.value = st.msg || '等待扫码…'
    }
  } catch {
    /* 瞬时网络错误：下一轮继续 */
  }
}

function stopQrTimer() {
  if (qrTimer) {
    window.clearInterval(qrTimer)
    qrTimer = undefined
  }
}
watch(qrVisible, (v) => {
  if (!v) stopQrTimer()
})
onBeforeUnmount(() => stopQrTimer())

/* ----- 自检 / 删除 ----- */
async function doCheck(c: CookieCardVO) {
  if (checkingId.value) return
  checkingId.value = c.platform
  try {
    const r = await checkCookie(c.platform)
    if (r.ok) ElMessage.success(r.msg)
    else ElMessage.warning(r.msg)
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : '自检失败')
  } finally {
    checkingId.value = ''
    await loadCookieCards()
  }
}

async function removeCookie(c: CookieCardVO) {
  try {
    await ElMessageBox.confirm(
      `确定删除已保存的 ${c.name} Cookie？删除后该平台需要登录态的任务将无法取流。`,
      '删除确认',
      { type: 'warning', confirmButtonText: '删除', cancelButtonText: '取消' },
    )
  } catch {
    return
  }
  try {
    const body: Parameters<typeof saveSettings>[0] = {}
    ;(body as Record<string, unknown>)[CK_CLEAR[c.platform]] = true
    await saveSettings(body)
    ElMessage.success('已删除')
    await loadCookieCards()
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : '操作失败')
  }
}

/* ----- 有效期/过期提示编辑弹窗 ----- */
const metaVisible = ref(false)
const metaCard = ref<CookieCardVO | null>(null)
const metaExpires = ref('')
const metaNote = ref('')

function openMeta(c: CookieCardVO) {
  metaCard.value = c
  metaExpires.value = c.expiresAt ? fmtDay(c.expiresAt) : ''
  metaNote.value = c.expireNote || ''
  metaVisible.value = true
}

async function confirmMeta() {
  const c = metaCard.value
  if (!c) return
  try {
    await saveCookieMeta(c.platform, { expiresAt: metaExpires.value || null, expireNote: metaNote.value || null })
    ElMessage.success('已保存')
    metaVisible.value = false
    await loadCookieCards()
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : '保存失败')
  }
}

/* ---------------- 学习模式：母语 + 播放器设置（单句复读/后台暂停/查词自动发音） ---------------- */
const learn = reactive({
  nativeLang: 'zh' as 'zh' | 'en' | 'ja' | 'ko',
  repeatCount: 0,
  repeatPauseSec: 0,
  pauseHidden: false,
  pronVoice: 'us' as 'us' | 'uk' | 'off',
  /** 词块级高亮（P1，默认开） */
  chunkHints: true,
  /** 整句 IPA（P1，默认关） */
  sentIpa: false,
  /** 词汇表展开自动发音（#12，默认关） */
  vocabAutoPron: false,
})

async function saveLearn() {
  try {
    await saveSettings({
      learnNativeLang: learn.nativeLang,
      learnRepeatCount: learn.repeatCount,
      learnRepeatPauseSec: learn.repeatPauseSec,
      learnPauseHidden: learn.pauseHidden,
      learnPronVoice: learn.pronVoice,
      learnChunkHints: learn.chunkHints,
      learnSentIpa: learn.sentIpa,
      learnVocabAutoPron: learn.vocabAutoPron,
    })
    applyLearnPrefs({ nativeLang: learn.nativeLang, repeatCount: learn.repeatCount, repeatPauseSec: learn.repeatPauseSec, pauseHidden: learn.pauseHidden, pronVoice: learn.pronVoice, chunkHints: learn.chunkHints, sentIpa: learn.sentIpa, vocabAutoPron: learn.vocabAutoPron })
    ElMessage.success('学习模式设置已保存')
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : '保存失败')
  }
}

/* ---------------- 词典库：内置 ECDICT（MIT 可商用）+ 自定义词典上传 ---------------- */
const dicts = ref<DictLibraryVO[]>([])
const dictsLoading = ref(false)
const dictUploading = ref(false)
let dictPollTimer: number | undefined

async function loadDicts() {
  dictsLoading.value = true
  try {
    dicts.value = await listDicts()
    // 有导入中的词典时轮询进度
    if (dicts.value.some((d) => d.status === 'building')) {
      if (dictPollTimer == null) {
        dictPollTimer = window.setInterval(async () => {
          try {
            dicts.value = await listDicts()
            if (!dicts.value.some((d) => d.status === 'building')) {
              window.clearInterval(dictPollTimer)
              dictPollTimer = undefined
            }
          } catch {
            /* 轮询失败下一轮再试 */
          }
        }, 3000)
      }
    } else if (dictPollTimer != null) {
      window.clearInterval(dictPollTimer)
      dictPollTimer = undefined
    }
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : '词典库加载失败')
  } finally {
    dictsLoading.value = false
  }
}

const builtinDict = computed(() => dicts.value.find((d) => d.kind === 'builtin'))
const llmDict = computed(() => dicts.value.find((d) => d.kind === 'llm'))

async function onDownloadBuiltin() {
  try {
    await downloadBuiltinDict()
    ElMessage.success('内置词典开始下载导入（ECDICT 约 77 万词，需几分钟），完成后自动可用')
    await loadDicts()
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : '下载失败')
  }
}

async function onGenerateLlmDict() {
  try {
    await generateLlmDict()
    ElMessage.success('LLM 英汉词典开始生成（为缺音标单词补齐英美音标，预计数小时），可离开页面，进度在本页自动刷新')
    await loadDicts()
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : '生成启动失败')
  }
}

async function onUploadDict(opts: { file: File }) {
  if (dictUploading.value) return
  dictUploading.value = true
  try {
    const d = await uploadDict(opts.file)
    ElMessage.success(`词典「${d.name}」导入完成（${d.wordCount} 词）`)
    await loadDicts()
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : '导入失败')
  } finally {
    dictUploading.value = false
  }
}

async function onDictEnabled(d: DictLibraryVO, enabled: boolean) {
  try {
    await setDictEnabled(d.id, enabled)
    d.enabled = enabled
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : '操作失败')
    await loadDicts()
  }
}

async function onDictDefault(d: DictLibraryVO) {
  try {
    await setDictDefault(d.id)
    ElMessage.success(`已将「${d.name}」设为默认词典`)
    await loadDicts()
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : '操作失败')
  }
}

async function onDictDelete(d: DictLibraryVO) {
  try {
    await ElMessageBox.confirm(`删除词典「${d.name}」？删除后该词典不再参与查词。`, '删除词典', { type: 'warning' })
  } catch {
    return
  }
  try {
    await deleteDict(d.id)
    await loadDicts()
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : '删除失败')
  }
}

onBeforeUnmount(() => {
  if (dictPollTimer != null) window.clearInterval(dictPollTimer)
})

/* ---------------- 查词/翻译（已并入「学习模式」板块）：来源切换 + 有道智云/百度翻译密钥 ---------------- */
const dict = reactive({
  provider: 'llm' as 'llm' | 'youdao' | 'baidu',
  youdaoKey: '',
  youdaoSecret: '',
  baiduAppId: '',
  baiduSecret: '',
  hasYoudao: false,
  hasBaidu: false,
})

async function saveDictProvider() {
  try {
    await saveSettings({ dictProvider: dict.provider })
    ElMessage.success('查词来源已保存')
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : '保存失败')
  }
}

async function saveYoudaoDict() {
  try {
    await saveSettings({ youdaoKey: dict.youdaoKey.trim() || undefined, youdaoSecret: dict.youdaoSecret || undefined })
    ElMessage.success('有道智云配置已保存（加密存储）')
    dict.youdaoSecret = ''
    await load()
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : '保存失败')
  }
}

async function clearYoudaoDict() {
  try {
    await saveSettings({ clearYoudao: true })
    ElMessage.success('已清除有道智云密钥')
    await load()
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : '操作失败')
  }
}

async function saveBaiduDict() {
  try {
    await saveSettings({ baiduAppId: dict.baiduAppId.trim() || undefined, baiduSecret: dict.baiduSecret || undefined })
    ElMessage.success('百度翻译配置已保存（加密存储）')
    dict.baiduSecret = ''
    await load()
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : '保存失败')
  }
}

async function clearBaiduDict() {
  try {
    await saveSettings({ clearBaidu: true })
    ElMessage.success('已清除百度翻译密钥')
    await load()
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : '操作失败')
  }
}

/** 测试查词：走真实查词链路查一个示例词 */
const dictTesting = ref(false)
const dictTestResult = ref<{ ok: boolean; msg: string } | null>(null)

async function testDict() {
  dictTesting.value = true
  dictTestResult.value = null
  try {
    const r = await lookupWord('meaning')
    const first = r.senses[0]
    dictTestResult.value = {
      ok: true,
      msg: `「${r.word}」：${first ? (first.pos ? first.pos + ' ' : '') + first.def : '（无释义）'}`,
    }
  } catch (e) {
    dictTestResult.value = { ok: false, msg: e instanceof Error ? e.message : '测试失败' }
  } finally {
    dictTesting.value = false
  }
}

/* ---------------- 本地用户（2026-12-15 开源单用户版）：只保留用户名编辑 ---------------- */
const profile = reactive({ nickname: '' })

async function saveNickname() {
  const name = profile.nickname.trim()
  if (!name) {
    ElMessage.error('用户名不能为空')
    return
  }
  try {
    const u = await updateMe(name)
    auth.setUser(u)
    profile.nickname = u.nickname || name
    ElMessage.success('用户名已更新')
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : '更新失败')
  }
}

/* ---------------- 总结模板：自定义模板 CRUD（默认五段模板/内置灵活总结为固定选项） ---------------- */
const templates = ref<SummaryTemplateVO[]>([])
// 内置模板（默认模板 id=0 / 内容总结 id=-2 / 灵活总结 id=-1）：结构文案可修改（覆盖存服务端），名称固定不可删除
const builtinTpls = ref<SummaryTemplateVO[]>([])
const tplDialogVisible = ref(false)
const tplSaving = ref(false)
const tplEditing = ref<SummaryTemplateVO | null>(null) // null=新建，否则为编辑目标
const tplForm = reactive({ name: '', content: '' })

const TPL_PLACEHOLDER = `在此编写总结的结构要求，例如：

## 一句话主题
## 核心观点（3~6 条）
## 术语与概念（逐条解释）
## 金句摘录（逐字摘自原文）

要求：面向「英语学习复盘」场景，突出可复用的表达和例句。`

const TPL_COLORS = ['#409eff', '#f56c6c', '#e6a23c', '#67c23a', '#7b5cff', '#14b8a6', '#f55036']
function tplAvatar(t: SummaryTemplateVO, i: number) {
  const color = TPL_COLORS[i % TPL_COLORS.length]
  return {
    style: { background: `${color}1A`, color, border: `1px solid ${color}40` },
    glyph: t.name.trim().charAt(0) || '模',
  }
}

async function loadTemplates() {
  try {
    const list = await listTemplates(true)
    builtinTpls.value = list.filter((t) => t.builtin)
    templates.value = list.filter((t) => !t.builtin)
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : '加载模板失败')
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
    ElMessage.warning('请填写模板名')
    return
  }
  if (!tplForm.content.trim()) {
    ElMessage.warning('请填写模板内容')
    return
  }
  tplSaving.value = true
  try {
    if (editing) {
      // 内置模板：名称固定原样回传（服务端忽略），仅结构文案存覆盖
      await updateTemplate(editing.id, tplForm.name, tplForm.content)
      ElMessage.success(editing.builtin ? '内置模板已保存，新生成的总结即生效' : '模板已更新')
    } else {
      await createTemplate(tplForm.name, tplForm.content)
      ElMessage.success('模板已创建')
    }
    tplDialogVisible.value = false
    await loadTemplates()
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : '保存失败')
  } finally {
    tplSaving.value = false
  }
}

/** 内置模板恢复默认：清除服务端的结构文案覆盖，还原内置文案 */
async function resetTpl(t: SummaryTemplateVO) {
  try {
    await ElMessageBox.confirm(
      `恢复内置模板「${t.name}」的默认文案？当前修改将被清除，恢复后新生成的总结按内置结构输出。`,
      '恢复默认模板',
      { type: 'warning', confirmButtonText: '恢复默认', cancelButtonText: '取消' },
    )
  } catch {
    return
  }
  try {
    await deleteTemplate(t.id)
    ElMessage.success('已恢复内置文案')
    await loadTemplates()
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : '恢复失败')
  }
}

async function removeTpl(t: SummaryTemplateVO) {
  try {
    await ElMessageBox.confirm(
      `删除模板「${t.name}」？使用该模板的已有任务不受影响，但其重新总结时将回退为默认模板。`,
      '删除模板',
      { type: 'warning', confirmButtonText: '删除', cancelButtonText: '取消' },
    )
  } catch {
    return
  }
  try {
    await deleteTemplate(t.id)
    ElMessage.success('已删除')
    await loadTemplates()
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : '删除失败')
  }
}

async function load() {
  try {
    const s = await getSettings()
    pref.noThinking = s.llmNoThinking
    pref.noSummary = s.noSummary
    pref.regenOldHintOff = s.regenOldHintOff
    pref.bilingualSubAuto = s.bilingualSubAuto
    pref.summaryTsMode = s.summaryTsMode === 'range' ? 'range' : 'point'
    pref.regenClearLearn = s.regenClearLearn
    pref.regenClearPrompt = s.regenClearPrompt
    pref.subBilingualLink = s.subBilingualLink !== false
    pref.speakerDiarization = s.speakerDiarization === true
    pref.chunkAnnotation = s.chunkAnnotation !== false
    pref.punctPreferAsr = s.punctPreferAsr === true
    settings.aiPersona = s.aiPersona ?? null
    settings.followBackfill = s.followBackfill && s.followBackfill > 0 ? s.followBackfill : 10
    personaDraft.value = s.aiPersona ?? ''
    void loadMemories()
    subPrefs.link = pref.subBilingualLink
    mediaRootsText.value = s.localMediaRoots || 'D:\\Videos'
    await loadCookieCards()
    dict.provider = s.dictProvider ?? 'llm'
    dict.hasYoudao = s.hasYoudao
    dict.hasBaidu = s.hasBaidu
    learn.nativeLang = s.learnNativeLang || 'zh'
    learn.repeatCount = s.learnRepeatCount ?? 0
    learn.pauseHidden = !!s.learnPauseHidden
    learn.pronVoice = s.learnPronVoice || 'us'
    learn.repeatPauseSec = s.learnRepeatPauseSec ?? 0
    learn.chunkHints = s.learnChunkHints !== false
    learn.sentIpa = !!s.learnSentIpa
    learn.vocabAutoPron = !!s.learnVocabAutoPron
    applyLearnPrefs({ nativeLang: learn.nativeLang, repeatCount: learn.repeatCount, repeatPauseSec: learn.repeatPauseSec, pauseHidden: learn.pauseHidden, pronVoice: learn.pronVoice, chunkHints: learn.chunkHints, sentIpa: learn.sentIpa, vocabAutoPron: learn.vocabAutoPron })
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : '加载设置失败')
  }
}

/* ---------------- 使用指南（图文折叠面板） ---------------- */
/** 默认展开「配置大模型」：首次使用最关键的一步 */
const guideOpen = ref<string[]>(['llm'])
/** 2026-12-14 设置页瘦身：常规「高级设置」/ 下载「导出默认值」/ 大模型「高级选项」三个折叠默认收起 */
const advOpen = ref(false)
const dlAdvOpen = ref(false)
const llmAdvOpen = ref(false)
/** 是否有订阅：控制「工作台显示订阅任务 / 自动检查 / 回填条数」三项是否显示（没有订阅时整组无意义） */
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
  if (activeTab.value === 'asr') {
    void refreshAsrExt()
    startAsrExtPoll()
  }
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
      <span class="muted">设置</span>
      <div style="flex: 1" />
      <!-- 2026-12-08「从哪进回哪」：从频道页/笔记/生词等进来时按来源回，文案随来源（频道取创作者名） -->
      <el-button text @click="goBack">← 返回{{ backLabelOf(backTo) || '工作台' }}</el-button>
    </div>

    <div class="page-scroll hide-scrollbar">
      <div class="page" style="max-width: 860px">
      <el-tabs v-model="activeTab">
        <!-- 常规：本地用户 / 主题 / 界面模式 / 工作台显示偏好 + 重新生成行为 / 双语关联 -->
        <el-tab-pane label="常规" name="general">
          <h3 class="set-group-title">本地用户</h3>
          <div class="panel pref-panel pref-panel-group" style="margin-bottom: 16px">
            <div class="pref-row">
              <div class="pref-text">
                <div class="pref-title">用户名</div>
                <div class="pref-desc">显示在顶栏账号菜单里；开源自托管单用户，仅本机保存。</div>
              </div>
              <div style="display: flex; gap: 8px">
                <el-input v-model="profile.nickname" maxlength="32" style="width: 180px" @keyup.enter="saveNickname" />
                <el-button @click="saveNickname">保存</el-button>
              </div>
            </div>
          </div>
          <h3 class="set-group-title">外观与界面</h3>
          <div class="panel pref-panel pref-panel-group">
            <div class="pref-row">
              <div class="pref-text">
                <div class="pref-title">主题模式</div>
                <div class="pref-desc">选择浅色、深色或跟随系统主题，全站即时生效（总结、导图、播放器均已适配暗色）。</div>
              </div>
              <el-select v-model="theme.mode" style="width: 150px" aria-label="主题模式">
                <template #prefix>
                  <el-icon><component :is="themeIcon" /></el-icon>
                </template>
                <el-option v-for="m in themeModes" :key="m.value" :label="m.label" :value="m.value" />
              </el-select>
            </div>
            <!-- 界面模式全角色可见（2026-11-15）：笔记页适配简洁模式后，买家侧该项也有作用面（账号菜单里的笔记页） -->
            <div class="pref-row">
              <div class="pref-text">
                <div class="pref-title">界面模式</div>
                <div class="pref-desc">简洁模式下点卡片直接打开；卡片右键菜单（手机长按后松手）正常 / 简洁模式都可用；长按拖动排序不受影响。作用于工作台与笔记页。</div>
              </div>
              <el-select v-model="uiPrefs.compact" style="width: 150px" aria-label="界面模式">
                <el-option label="正常模式" :value="false" />
                <el-option label="简洁模式" :value="true" />
              </el-select>
            </div>
            <!-- 继续学习面板默认态设置已于 2026-12-14 删除：页面内点标题行即可展开/收起，无需单独偏好 -->
            <!-- 修改默认布局（2026-12-05-9/-10/-17 用户需求）：点击进入播放器页内编辑默认版式；
                 2026-12-05-17 用户正名：「修改页面布局」准确说是「修改默认布局」= 重置布局后的样子；
                 手机端不显示入口（布局编辑依赖抓手/分隔条拖拽，触屏不便） -->
            <div class="pref-row desktop-only">
              <div class="pref-text">
                <div class="pref-title">修改默认布局</div>
                <div class="pref-desc">
                  设定播放器「重置布局」恢复到的版式（左上 / 左下 / 右列各放哪个板块，含拖出的列宽行高）。
                  当前：{{ layoutSummary }}<template v-if="!layoutIsFactory">（已自定义）</template>
                </div>
              </div>
              <el-button @click="goEditLayout">修改默认布局</el-button>
            </div>
          </div>

          <h3 class="set-group-title">卡片与筛选</h3>
          <div class="panel pref-panel pref-panel-group">
            <!-- 卡片时间（2026-12-08 用户需求；2026-12-11 拆两组独立设置） -->
            <div class="pref-row">
              <div class="pref-text">
                <div class="pref-title">工作台卡片时间</div>
                <div class="pref-desc">
                  <b>工作台（普通模式）</b>任务卡片上显示哪个时间：<b>视频发布时间</b>（默认，这条内容在平台上发布的时刻）或<b>任务创建时间</b>（你把它抓进库里的时刻）。
                  排序下拉选「按时间」时也按同一口径排序。未采集到发布时间的视频（本地上传、部分站点不提供、老任务）自动显示任务创建时间，悬停可看到具体是哪种。
                </div>
              </div>
              <el-select v-model="uiPrefs.cardTimeMode" style="width: 170px" aria-label="工作台卡片时间">
                <el-option label="视频发布时间" value="published" />
                <el-option label="任务创建时间" value="created" />
              </el-select>
            </div>
            <div class="pref-row">
              <div class="pref-text">
                <div class="pref-title">订阅 / 创作者视频页卡片时间</div>
                <div class="pref-desc">
                  控制<b>订阅页「动态」新视频卡片</b>与<b>创作者视频页（频道页）任务卡片/回填历史行</b>的时间口径，与工作台独立设置。
                  <b>视频发布时间</b>=平台上的投稿时刻（缺失时回退发现/入库时间并标注「发现于」）；<b>任务/发现时间</b>=订阅检查发现或任务创建的入库时刻。频道页按时间排序也跟随此口径。
                </div>
              </div>
              <el-select v-model="uiPrefs.cardTimeModeFollow" style="width: 170px" aria-label="订阅与创作者视频页卡片时间">
                <el-option label="视频发布时间" value="published" />
                <el-option label="创建 / 发现时间" value="created" />
              </el-select>
            </div>
            <!-- 存量发布时间回填（2026-12-08）：老任务没采集发布时间，卡片会回退显示创建时间；给个一键补。
                 2026-12-11：两组任一口径为「视频发布时间」时都显示该入口。 -->
            <div v-if="(uiPrefs.cardTimeMode === 'published' || uiPrefs.cardTimeModeFollow === 'published')" class="pref-row">
              <div class="pref-text">
                <div class="pref-title">补全历史视频的发布时间</div>
                <div class="pref-desc">
                  早期创建的任务没有采集平台发布时间，卡片上会暂时显示任务创建时间。点按钮按平台补查（每次最多 20 条，可反复点；
                  本地视频与平台不提供发布时间的站点会跳过）。
                </div>
              </div>
              <el-button :loading="backfillingPub" @click="onBackfillPublishedAt">
                {{ backfillingPub ? (pubBackfillMsg || '补全中…') : '补全 20 条' }}
              </el-button>
            </div>
            <!-- 生成时选择总结模板 / 任务状态提示 / 卡片显示分类标签 / 分类显示卡片数量 已移入页尾「高级设置」折叠（2026-12-14） -->
            <!-- 显示筛选器（2026-12-08 用户需求，默认关）：全局总闸，作用于工作台 / 订阅创作者页 / 笔记页 -->
            <div class="pref-row">
              <div class="pref-text">
                <div class="pref-title">显示筛选器</div>
                <div class="pref-desc">
                  控制工作台、订阅创作者视频页（频道页）与「笔记」页的筛选控件。默认关闭：只显示三视图切换、管理入口、搜索框与任务计数，状态下拉 / 分类 / 排序 / 难度筛选全部隐藏，列表更干净。
                  开启后这四处控件恢复显示。开关只影响显示，不会改动任何笔记数据。
                </div>
              </div>
              <el-switch v-model="uiPrefs.showFilters" />
            </div>
            <!-- 难度显示（2026-12-14 用户要求合并旧「卡片显示难度」总开关 + 「难度等级」）：
                 不展示=旧总开关关（卡片不显示难度徽标、筛选弹层隐藏难度档，只留语言/时长/平台）；
                 其余三档=旧总开关开 + 对应展示口径。一个下拉即全部口径，避免两个 off 语义重复。 -->
            <div class="pref-row">
              <div class="pref-text">
                <div class="pref-title">难度显示</div>
                <div class="pref-desc">工作台与素材库卡片难度徽标 + 难度筛选弹层的唯一口径：不展示（卡片无难度、筛选弹层只留语言/时长/平台档）/ 星级（★★★★☆）/ 难度白话（四六级~考研，默认）/ CEFR 等级（A1~C2 国际标准，纯语言难度口径——时长不参与定级，选时长用筛选弹层的时长档）。</div>
              </div>
              <el-select v-model="uiPrefs.levelDisplay" style="width: 150px" aria-label="难度显示">
                <el-option label="不展示" value="off" />
                <el-option label="星级" value="star" />
                <el-option label="难度" value="plain" />
                <el-option label="CEFR 等级" value="cefr" />
              </el-select>
            </div>
            <div class="pref-row">
              <div class="pref-text">
                <div class="pref-title">显示已归档</div>
                <div class="pref-desc">在工作台列表中包含已归档的笔记。</div>
              </div>
              <el-switch v-model="uiPrefs.showArchived" />
            </div>
            <div class="pref-row">
              <div class="pref-text">
                <div class="pref-title">显示分组</div>
                <div class="pref-desc">关闭后隐藏分组卡，所有笔记平铺展示。</div>
              </div>
              <el-switch v-model="uiPrefs.showGroups" />
            </div>
          </div>

          <h3 class="set-group-title">视频与字幕</h3>
          <div class="panel pref-panel pref-panel-group">
            <div class="pref-row">
              <div class="pref-text">
                <div class="pref-title">字幕显示说话人提示</div>
                <div class="pref-desc">
                  区分了说话人的视频（设置→大模型「转写说话人分离」）在文稿、文章、全屏板块和笔记页显示
                  「说话人N」；只有一位说话人不显示。PDF 导出有独立开关，不受此项控制。
                </div>
              </div>
              <el-switch v-model="uiPrefs.speakerHints" />
            </div>
            <!-- 文字大小（2026-11-15）：字幕（主/副行）与总结正文缩放 + 实时预览 + 重置；用户场景同样可用 -->
            <div class="pref-row">
              <div class="pref-text">
                <div class="pref-title">文字大小</div>
                <div class="pref-desc">调整视频字幕（主/副字幕）、文稿字幕与总结正文的显示大小，下方预览实时查看效果；「重置」恢复默认大小。设置立即生效并自动保存。</div>
              </div>
              <el-button size="small" @click="resetTextScale">重置</el-button>
            </div>
            <div class="text-size-panel">
              <div class="ts-row">
                <span class="ts-label">字幕</span>
                <el-slider v-model="uiPrefs.textScaleSub" :min="0.7" :max="1.6" :step="0.05" class="ts-slider" />
                <span class="ts-val">{{ Math.round(uiPrefs.textScaleSub * 100) }}%</span>
              </div>
              <div class="ts-sub-preview" :style="{ fontSize: 16 * uiPrefs.textScaleSub + 'px' }">
                <span class="ts-main-line">这是字幕预览 Subtitle preview</span>
                <span class="ts-sec-line">这是副字幕（译文）预览 Translation preview</span>
              </div>
              <div class="ts-row">
                <span class="ts-label">文稿</span>
                <el-slider v-model="uiPrefs.textScaleTranscript" :min="0.7" :max="1.6" :step="0.05" class="ts-slider" />
                <span class="ts-val">{{ Math.round(uiPrefs.textScaleTranscript * 100) }}%</span>
              </div>
              <div class="ts-tx-preview" :style="{ fontSize: 13.5 * uiPrefs.textScaleTranscript + 'px' }">
                <span class="ts-tx-time">0:12</span>
                <span class="ts-tx-text">This is the transcript preview 文稿字幕预览句子。</span>
              </div>
              <div class="ts-row">
                <span class="ts-label">总结</span>
                <el-slider v-model="uiPrefs.textScaleSummary" :min="0.7" :max="1.6" :step="0.05" class="ts-slider" />
                <span class="ts-val">{{ Math.round(uiPrefs.textScaleSummary * 100) }}%</span>
              </div>
              <div class="ts-sum-preview" :style="{ fontSize: 14 * uiPrefs.textScaleSummary + 'px' }">
                <div class="ts-sum-h">核心观点</div>
                <p>物理是法则，其他一切只是建议；第一性原理思维要求质疑所有假设，触及可能性极限。</p>
              </div>
            </div>
          </div>

          <h3 class="set-group-title">工作台交互</h3>
          <div class="panel pref-panel pref-panel-group">
            <!-- 点击链接输入框自动粘贴（2026-12-14 用户需求，默认开）：工作台创建框 + 订阅页粘贴框统一控制 -->
            <div class="pref-row">
              <div class="pref-text">
                <div class="pref-title">点击链接输入框自动粘贴</div>
                <div class="pref-desc">
                  开启（默认）时，点工作台「创建任务」的链接输入框或订阅页顶部的粘贴框，会自动读取剪贴板并填入其中的链接（分享文本里的标题、推广语会被过滤）。
                  关闭后点击输入框只聚焦、不读剪贴板；手动粘贴（Ctrl+V / 长按粘贴）不受影响，仍会自动只保留链接。
                </div>
              </div>
              <el-switch v-model="uiPrefs.autoPasteLink" />
            </div>
            <div class="pref-row">
              <div class="pref-text">
                <div class="pref-title">拖动提示</div>
                <div class="pref-desc">工作台拖动卡片时显示顶部提示条（拖动模式说明 + 「松开 → 移入分组/新建分组」等落点提示）；关闭后拖动不再显示任何提示。</div>
              </div>
              <el-switch v-model="uiPrefs.dragHint" />
            </div>
            <!-- 拖动建组命名 / 记住窗口大小 已移入页尾「高级设置」折叠（2026-12-14） -->
            <div class="pref-row">
              <div class="pref-text">
                <div class="pref-title">解散分组前确认</div>
                <div class="pref-desc">解散分组（分组删除，组内笔记移出到上一层、不会被删除）前弹窗确认；关闭后点击直接执行。</div>
              </div>
              <el-switch v-model="uiPrefs.groupDisbandConfirm" />
            </div>
            <div class="pref-row">
              <div class="pref-text">
                <div class="pref-title">删除分组前确认</div>
                <div class="pref-desc">删除分组（组内全部子分组与笔记一并永久删除、不可恢复）前弹窗确认；关闭后点击直接执行。</div>
              </div>
              <el-switch v-model="uiPrefs.groupDeleteConfirm" />
            </div>
          </div>

          <h3 class="set-group-title">重新生成</h3>
          <div class="panel pref-panel pref-panel-group">
            <div class="pref-row">
              <div class="pref-text">
                <div class="pref-title">隐藏「重新生成旧内容」提示</div>
                <div class="pref-desc">重新生成期间打开笔记会回显旧内容并显示顶部提示条；开启后不再显示提示条（旧内容照常回显）。</div>
              </div>
              <el-switch v-model="pref.regenOldHintOff" @change="savePrefs" />
            </div>
            <div class="pref-row">
              <div class="pref-text">
                <div class="pref-title">重新生成文稿时清空笔记与收藏</div>
                <div class="pref-desc">重新生成会重建句子边界；开启后该视频的句子收藏与笔记一并清空（关闭则按时间就近重映射到新文稿）。</div>
              </div>
              <el-switch v-model="pref.regenClearLearn" @change="savePrefs" />
            </div>
            <div class="pref-row">
              <div class="pref-text">
                <div class="pref-title">清空前弹窗确认</div>
                <div class="pref-desc">该视频有句子收藏或笔记时，重新生成文稿前弹窗询问是否清空；关闭则按上一项设置直接执行。</div>
              </div>
              <el-switch v-model="pref.regenClearPrompt" @change="savePrefs" />
            </div>
          </div>

          <h3 class="set-group-title">AI 助手与订阅</h3>
          <div class="panel pref-panel pref-panel-group">
            <div class="pref-row">
              <div class="pref-text">
                <div class="pref-title">显示 AI 助手</div>
                <div class="pref-desc">默认开启：页面右下角显示 AI 助手悬浮球（全部员工账号可用）。关闭后悬浮球与面板整体隐藏，重新开启即恢复（会话历史保留）。设备本地偏好，不随账号同步。</div>
              </div>
              <el-switch v-model="uiPrefs.aiAssistant" />
            </div>
            <div class="pref-row">
              <div class="pref-text">
                <div class="pref-title">打开 AI 助手时暂停视频</div>
                <div class="pref-desc">默认开启：在播放器里打开 AI 助手面板时自动暂停视频，关闭面板后恢复播放（与查词/AI 讲解等弹层共用暂停租约，不会被误恢复）。关闭则开合面板不影响播放。</div>
              </div>
              <el-switch v-model="uiPrefs.aiPauseVideo" />
            </div>
            <!-- 回复生成中继续发送消息（2026-12-11 用户需求，默认排队）：
                 对标主流 AI 聊天：排队=等本轮回复结束逐条发送；引导=中断本轮并立即按新指令继续。 -->
            <div class="pref-row">
              <div class="pref-text">
                <div class="pref-title">AI 回复中发送消息</div>
                <div class="pref-desc">
                  当 AI 正在生成回复时，你仍可继续发消息（输入框不再锁定）。两种处理方式：
                  <b>排队发送（默认）</b>=当前回复生成完后，按发送顺序逐条发给 AI，每条都会有完整回复；
                  <b>引导当前回复</b>=立即中断本轮生成（已生成的内容保留），把你的新消息作为下一轮立即发送，
                  让 AI 按新指令继续或调整。排队中的消息会显示「排队中」，引导消息显示「引导中」。
                </div>
              </div>
              <el-select v-model="uiPrefs.aiStreamSendMode" style="width: 170px" aria-label="AI 回复中发送消息">
                <el-option label="排队发送（默认）" value="queue" />
                <el-option label="引导当前回复" value="guide" />
              </el-select>
            </div>
            <!-- 显示 AI 回复提示（2026-12-13 用户需求，默认开）：AI 回复生成中，输入区上方那行说明。
                 关掉只隐藏提示文案，排队/引导的行为不变。账号级同步。 -->
            <div class="pref-row">
              <div class="pref-text">
                <div class="pref-title">显示 AI 回复提示</div>
                <div class="pref-desc">
                  默认开启：AI 正在生成回复时，输入框上方显示一行提示（如「回复生成中：发送会排队，
                  等当前回复结束后按顺序发送」），说明此时发消息会怎么处理。关闭后这行提示不再显示，
                  <b>排队 / 引导的行为本身不变</b>（有排队消息时由队列条自行说明）。
                </div>
              </div>
              <el-switch v-model="uiPrefs.aiStreamHint" aria-label="显示 AI 回复提示" />
            </div>
            <!-- 打开 AI 助手自动聚焦输入框（2026-12-15 用户需求）：电脑端默认开、手机端默认关，两端独立。 -->
            <div class="pref-row">
              <div class="pref-text">
                <div class="pref-title">打开 AI 助手自动聚焦输入框</div>
                <div class="pref-desc">
                  电脑端默认开启：打开面板后输入框立即获得焦点，可直接打字；手机端默认关闭：避免一打开抽屉
                  就弹出软键盘（想直接打字可自行打开）。两端独立设置，账号级同步。
                </div>
              </div>
              <div class="focus-switches">
                <label class="mini-switch">
                  电脑端
                  <el-switch v-model="uiPrefs.aiFocusInputDesktop" size="small" aria-label="电脑端打开 AI 助手自动聚焦输入框" />
                </label>
                <label class="mini-switch">
                  手机端
                  <el-switch v-model="uiPrefs.aiFocusInputMobile" size="small" aria-label="手机端打开 AI 助手自动聚焦输入框" />
                </label>
              </div>
            </div>
            <!-- 工作台显示订阅创作者的任务（2026-12-06 用户需求，默认关）。
                 语义=纯显示开关：关=工作台不显示订阅创作者的任务（订阅页/频道页照常可见），
                 开=与普通任务一起显示。**不改任何数据**——分组/分类/归档/排序全部保留，关了再开回原位置。 -->
            <div v-if="hasSubs" class="pref-row">
              <div class="pref-text">
                <div class="pref-title">工作台显示订阅创作者的任务</div>
                <div class="pref-desc">
                  默认关闭：工作台不显示「已订阅创作者」的视频任务（订阅页与其频道页照常可见）。
                  开启后这些任务会与普通任务一起显示。<b>只影响是否显示，不改动任何数据</b>——
                  已移入分组、设置分类或归档的任务，关闭再开启后仍保持原样。
                  改完回到工作台即可看到效果（无需重启）。
                </div>
              </div>
              <el-switch v-model="uiPrefs.showSubscribedTasks" />
            </div>
            <!-- 进入工作台自动检查订阅动态（2026-12-11 用户需求，默认开）：
                 进工作台时在后台跑一次批量检查，不打断当前操作；有新内容只更新订阅角标。
                 账号级同步（与其它界面偏好一致）。 -->
            <div class="pref-row">
              <div class="pref-text">
                <div class="pref-title">显示订阅动态数量</div>
                <div class="pref-desc">
                  开启（默认）时，工作台顶栏「订阅」图标右上角显示未读新视频数量角标；
                  关闭只隐藏这个数字，订阅页、动态检查与生成流程完全不变。账号级同步。
                </div>
              </div>
              <el-switch v-model="uiPrefs.showFollowBadge" />
            </div>
            <div v-if="hasSubs" class="pref-row">
              <div class="pref-text">
                <div class="pref-title">进入工作台时自动检查订阅动态</div>
                <div class="pref-desc">
                  默认开启：每次进入工作台时在后台检查一次已启用订阅是否有新视频，
                  <b>不打断当前操作</b>，有新内容时只更新顶栏「订阅」角标；
                  服务端有 10 分钟冷却，短时间内重复进入不会重复请求。
                  关闭后只有进入「订阅」页时才检查。
                </div>
              </div>
              <el-switch v-model="uiPrefs.autoCheckFollow" />
            </div>
            <!-- 订阅回填条数（#47 2026-12-05 用户需求，原「关注」已全局改名订阅）：订阅创作者时默认回填最近 N 条 -->
            <div class="pref-row">
              <div class="pref-text">
                <div class="pref-title">订阅回填条数</div>
                <div class="pref-desc">订阅创作者或点「回填」时，默认拉取创作者最近多少条视频到「订阅」收件箱（订阅本身只探测更新，不会自动建任务）。</div>
              </div>
              <el-select
                :model-value="settings.followBackfill"
                style="width: 150px"
                aria-label="订阅回填条数"
                @update:model-value="saveFollowBackfill"
              >
                <el-option :value="10" label="最近 10 条（默认）" />
                <el-option :value="20" label="最近 20 条" />
                <el-option :value="30" label="最近 30 条" />
                <el-option :value="50" label="最近 50 条" />
              </el-select>
            </div>
          </div>

          <!-- 高级设置（2026-12-14 用户要求：低频选项折叠，默认收起；功能不删） -->
          <h3 class="set-group-title adv-title" @click="advOpen = !advOpen">
            <span>高级设置</span>
            <span class="adv-sub">{{ advOpen ? '收起低频选项' : '低频选项：拖动建组命名 / 窗口尺寸记忆 / 卡片小标签 / 状态提示 / 模板选择' }}</span>
            <el-icon class="adv-arrow" :class="{ open: advOpen }"><ArrowDown /></el-icon>
          </h3>
          <div v-show="advOpen" class="panel pref-panel pref-panel-group">
            <!-- 生成时选择总结模板（2026-12-08） -->
            <div class="pref-row">
              <div class="pref-text">
                <div class="pref-title">生成时选择总结模板</div>
                <div class="pref-desc">
                  开启后，在「订阅 → 动态」和「创作者频道页 → 回填的历史视频」点「生成」，会先弹出面板选总结模板（默认模板 / 内容总结 / 灵活总结 / 自定义），选定后再建任务；
                  关（默认）则沿用<b>工作台左侧当前选中的模板</b>生成（没选过就是默认模板）。批量生成时弹一次，对整批生效。
                </div>
              </div>
              <el-switch v-model="uiPrefs.followTemplatePick" />
            </div>
            <div class="pref-row">
              <div class="pref-text">
                <div class="pref-title">拖动建组时弹窗命名</div>
                <div class="pref-desc">关闭（默认）=把一张笔记拖到另一张上即按自动名（新建分组/新建分组2…）建组，不弹任何面板；开启=松手后弹出命名面板（预填自动名可改名，取消则不建组）。组内拖拽建子分组同样适用。</div>
              </div>
              <el-switch v-model="uiPrefs.dragGroupPrompt" />
            </div>
            <div class="pref-row">
              <div class="pref-text">
                <div class="pref-title">记住手动调整的窗口大小</div>
                <div class="pref-desc">弹窗（句笔记/AI 讲解/历史版本/分类·分组管理等）支持拖边缘调整宽高；关闭=每次按默认尺寸打开，开启=按弹窗分别记住你调整后的宽高。</div>
              </div>
              <el-switch v-model="uiPrefs.dialogResizeRemember" />
            </div>
            <div class="pref-row">
              <div class="pref-text">
                <div class="pref-title">卡片显示分类标签</div>
                <div class="pref-desc">工作台图文视图卡片封面右下角显示任务分类标签；关闭后不显示。</div>
              </div>
              <el-switch v-model="uiPrefs.showCatTag" />
            </div>
            <div class="pref-row">
              <div class="pref-text">
                <div class="pref-title">分类显示卡片数量</div>
                <div class="pref-desc">开启后工作台「分类」下拉里每个分类后面显示对应的笔记卡片数量（如「英文 (86)」「未分类 (182)」）；关闭（默认）只显示分类名，下拉更清爽。</div>
              </div>
              <el-switch v-model="uiPrefs.catCounts" />
            </div>
            <div class="pref-row">
              <div class="pref-text">
                <div class="pref-title">任务状态提示</div>
                <div class="pref-desc">在卡片右上角显示「已完成」等静态任务状态；处理中/失败的进度提示不受此开关限制恒显（列表/图文视图带百分比与步骤详情）。切换界面模式时带出对应默认值（正常=开 / 简洁=关）。</div>
              </div>
              <el-switch v-model="uiPrefs.statusTag" />
            </div>
          </div>
        </el-tab-pane>
        <!-- 大模型 -->
        <el-tab-pane label="大模型" name="llm">
          <!-- 2026-12-06 整理：本页签原为「供应商 → 一堆开关 → 媒体库目录 → AI 对话卡 → 人设 → 记忆」
               六块平铺；媒体库目录已移到「下载设置」（它是磁盘路径，与模型无关）。
               现按「总结与转写用的模型 / 任务行为开关 / AI 助手」三块分组。 -->
          <h3 class="set-group-title" style="margin-top: 4px">总结与转写使用的模型</h3>
          <div class="list-head">
            <h3 style="margin: 0">供应商（{{ llmProviders.length }}）</h3>
            <el-button type="primary" round :icon="Plus" @click="openAdd('llm')">添加供应商</el-button>
          </div>
          <p class="muted" style="margin: 4px 0 14px; font-size: 13px">
            总结使用「使用中」的供应商，支持任意 OpenAI 兼容接口；拖动卡片左侧 <b>⠿</b> 可调整顺序。
          </p>

          <div v-if="!llmProviders.length" class="empty-card">
            还没有大模型供应商——点击右上角「添加供应商」，选择预设（火山方舟 / DeepSeek / 通义千问…）或自定义。
          </div>

          <div
            v-for="(p, i) in llmProviders"
            :key="p.id"
            class="prov-card"
            :class="{ active: p.enabled, 'prov-drag-float': cardDrag?.kind === 'llm' && cardDrag.index === i }"
          >
            <span class="drag-handle" title="拖动调整顺序" @pointerdown="onGrabDown($event, 'llm', i)">⠿</span>
            <div class="avatar" :style="avatarStyle('llm', p)">{{ avatarGlyph('llm', p) }}</div>
            <div class="prov-main">
              <div class="prov-name">
                {{ p.name }}
                <el-tag v-if="p.enabled" type="primary" size="small" effect="light" round>使用中</el-tag>
              </div>
              <div class="prov-sub">{{ subtitleOf('llm', p) }}</div>
            </div>
            <div class="prov-actions">
              <el-button v-if="!p.enabled" type="primary" round :icon="VideoPlay" @click="onEnable(p)">
                启用
              </el-button>
              <el-button circle text :icon="Connection" title="测试连通性" :loading="testingId === p.id" @click="testFromCard(p)" />
              <el-button circle text :icon="Edit" title="编辑" @click="openEdit(p)" />
              <el-button circle text :icon="CopyDocument" title="复制" @click="openCopy(p)" />
              <el-button circle text :icon="Delete" title="删除" @click="onRemove(p)" />
            </div>
          </div>

          <h3 class="set-group-title">任务行为开关</h3>
          <div class="opts-card">
            <div class="opt-row">
              <div style="flex: 1">
                <div class="opt-title">关闭深度思考</div>
                <div class="opt-desc">
                  思考模型（doubao-seed / Coding Plan 等）适用：关闭后不再长时间推理，总结更快；
                  模型不支持该参数时自动回退
                </div>
              </div>
              <el-switch v-model="pref.noThinking" @change="savePrefs" />
            </div>
            <div class="opt-row" style="border-top: 1px solid var(--el-border-color-lighter)">
              <div style="flex: 1">
                <div class="opt-title">生成总结</div>
                <div class="opt-desc">任务正常调用大模型生成总结；关闭后只产出带时间戳的文稿，不调用大模型</div>
              </div>
              <el-switch v-model="genSummary" />
            </div>
            <div class="opt-row" style="border-top: 1px solid var(--el-border-color-lighter)">
              <div style="flex: 1">
                <div class="opt-title">加载双语字幕</div>
                <div class="opt-desc">
                  任务完成时用当前大模型预生成另一语言的字幕译文（按视频语言定目标语言），
                  播放器开双语即秒开；长视频在后台生成，不影响使用
                </div>
              </div>
              <el-switch v-model="pref.bilingualSubAuto" @change="savePrefs" />
            </div>
            <!-- 高级选项折叠（2026-12-15 设置页瘦身）：双语关联 / 文稿标点优先，低频 -->
            <div class="opt-row" style="border-top: 1px solid var(--el-border-color-lighter); cursor: pointer" @click="llmAdvOpen = !llmAdvOpen">
              <div style="flex: 1">
                <div class="opt-title">高级选项</div>
                <div class="opt-desc">双语字幕关联 / 文稿标点优先（低频；默认收起）</div>
              </div>
              <el-icon class="adv-arrow" :class="{ open: llmAdvOpen }"><ArrowDown /></el-icon>
            </div>
            <div v-show="llmAdvOpen" class="opt-row" style="border-top: 1px solid var(--el-border-color-lighter)">
              <div style="flex: 1">
                <div class="opt-title">双语字幕关联</div>
                <div class="opt-desc">
                  「双语字幕」（视频画面）与「文稿双语」（文稿/全屏板块）联动，改一个另一个跟着变；
                  关闭则各自控制。主/副字幕语言始终共享
                </div>
              </div>
              <el-switch :model-value="pref.subBilingualLink" @change="setSubBilingualLink" />
            </div>
            <div v-show="llmAdvOpen" class="opt-row" style="border-top: 1px solid var(--el-border-color-lighter)">
              <div style="flex: 1">
                <div class="opt-title">文稿标点优先</div>
                <div class="opt-desc">
                  平台字幕本身可能不带标点（B站中文 AI 字幕实测全篇没有句读），直接拿来用文稿就是一长串文字。
                  开启后，遇到无标点的平台字幕会跳过它、改走语音识别，文稿自带标点；
                  关闭（默认）则沿用字幕原文，任务秒级完成。只影响之后创建/重新生成文稿的任务
                </div>
              </div>
              <el-switch v-model="pref.punctPreferAsr" @change="savePrefs" />
            </div>
            <div class="opt-row" style="border-top: 1px solid var(--el-border-color-lighter)">
              <div style="flex: 1">
                <div class="opt-title">总结定位时间戳格式</div>
                <div class="opt-desc">
                  要点末尾时间戳的形式：关=单点 [12:34]，开=区间 [12:34-13:20]（点击跳到起点）；
                  旧总结需「重新生成」才生效
                </div>
              </div>
              <el-switch :model-value="pref.summaryTsMode === 'range'" @change="setTsMode" />
            </div>
            <div class="opt-row" style="border-top: 1px solid var(--el-border-color-lighter)">
              <div style="flex: 1">
                <div class="opt-title">转写说话人分离</div>
                <div class="opt-desc">
                  转写时区分不同说话人：逐句显示「说话人N」徽标，总结按发言人归属观点。
                  <b>仅火山 ASR 或本地 FunASR 支持；阿里百炼等其它云端卡不支持</b>。已有任务需重新生成文稿。
                  <span v-if="asrDiarizationReason" style="display: block; margin-top: 4px; color: #e6a23c">
                    {{ asrDiarizationReason }}
                  </span>
                </div>
              </div>
              <el-switch
                v-model="pref.speakerDiarization"
                :disabled="!asrDiarizationSupported"
                :title="asrDiarizationReason"
                @change="savePrefs"
              />
            </div>
            <div class="opt-row" style="border-top: 1px solid var(--el-border-color-lighter)">
              <div style="flex: 1">
                <div class="opt-title">词块标注</div>
                <div class="opt-desc">
                  生成任务与「重新生成」时自动标注值得学习的英文短语（句内分色：蓝=基础搭配/绿=进阶表达/红=高级地道）。
                  关闭后不再自动标注，已有标注仍显示；播放器「设置」里打开「词块标注」时，没有标注的视频会即时补标
                </div>
              </div>
              <el-switch v-model="pref.chunkAnnotation" @change="savePrefs" />
            </div>
          </div>

          <!-- AI 助手（对话）专用卡（2026-11-16 二期）：kind=chat 独立槽位；聊天取卡缺省回退上方 LLM 启用卡 -->
          <h3 class="set-group-title">AI 助手（对话）</h3>
          <div class="list-head">
            <h3 style="margin: 0">对话专用卡（{{ chatProviders.length }}）</h3>
            <el-button type="primary" round :icon="Plus" @click="openAdd('chat')">添加对话卡</el-button>
          </div>
        <p class="muted" style="margin: 4px 0 14px; font-size: 13px">
          AI 助手聊天优先使用这里的卡；未配置时回退上方「使用中」的大模型卡。豆包 seed / deepseek-flash 支持发图，
          联网搜索需按各家文档开通对应服务（方舟=豆包搜索 Custom 版组件 / DeepSeek=web 工具服务）。
        </p>

        <div v-if="!chatProviders.length" class="empty-card">
          未配置对话专用卡——AI 助手将使用上方「使用中」的大模型卡。
        </div>

        <div v-for="p in chatProviders" :key="p.id" class="prov-card" :class="{ active: p.enabled }">
          <div class="avatar" :style="avatarStyle('llm', p)">{{ avatarGlyph('llm', p) }}</div>
          <div class="prov-main">
            <div class="prov-name">
              {{ p.name }}
              <el-tag v-if="p.enabled" type="primary" size="small" effect="light" round>使用中</el-tag>
            </div>
            <div class="prov-sub">{{ subtitleOf('llm', p) }}</div>
          </div>
          <div class="prov-actions">
            <el-button v-if="!p.enabled" type="primary" round :icon="VideoPlay" @click="onEnable(p)">启用</el-button>
            <el-button circle text :icon="Connection" title="测试连通性" :loading="testingId === p.id" @click="testFromCard(p)" />
            <el-button circle text :icon="Edit" title="编辑" @click="openEdit(p)" />
            <el-button circle text :icon="Delete" title="删除" @click="onRemove(p)" />
          </div>
        </div>

          <!-- AI 助手人设（#65 L3 2026-12-04）：账号设置落库，只作用于 AI 助手对话，不影响总结/判级/查词 -->
          <div class="panel pref-panel" style="margin-top: 22px">
            <div class="pref-row" style="align-items: flex-start">
              <div class="pref-text" style="flex: 1">
                <div class="pref-title">AI 助手人设</div>
                <div class="pref-desc">
                  设定 AI 助手的角色与回答风格（如「你是严谨的英语老师，先给结论再给依据，语气克制」）。
                  只作用于 AI 助手对话，不影响总结生成、难度判级、查词与词块。留空=默认口径；上限 2000 字。
                  保存到账号设置，换设备/重新登录后仍生效。
                </div>
              </div>
            </div>
            <el-input
              v-model="personaDraft"
              type="textarea"
              :rows="4"
              maxlength="2000"
              show-word-limit
              placeholder="例如：你是经验丰富的英语教学助理，回答先给结论，再列 1-3 条依据；避免客套话。"
              style="margin-top: 8px"
            />
            <div style="display: flex; gap: 10px; margin-top: 10px; align-items: center">
              <el-button type="primary" :loading="personaSaving" @click="savePersona">保存人设</el-button>
              <el-button :disabled="!personaDraft && !settings.aiPersona" @click="resetPersona">恢复默认</el-button>
              <span class="muted" style="font-size: 12px">{{ personaSavedHint }}</span>
            </div>
          </div>

          <!-- AI 助手长期记忆（#65 P0 2026-12-04）：L2 记忆条目管理 -->
          <div class="panel pref-panel" style="margin-top: 18px">
            <div class="pref-row" style="align-items: flex-start">
              <div class="pref-text" style="flex: 1">
                <div class="pref-title">AI 助手长期记忆（{{ memories.length }}/200）</div>
                <div class="pref-desc">
                  对话中说「记住：…」时 AI 会把这句偏好/事实存为长期记忆，以后所有对话都带着它（不需重复说）。
                  这里可查看、编辑、删除；全局记忆对所有页面生效，task:/page: 记忆只在对应视频/页面生效。
                </div>
              </div>
              <el-button :loading="memLoading" @click="loadMemories">刷新</el-button>
              <el-button type="danger" text :disabled="!memories.length" @click="clearAllMemories">清空全部</el-button>
            </div>
            <el-empty v-if="!memLoading && !memories.length" description="还没有记忆。在 AI 助手里说「记住：以后回答控制在 3 行内」试试。" :image-size="56" />
            <div v-for="m in memories" :key="m.id" class="mem-row">
              <div class="mem-main">
                <div class="mem-head">
                  <el-tag size="small" :type="m.scope === 'global' ? 'primary' : 'info'" effect="plain">{{ memScopeLabel(m.scope) }}</el-tag>
                  <b class="mem-title">{{ m.title }}</b>
                  <span class="muted mem-meta">命中 {{ m.hitCount }} 次 · {{ m.source === 'manual' ? '手填' : '对话记住' }}</span>
                </div>
                <div class="mem-content">{{ m.content }}</div>
              </div>
              <div class="mem-acts">
                <el-button size="small" text @click="editMemory(m)">编辑</el-button>
                <el-button size="small" text type="danger" @click="removeMemory(m)">删除</el-button>
              </div>
            </div>
          </div>

        </el-tab-pane>


        <!-- 语音识别 -->
        <el-tab-pane label="语音识别" name="asr">
          <div class="list-head">
            <h3 style="margin: 0">识别引擎（{{ asrProviders.length }}）</h3>
            <el-button type="primary" round :icon="Plus" @click="openAdd('asr')">添加供应商</el-button>
          </div>
          <p class="muted" style="margin: 4px 0 14px; font-size: 13px">
            有平台字幕的视频直接用字幕出文稿，不经语音引擎（B站 AI 字幕需配 Cookie）；
            云端失败自动回退本地转写。拖动卡片左侧 <b>⠿</b> 可调整顺序。
          </p>

          <!-- 便携版本地语音识别扩展包（仅 portable 显示） -->
          <div v-if="asrExtPortable" class="asr-ext-card">
            <div class="asr-ext-head">
              <div class="asr-ext-title">
                <el-icon><Microphone /></el-icon>
                <span>本地语音识别（FunASR 扩展包）</span>
                <el-tag :type="asrExtTagType" size="small" effect="light" round>{{ asrExtStateText }}</el-tag>
                <el-tag v-if="asrExtInstalled && asrExt?.localActive" type="primary" size="small" effect="light" round>使用中</el-tag>
              </div>
              <div class="asr-ext-actions">
                <template v-if="!asrExtInstalled && !asrExtBusy && !asrExtUploading">
                  <el-button type="primary" round :icon="Download" :loading="asrExtActing" @click="onAsrExtInstall">
                    下载并安装
                  </el-button>
                  <el-button round :icon="Upload" @click="pickAsrExtFile">从文件安装</el-button>
                </template>
                <el-button v-if="asrExtBusy" round :icon="CircleClose" @click="onAsrExtCancel">取消</el-button>
                <template v-if="asrExtInstalled && !asrExtBusy">
                  <el-button v-if="!asrExt?.localActive" type="primary" round :icon="VideoPlay" @click="onAsrExtActivate">
                    启用本地识别
                  </el-button>
                  <el-button v-if="asrExt?.sidecarHealthy || asrExt?.sidecarAlive" round @click="onAsrExtSidecar(false)">
                    停止本地服务
                  </el-button>
                  <el-button v-else round :icon="Refresh" @click="onAsrExtSidecar(true)">启动本地服务</el-button>
                  <el-button type="danger" text :icon="Delete" :loading="asrExtActing" @click="onAsrExtUninstall">
                    卸载
                  </el-button>
                </template>
                <input
                  ref="asrExtFileInput"
                  type="file"
                  accept=".zip,application/zip"
                  style="display: none"
                  @change="onAsrExtFileChange"
                />
              </div>
            </div>

            <template v-if="asrExtUploading">
              <div class="asr-ext-progress">
                <el-progress :percentage="asrExtUploadPct" :stroke-width="8" />
              </div>
              <div class="asr-ext-meta">正在上传本地扩展包… {{ asrExtUploadPct }}%（约 340MB，请保持页面打开）</div>
            </template>
            <template v-else-if="asrExtBusy">
              <div class="asr-ext-progress">
                <el-progress :percentage="asrExt?.progress || 0" :stroke-width="8" />
              </div>
              <div class="asr-ext-meta">
                {{ asrExt?.message || '处理中…' }}
                <template v-if="asrExt?.state === 'DOWNLOADING'">
                  · 已下载 {{ asrExtBytes(asrExt?.downloadedBytes) }} / {{ asrExt?.totalBytes ? asrExtBytes(asrExt?.totalBytes) : '未知大小' }}
                </template>
              </div>
            </template>
            <template v-else-if="asrExtInstalled">
              <div class="asr-ext-meta">
                <template v-if="asrExt?.version">版本 {{ asrExt.version }} · </template>
                占用磁盘 {{ asrExtBytes(asrExt?.installedBytes) }}（模型缓存在 data/asr/models）
              </div>
              <div class="asr-ext-meta">
                <template v-if="asrExt?.sidecarHealthy && asrExt?.modelLoaded">
                  本地服务已就绪（{{ asrExt?.device || 'cpu' }}）{{ asrExt?.stub ? ' · 桩模式' : '' }}
                </template>
                <template v-else-if="asrExt?.sidecarHealthy">
                  本地服务运行中，模型加载中…
                </template>
                <template v-else-if="asrExt?.sidecarAlive">
                  本地服务启动中（首次启动会自动下载模型约 2GB，请耐心等待 5~10 分钟）…
                </template>
                <template v-else>
                  本地服务未运行{{ asrExt?.sidecarError ? '：' + asrExt.sidecarError : '' }}
                </template>
              </div>
              <div v-if="!asrExt?.localActive" class="asr-ext-hint">
                扩展包已安装，但当前启用的语音识别供应商不是本地引擎；点「启用本地识别」即可切换（也可继续使用云端 ASR）。
              </div>
            </template>
            <template v-else>
              <div class="asr-ext-desc">
                便携版基础包不含本地 FunASR。安装扩展包后无需云端 ASR Key 也能离线转写：
                扩展包约 340MB，模型首次启动自动下载约 2GB（Paraformer + 标点模型，需联网；之后离线可用）。
              </div>
              <el-alert
                v-if="asrExt?.state === 'FAILED'"
                type="error"
                :closable="false"
                show-icon
                class="asr-ext-alert"
                :title="asrExt?.error || '安装失败'"
                :description="asrExt?.message || '可点击「下载并安装」重试，或从文件安装本地 zip'"
              />
            </template>

            <div v-if="asrExt?.portable" class="asr-ext-hint">
              下载慢或失败？可手动下载扩展包 zip 后点「从文件安装」；镜像地址可写入
              <code>data/config/asr-extension-urls.txt</code>（每行一个）或配置环境变量
              <code>VID2NOTE_ASR_EXTENSION_URL</code> 后重启。
            </div>
          </div>

          <div
            v-for="(p, i) in asrProviders"
            :key="p.id"
            class="prov-card"
            :class="{ active: p.enabled, 'prov-drag-float': cardDrag?.kind === 'asr' && cardDrag.index === i }"
          >
            <span class="drag-handle" title="拖动调整顺序" @pointerdown="onGrabDown($event, 'asr', i)">⠿</span>
            <div class="avatar" :style="avatarStyle('asr', p)">{{ avatarGlyph('asr', p) }}</div>
            <div class="prov-main">
              <div class="prov-name">
                {{ p.name }}
                <el-tag v-if="p.enabled" type="primary" size="small" effect="light" round>使用中</el-tag>
              </div>
              <div class="prov-sub">{{ subtitleOf('asr', p) }}</div>
            </div>
            <div class="prov-actions">
              <el-button v-if="!p.enabled" type="primary" round :icon="VideoPlay" @click="onEnable(p)">
                启用
              </el-button>
              <el-button
                v-if="p.preset !== 'local'"
                circle
                text
                :icon="Connection"
                title="测试连通性"
                :loading="testingId === p.id"
                @click="testFromCard(p)"
              />
              <el-button circle text :icon="Edit" title="编辑" @click="openEdit(p)" />
              <el-button v-if="canDelete(p)" circle text :icon="CopyDocument" title="复制" @click="openCopy(p)" />
              <el-button v-if="canDelete(p)" circle text :icon="Delete" title="删除" @click="onRemove(p)" />
            </div>
          </div>
        </el-tab-pane>

        <!-- 总结模板 -->
        <el-tab-pane label="总结模板" name="template">
          <div class="list-head">
            <h3 style="margin: 0">内置模板</h3>
          </div>
          <p class="muted" style="margin: 4px 0 0; font-size: 13px">
            内置三种模板，可点编辑查看或修改结构（只影响之后生成的总结），「恢复默认」还原。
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
                {{ t.name }}<el-tag v-if="t.modified" size="small" type="warning" style="margin-left: 8px">已修改</el-tag>
              </div>
              <div class="prov-sub tpl-preview">{{ t.content }}</div>
            </div>
            <div class="prov-actions">
              <el-button circle text :icon="Edit" title="编辑" @click="openTplEdit(t)" />
              <el-button v-if="t.modified" circle text :icon="RefreshLeft" title="恢复默认文案" @click="resetTpl(t)" />
            </div>
          </div>

          <div class="list-head" style="margin-top: 18px">
            <h3 style="margin: 0">我的模板（{{ templates.length }}）</h3>
            <el-button type="primary" round :icon="Plus" @click="openTplNew">新建模板</el-button>
          </div>
          <p class="muted" style="margin: 4px 0 0; font-size: 13px">
            此处顺序即创建任务/重新生成时模板下拉的排列顺序（内置模板固定在最前），拖动卡片左侧的 <b>⠿</b> 可调整。
          </p>

          <div v-if="!templates.length" class="empty-card">
            还没有自定义模板——新建一个，让常用场景（学习复盘、会议纪要、访谈整理等）总结成固定格式。
          </div>

          <div
            v-for="(t, i) in templates"
            :key="t.id"
            class="prov-card"
            :class="{ 'prov-drag-float': cardDrag?.kind === 'tpl' && cardDrag.index === i }"
          >
            <span class="drag-handle" title="拖动调整顺序" @pointerdown="onGrabDown($event, 'tpl', i)">⠿</span>
            <div class="avatar" :style="tplAvatar(t, i).style">{{ tplAvatar(t, i).glyph }}</div>
            <div class="prov-main">
              <div class="prov-name">{{ t.name }}</div>
              <div class="prov-sub tpl-preview">{{ t.content }}</div>
            </div>
            <div class="prov-actions">
              <el-button circle text :icon="Edit" title="编辑" @click="openTplEdit(t)" />
              <el-button circle text :icon="Delete" title="删除" @click="removeTpl(t)" />
            </div>
          </div>
        
          <el-alert type="info" :closable="false" class="set-note">
            <p style="margin: 0">
              模板分四类：<b>默认模板</b>（五段结构：主题、观点、方法与步骤、行动清单、关键句）、
              <b>内容总结</b>（视频概览 + 按要点分节 + 一句话概括，小节可多级展开）、
              <b>灵活总结</b>（按内容自行组织结构）、<b>自定义模板</b>（按你写的结构）。
              都只需写结构要求，系统会自动附加「禁止编造、忠实原文」约束，并按「总结定位」格式追加时间标记。
            </p>
          </el-alert>
        </el-tab-pane>

        <!-- 播放器快捷键 -->
        <el-tab-pane label="快捷键" name="keys">
          <div class="panel pref-panel">
            <div class="pref-row sk-intro">
              <div class="pref-text">
                <div class="pref-title">播放器快捷键</div>
                <div class="pref-desc">点击右侧按键录制：Esc 取消、退格清除、占用键自动让位；偏好保存在本机浏览器。</div>
              </div>
              <el-button size="small" @click="onResetAllKeys">恢复默认</el-button>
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
                    <span v-if="!bindingOf(a.id)" class="sk-tag">未设置</span>
                    <span v-else-if="isCustomBinding(a.id)" class="sk-tag custom">自定义</span>
                  </div>
                  <div v-if="a.desc" class="sk-desc">{{ a.desc }}</div>
                </div>
                <button class="sk-key" type="button" @click.stop="startKeyRecord(a.id)">
                  <template v-if="recordingKeyId === a.id">按下按键…</template>
                  <template v-else>{{ bindingLabel(bindingOf(a.id)) }}</template>
                </button>
              </div>
            </template>
          </div>
        </el-tab-pane>

        <!-- 查词/翻译（语言学习模式） -->
        <el-tab-pane label="学习模式" name="learn">
          <!-- 词典库/查词来源仅员工：管理操作与保存均走员工接口（买家 40301/白名单丢弃）；买家查词自动走平台内置词典 -->
          <div class="panel">
            <h3 style="margin: 0 0 12px">词典库</h3>
            <el-alert type="info" :closable="false" class="set-note" style="margin-bottom: 12px">
              <p style="margin: 0">
                查词与词汇生成优先查词典：默认词典 → 启用的备用词典 → 都没有才用查词接口。
                内置 <b>ECDICT 英汉词典</b>（MIT 协议，约 77 万词），本地毫秒级出结果。
              </p>
            </el-alert>
            <div v-loading="dictsLoading">
              <!-- 内置词典 -->
              <div v-if="!builtinDict" class="dict-row">
                <div class="dict-main">
                  <span class="dict-name">ECDICT 英汉词典（内置）</span>
                  <span class="muted" style="font-size: 12px">MIT 协议 · 可商用 · 未导入</span>
                </div>
                <el-button size="small" type="primary" plain :disabled="dicts.some((d) => d.status === 'building')" @click="onDownloadBuiltin">
                  下载并导入
                </el-button>
              </div>
              <!-- LLM 生成词典 -->
              <div v-if="!llmDict" class="dict-row">
                <div class="dict-main">
                  <span class="dict-name">LLM 英汉词典（生成）</span>
                  <span class="muted" style="font-size: 12px">用当前大模型为缺音标单词补齐英美音标 · 未生成</span>
                </div>
                <el-button size="small" type="primary" plain :disabled="dicts.some((d) => d.status === 'building')" @click="onGenerateLlmDict">
                  开始生成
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
                    <el-tag v-if="d.isDefault" size="small" type="primary" effect="light">默认</el-tag>
                    <el-tag v-else-if="d.enabled" size="small" type="info" effect="plain">备用</el-tag>
                  </span>
                  <span class="muted" style="font-size: 12px">
                    <template v-if="d.status === 'building'">{{ d.errorMsg || '导入中' }}（完成后自动可用）</template>
                    <template v-else-if="d.status === 'error'">失败：{{ d.errorMsg || '未知错误' }}</template>
                    <template v-else>{{ d.wordCount }} 词{{ d.kind === 'custom' ? ' · 自定义' : d.kind === 'llm' ? ' · LLM 生成' : ' · 内置' }}</template>
                  </span>
                </div>
                <div class="dict-ops">
                  <el-button v-if="!d.isDefault && d.status === 'ready'" size="small" text type="primary" @click="onDictDefault(d)">设为默认</el-button>
                  <el-button v-if="d.kind === 'llm' && d.status === 'error'" size="small" text type="primary" @click="onGenerateLlmDict">重新生成</el-button>
                  <el-switch
                    :model-value="d.enabled"
                    :disabled="d.status !== 'ready'"
                    size="small"
                    @change="(v: boolean) => onDictEnabled(d, v)"
                  />
                  <el-button size="small" text type="danger" @click="onDictDelete(d)">删除</el-button>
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
                  <el-button size="small" :loading="dictUploading">添加自定义词典（CSV）</el-button>
                </el-upload>
                <span class="muted" style="font-size: 12px">支持 ECDICT 格式或最简 word,phonetic,translation 三列表头</span>
              </div>
            </div>
          </div>

          <div class="panel">
            <h3 style="margin: 0 0 12px">母语</h3>
            <el-select v-model="learn.nativeLang" style="width: 200px" @change="saveLearn">
              <el-option label="中文" value="zh" />
              <el-option label="English" value="en" />
              <el-option label="日本語" value="ja" />
              <el-option label="한국어" value="ko" />
            </el-select>
            <p class="muted" style="margin: 10px 0 0; font-size: 13px">AI 讲解将优先用母语输出（未说明时默认中文）。</p>
          </div>

          <div class="panel">
            <h3 style="margin: 0 0 12px">播放器设置</h3>
            <div class="learn-set-row">
              <span class="learn-set-label">单句复读</span>
              <el-select v-model="learn.repeatCount" style="width: 240px" @change="saveLearn">
                <el-option label="手动停止（默认，按 Q 循环）" :value="0" />
                <el-option label="复读 2 遍后自动下一句" :value="2" />
                <el-option label="复读 3 遍后自动下一句" :value="3" />
                <el-option label="复读 5 遍后自动下一句" :value="5" />
              </el-select>
            </div>
            <div class="learn-set-row">
              <span class="learn-set-label">复读完后的停顿</span>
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
              <span class="muted" style="font-size: 13px">秒 · 0.1s 步进，0=无停顿，可直接输入自定义值</span>
            </div>
            <div class="learn-set-row">
              <span class="learn-set-label">切到后台时暂停播放</span>
              <el-switch v-model="learn.pauseHidden" @change="saveLearn" />
            </div>
            <div class="learn-set-row">
              <span class="learn-set-label">查词自动发音</span>
              <el-radio-group v-model="learn.pronVoice" @change="saveLearn">
                <el-radio value="us">美音</el-radio>
                <el-radio value="uk">英音</el-radio>
                <el-radio value="off">关闭</el-radio>
              </el-radio-group>
            </div>
            <div class="learn-set-row">
              <span class="learn-set-label">整句 IPA 音标</span>
              <el-switch v-model="learn.sentIpa" @change="saveLearn" />
            </div>
            <div class="learn-set-row">
              <span class="learn-set-label">词块级高亮</span>
              <el-switch v-model="learn.chunkHints" @change="saveLearn" />
            </div>
            <div class="learn-set-row">
              <span class="learn-set-label">词汇表展开自动发音</span>
              <el-switch v-model="learn.vocabAutoPron" @change="saveLearn" />
            </div>
            <p class="muted" style="margin: 10px 0 0; font-size: 13px">以上为学习模式下的播放器行为（开关在播放器右上角）。文稿/全屏板块双语由字幕菜单「文稿双语」控制；是否与画面字幕联动，见「大模型 → 双语字幕关联」。</p>
          </div>

          <div class="panel">
            <h3 style="margin: 0 0 12px">查词来源</h3>
            <el-radio-group v-model="dict.provider" @change="saveDictProvider">
              <el-radio value="llm">大模型 AI 词典</el-radio>
              <el-radio value="youdao">有道智云</el-radio>
              <el-radio value="baidu">百度翻译</el-radio>
            </el-radio-group>
            <p class="muted" style="margin: 10px 0 0; font-size: 13px">
              <template v-if="dict.provider === 'llm'">使用「大模型」页签中「使用中」的供应商；未启用大模型时 AI 词典不可用，请配置大模型或切换下方平台。</template>
              <template v-else-if="dict.provider === 'youdao'">需在<a href="https://ai.youdao.com/" target="_blank" rel="noopener">有道智云控制台</a>创建「文本翻译」应用，填入应用 ID 与密钥。</template>
              <template v-else>需在<a href="https://fanyi-api.baidu.com/" target="_blank" rel="noopener">百度翻译开放平台</a>注册「通用文本翻译」，填入 APP ID 与密钥（需完成实名认证）。</template>
            </p>
          </div>

          <div v-if="dict.provider === 'youdao'" class="panel">
            <h3 style="margin: 0 0 12px">有道智云配置</h3>
            <el-form label-position="top" style="max-width: 420px">
              <el-form-item label="应用 ID（appKey）">
                <el-input v-model="dict.youdaoKey" :placeholder="dict.hasYoudao ? '已配置 —— 填写新内容可覆盖' : '如：2f5a1b8c…'" autocomplete="off" />
              </el-form-item>
              <el-form-item label="应用密钥">
                <el-input
                  v-model="dict.youdaoSecret"
                  type="password"
                  show-password
                  autocomplete="new-password"
                  :placeholder="dict.hasYoudao ? '已配置（加密存储）—— 留空保持不变' : '应用密钥（应用详情页查看）'"
                />
              </el-form-item>
              <div class="set-actions">
                <el-button type="primary" :disabled="!dict.youdaoKey && !dict.youdaoSecret" @click="saveYoudaoDict">保存</el-button>
                <el-button v-if="dict.hasYoudao" type="danger" plain @click="clearYoudaoDict">清除密钥</el-button>
              </div>
            </el-form>
          </div>

          <div v-if="dict.provider === 'baidu'" class="panel">
            <h3 style="margin: 0 0 12px">百度翻译配置</h3>
            <el-form label-position="top" style="max-width: 420px">
              <el-form-item label="APP ID">
                <el-input v-model="dict.baiduAppId" :placeholder="dict.hasBaidu ? '已配置 —— 填写新内容可覆盖' : '如：2024101500…'" autocomplete="off" />
              </el-form-item>
              <el-form-item label="密钥">
                <el-input
                  v-model="dict.baiduSecret"
                  type="password"
                  show-password
                  autocomplete="new-password"
                  :placeholder="dict.hasBaidu ? '已配置（加密存储）—— 留空保持不变' : '开发者信息页查看'"
                />
              </el-form-item>
              <div class="set-actions">
                <el-button type="primary" :disabled="!dict.baiduAppId && !dict.baiduSecret" @click="saveBaiduDict">保存</el-button>
                <el-button v-if="dict.hasBaidu" type="danger" plain @click="clearBaiduDict">清除密钥</el-button>
              </div>
            </el-form>
          </div>

          <div class="panel">
            <h3 style="margin: 0 0 12px">测试</h3>
            <div class="set-actions">
              <el-button type="primary" plain :loading="dictTesting" @click="testDict">测试查词</el-button>
              <span class="set-hint">示例词 meaning 走一遍真实查词链路</span>
            </div>
            <el-alert
              v-if="dictTestResult"
              :type="dictTestResult.ok ? 'success' : 'error'"
              :title="dictTestResult.ok ? '查词正常' : '查词失败'"
              :description="dictTestResult.msg"
              show-icon
              style="margin-top: 12px"
              :closable="false"
            />
          </div>
        
          <el-alert type="info" :closable="false" class="set-note">
            <p style="margin: 0">
              以上为学习模式偏好。查词窗默认用启用的大模型生成 <b>AI 词典</b>（音标、释义、例句），
              也可接入下方翻译平台。
            </p>
          </el-alert>
        </el-tab-pane>

        <!-- 下载设置：下载弹窗开关 + 各类型默认选项 + 批量下载默认（dlPrefs，播放器/工作台下载弹窗共享读写） -->
        <el-tab-pane label="下载设置" name="download">
          <!-- 本地媒体库目录（2026-12-06 从「大模型」页签移入：它是磁盘路径/文件来源配置，
               与模型无关；放在这里与「视频清晰度/容器/音频格式」同属文件相关设置） -->
          <h3 class="set-group-title">本地媒体库</h3>
          <div class="panel pref-panel pref-panel-group">
            <div class="pref-row" style="display: block">
              <div class="pref-text">
                <div class="pref-title">媒体库目录</div>
                <div class="pref-desc">
                  「本地媒体库」页签可见的目录（<b>一行一个</b> Windows 路径，须在已挂载磁盘内，当前 <b>D 盘</b>）。
                  引入的文件<b>直接引用原文件、不复制不占配额</b>；原文件移动/删除后笔记无法播放。
                  留空恢复 <b>D:\Videos</b>；浏览器拿不到文件夹绝对路径，需手动填写。
                </div>
                <el-input
                  v-model="mediaRootsText"
                  type="textarea"
                  :rows="3"
                  placeholder="D:\Videos（一行一个目录）"
                  style="margin-top: 10px; max-width: 520px"
                />
                <el-button
                  type="primary"
                  size="small"
                  style="margin-top: 10px"
                  :loading="mediaRootsSaving"
                  @click="saveMediaRoots"
                >保存目录</el-button>
              </div>
            </div>
          </div>

          <h3 class="set-group-title">导出格式与默认值</h3>
          <div class="panel pref-panel">
            <div class="pref-row">
              <div class="pref-text">
                <div class="pref-title">下载时弹出选择窗口</div>
                <div class="pref-desc">
                  文稿 / 笔记 / 导图 / 视频下载时弹窗确认参数；关闭后按默认直接下载（字幕 PDF 始终弹窗）。
                </div>
              </div>
              <el-switch v-model="dlPrefs.confirm" />
            </div>
          </div>
          <!-- 常用默认值（2026-12-14 瘦身：只留视频清晰度/音频格式；其余导出格式收进下方「高级」折叠） -->
          <div class="panel pref-panel">
            <div class="pref-row">
              <div class="pref-text">
                <div class="pref-title">视频清晰度</div>
                <div class="pref-desc">
                  仅链接任务可选；原画=平台最高可播档（多数平台即 1080P）；上传 / 本地视频固定原画质。
                </div>
              </div>
              <el-select v-model="dlPrefs.videoQ" style="width: 150px" aria-label="视频清晰度">
                <el-option label="原画（平台最高可播档）" :value="0" />
                <el-option label="1080P 全高清" :value="1080" />
                <el-option label="720P 高清" :value="720" />
                <el-option label="480P 标清" :value="480" />
                <el-option label="360P 流畅" :value="360" />
              </el-select>
            </div>
            <div class="pref-row">
              <div class="pref-text">
                <div class="pref-title">音频格式</div>
                <div class="pref-desc">
                  单条与批量下载统一按此格式（开启「下载时弹出选择窗口」时还会在下载前弹出同选项确认窗）。
                  原样=源文件直出零损失；M4A=源为 AAC 直接封装、否则转 192k；MP3/WAV 从源转码。
                </div>
              </div>
              <el-select v-model="dlPrefs.audioFmt" style="width: 200px" aria-label="音频格式">
                <el-option label="原样（跟随源：webm/m4a）" value="source" />
                <el-option label="M4A（AAC 重新封装）" value="m4a" />
                <el-option label="MP3（转码，通用）" value="mp3" />
                <el-option label="WAV（无损 PCM，体积大）" value="wav" />
              </el-select>
            </div>
          </div>
          <!-- 导出默认值（高级，2026-12-14 折叠；格式/双语/PDF 样式/范围等低频项） -->
          <h3 class="set-group-title adv-title" @click="dlAdvOpen = !dlAdvOpen">
            <span>导出默认值（高级）</span>
            <span class="adv-sub">{{ dlAdvOpen ? '收起低频选项' : '双语输出 / 时间戳 / 文档与导图格式 / 视频容器 / PDF 样式 / 导出范围 / 批量默认' }}</span>
            <el-icon class="adv-arrow" :class="{ open: dlAdvOpen }"><ArrowDown /></el-icon>
          </h3>
          <div v-show="dlAdvOpen" class="panel pref-panel">
            <div class="pref-row" style="display: block">
              <div class="pref-text" style="margin-bottom: 8px">
                <div class="pref-title">双语输出（按类型独立）</div>
                <div class="pref-desc">
                  勾选的下载类型逐句附带译文：文稿/SRT=原句下一行译文、文章=段后译文段；批量下载同样生效。副语言跟随学习模式副字幕偏好，未翻译的任务下载时先在线翻译。
                </div>
              </div>
              <div style="display: flex; flex-wrap: wrap; gap: 4px 14px">
                <el-checkbox v-model="dlPrefs.biTxt">文稿 TXT 双语</el-checkbox>
                <el-checkbox v-model="dlPrefs.biArticle">文章 TXT 双语</el-checkbox>
                <el-checkbox v-model="dlPrefs.biSrt">字幕 SRT 双语</el-checkbox>
              </div>
            </div>
            <div class="pref-row">
              <div class="pref-text">
                <div class="pref-title">文稿 TXT 带时间戳</div>
                <div class="pref-desc">默认每句行首带 [分:秒]。</div>
              </div>
              <el-switch v-model="dlPrefs.txtTs" />
            </div>
            <div class="pref-row">
              <div class="pref-text">
                <div class="pref-title">文稿 TXT 说话人前缀</div>
                <div class="pref-desc">
                  句首标注「说话人N」；仅多说话人视频生效。
                </div>
              </div>
              <el-switch v-model="dlPrefs.txtSpk" />
            </div>
            <div class="pref-row">
              <div class="pref-text">
                <div class="pref-title">总结保留时间戳</div>
                <div class="pref-desc">默认保留要点后的 [分:秒] 标记。</div>
              </div>
              <el-switch v-model="dlPrefs.mdKeepTs" />
            </div>
            <div class="pref-row">
              <div class="pref-text">
                <div class="pref-title">文档格式</div>
                <div class="pref-desc">
                  文稿 / 文章 / 字幕 / 笔记的下载格式；Word 文档由浏览器生成，内容与原生格式一致。
                </div>
              </div>
              <el-select v-model="dlPrefs.docFmt" style="width: 150px" aria-label="文档格式">
                <el-option label="原生格式" value="txt" />
                <el-option label="Word 文档（docx）" value="docx" />
              </el-select>
            </div>
            <div class="pref-row">
              <div class="pref-text">
                <div class="pref-title">思维导图格式</div>
                <div class="pref-desc">PNG=位图图片；SVG=矢量图（放大不失真）。</div>
              </div>
              <el-select v-model="dlPrefs.mapFmt" style="width: 150px" aria-label="思维导图格式">
                <el-option label="PNG 图片" value="png" />
                <el-option label="SVG 矢量图" value="svg" />
              </el-select>
            </div>
            <div class="pref-row">
              <div class="pref-text">
                <div class="pref-title">视频容器</div>
                <div class="pref-desc">
                  仅链接任务合流下载可选（只换封装不重编码，画质不变）；上传 / 本地视频保持源文件。
                </div>
              </div>
              <el-select v-model="dlPrefs.videoFmt" style="width: 150px" aria-label="视频容器">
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
                <div class="pref-title">字幕 PDF 样式默认值</div>
                <div class="pref-desc">
                  与「导出 PDF」窗口双向同步；批量下载按最近样式逐任务生成（双语开启时先在线生成译文）。
                </div>
              </div>
                <el-button text type="primary" size="small" class="pdf-pref-reset" @click="resetPdfStyle">重置</el-button>
              </div>
              <div class="pdf-pref-sliders">
                <div class="pdf-pref-slider">
                  <span>主字幕字号</span>
                  <el-slider v-model="dlPrefs.pdfMainSize" :min="10" :max="22" :step="1" />
                  <b>{{ dlPrefs.pdfMainSize }}px</b>
                </div>
                <div class="pdf-pref-slider">
                  <span>次字幕字号</span>
                  <el-slider v-model="dlPrefs.pdfSubSize" :min="9" :max="18" :step="1" />
                  <b>{{ dlPrefs.pdfSubSize }}px</b>
                </div>
                <div class="pdf-pref-slider">
                  <span>台词间距</span>
                  <el-slider v-model="dlPrefs.pdfLineGap" :min="4" :max="24" :step="1" />
                  <b>{{ dlPrefs.pdfLineGap }}px</b>
                </div>
              </div>
              <div class="pdf-pref-checks">
                <el-checkbox v-model="dlPrefs.pdfShowNo">台词序号</el-checkbox>
                <el-checkbox v-model="dlPrefs.pdfShowTime">时间戳</el-checkbox>
                <el-checkbox v-model="dlPrefs.pdfShowNotes">笔记</el-checkbox>
                <el-checkbox v-model="dlPrefs.pdfBilingual">双语字幕</el-checkbox>
                <el-checkbox v-model="dlPrefs.pdfShowSpk">说话人提示</el-checkbox>
              </div>
              <div class="pdf-style-preview">
                <div class="psp-tag">实时预览（与导出效果 1:1）</div>
                <div class="psp-page">
                  <div class="psp-line" :style="{ fontSize: dlPrefs.pdfMainSize + 'px', marginBottom: dlPrefs.pdfLineGap + 'px' }">
                    <span v-if="dlPrefs.pdfShowNo" class="psp-no">1.</span>
                    <span v-if="dlPrefs.pdfShowTime" class="psp-time">0:14</span>
                    <span
                      v-if="dlPrefs.pdfShowSpk"
                      class="psp-spk"
                      style="color: #409eff; background: rgba(64, 158, 255, 0.14)"
                    >说话人1</span>
                    <span>大家好，欢迎来到研究生解忧杂货店。</span>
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
                    >说话人2</span>
                    <span>今天我们聊聊就业的方向与心态。</span>
                  </div>
                  <div
                    v-if="dlPrefs.pdfShowNotes"
                    class="psp-note"
                    :style="{ fontSize: dlPrefs.pdfSubSize + 'px', marginBottom: dlPrefs.pdfLineGap + 'px' }"
                  >✍️ 这一句的笔记会渲染在这个位置（支持 Markdown）。</div>
                </div>
              </div>
            </div>
            <div class="pref-row">
              <div class="pref-text">
                <div class="pref-title">只导出已收藏句</div>
                <div class="pref-desc">与「已做笔记句」可同开；都关 = 全部字幕。</div>
              </div>
              <el-switch v-model="dlPrefs.pdfRangeFav" />
            </div>
            <div class="pref-row">
              <div class="pref-text">
                <div class="pref-title">只导出已做笔记句</div>
                <div class="pref-desc">开启后只含做过笔记的句子。</div>
              </div>
              <el-switch v-model="dlPrefs.pdfRangeNoted" />
            </div>
          </div>
          <div v-show="dlAdvOpen" class="panel pref-panel">
            <div class="pref-row" style="display: block">
              <div class="pref-text" style="margin-bottom: 10px">
                <div class="pref-title">批量下载默认类型</div>
                <div class="pref-desc">
                  批量弹窗的默认勾选与文件夹组织，弹窗内改动同步保存到这里。
                </div>
              </div>
              <el-checkbox-group v-model="dlPrefs.batchKinds" style="display: flex; flex-wrap: wrap; gap: 4px 14px">
                <el-checkbox v-for="k in DOWNLOAD_KINDS" :key="k.key" :value="k.key">{{ k.label }}</el-checkbox>
              </el-checkbox-group>
              <div style="display: flex; align-items: center; gap: 10px; margin-top: 12px">
                <span class="muted" style="font-size: 12px">文件夹组织</span>
                <el-radio-group v-model="dlPrefs.batchLayout" size="small">
                  <el-radio-button value="video">按视频分类</el-radio-button>
                  <el-radio-button value="kind">按文件类型分类</el-radio-button>
                </el-radio-group>
              </div>
            </div>
          </div>
        </el-tab-pane>


        <!-- Cookie管理（2026-11-20 卡片化：扫码登录/粘贴导入/自检/删除 + 有效期元数据） -->
        <el-tab-pane label="Cookie管理" name="cookie">
          <div class="panel">
            <div class="ck-grid">
              <div v-for="c in cookieCards" :key="c.platform" class="ck-card" :class="{ 'ck-card-empty': !c.has }">
                <div class="ck-head">
                  <h3 class="set-h3">{{ c.name }}</h3>
                  <span class="ck-state" :class="'ck-st-' + ckState(c)"><i class="ck-dot" />{{ ckStateLabel(c) }}</span>
                </div>
                <div class="ck-meta">
                  <p><span>保存时间:</span>{{ fmtDateTime(c.savedAt) || '—' }}</p>
                  <p>
                    <span>有效期至:</span>{{ c.expiresAt ? fmtDay(c.expiresAt) : '未填写(可在导入时填写)' }}
                    <i v-if="ckState(c) === 'expired'" class="ck-check bad">已过期，请更新</i>
                  </p>
                  <p><span>过期提示:</span>{{ c.expireNote || '未填写' }}</p>
                  <p>
                    <span>最后检查:</span>{{ fmtDateTime(c.checkedAt) || '—' }}
                    <i v-if="c.checkedAt" class="ck-check" :class="c.checkOk ? 'ok' : 'bad'">{{ c.checkMsg }}</i>
                  </p>
                </div>
                <div class="ck-actions">
                  <el-button
                    size="small"
                    type="primary"
                    :disabled="!c.qrSupported"
                    :title="c.qrSupported ? '手机 App 扫码，Cookie 自动获取保存' : '该平台暂不支持扫码登录，请用粘贴导入'"
                    @click="openQr(c)"
                  >扫码登录</el-button>
                  <el-button size="small" @click="openImport(c)">粘贴导入</el-button>
                  <el-button
                    size="small"
                    :disabled="!c.has || !c.checkSupported"
                    :title="c.checkSupported ? '验证已存 Cookie 是否仍有效' : '该平台暂不支持自动自检'"
                    :loading="checkingId === c.platform"
                    @click="doCheck(c)"
                  >自 检</el-button>
                  <el-button size="small" type="danger" plain :disabled="!c.has" @click="removeCookie(c)">删 除</el-button>
                  <el-button size="small" text :disabled="!c.has" title="编辑有效期/过期提示" @click="openMeta(c)">✎</el-button>
                </div>
              </div>
            </div>
            <el-alert type="info" :closable="false" class="set-note">
              <p style="margin: 0">
                「扫码登录」=手机 App 扫码确认后自动获取登录 Cookie（当前支持 B站，其余平台逐步接入）；
                「粘贴导入」支持 Netscape cookies.txt 或请求头里的 Cookie 值；仅用于你自己的任务下载，AES-256-GCM 加密存储。
                「有效期至/过期提示」仅作提醒，不影响任务执行。除以上平台外的其它站点为<b>实验性支持</b>：
                创建任务时自动试探能否取流（不保证成功，也不支持配 Cookie）。
              </p>
            </el-alert>
          </div>

          <!-- 粘贴导入弹窗 -->
          <el-dialog v-model="importVisible" :title="`粘贴导入 · ${importCard?.name ?? ''}`" width="560px" :persistent="false">
            <p class="set-desc" style="margin-top: 0">{{ CK_TIPS[importCard?.platform ?? ''] }}</p>
            <el-input
              v-model="importText"
              type="textarea"
              :rows="6"
              :placeholder="`粘贴 cookies.txt 或 Cookie 请求头…`"
            />
            <div class="ck-import-row">
              <span class="ck-import-label">有效期至</span>
              <el-date-picker
                v-model="importExpires"
                type="date"
                value-format="YYYY-MM-DD"
                placeholder="可选"
                style="width: 160px"
              />
              <span class="ck-import-label">过期提示</span>
              <el-input v-model="importNote" placeholder="可选备注，卡片上显示" style="flex: 1" maxlength="60" />
            </div>
            <template #footer>
              <el-button @click="importVisible = false">取消</el-button>
              <el-button type="primary" :disabled="!importText.trim()" @click="confirmImport">保存</el-button>
            </template>
          </el-dialog>

          <!-- 扫码登录弹窗（B站） -->
          <el-dialog v-model="qrVisible" :title="`扫码登录 · ${qrCard?.name ?? ''}`" width="360px" align-center :persistent="false">
            <div class="ck-qr">
              <img v-if="qrImg" :src="qrImg" alt="登录二维码" />
              <div v-else class="ck-qr-empty">生成二维码中…</div>
              <p class="ck-qr-state" :class="{ ok: qrStateText.includes('成功') }">{{ qrStateText }}</p>
              <p class="ck-qr-tip">打开 {{ qrCard?.name }} App → 扫一扫 → 确认登录；二维码约 3 分钟有效</p>
            </div>
          </el-dialog>

          <!-- 有效期/过期提示编辑弹窗 -->
          <el-dialog v-model="metaVisible" :title="`有效期与提示 · ${metaCard?.name ?? ''}`" width="480px" :persistent="false">
            <div class="ck-import-row">
              <span class="ck-import-label">有效期至</span>
              <el-date-picker
                v-model="metaExpires"
                type="date"
                value-format="YYYY-MM-DD"
                placeholder="不填=清除"
                style="width: 160px"
              />
            </div>
            <div class="ck-import-row">
              <span class="ck-import-label">过期提示</span>
              <el-input v-model="metaNote" placeholder="备注文案，卡片上显示" style="flex: 1" maxlength="60" />
            </div>
            <template #footer>
              <el-button @click="metaVisible = false">取消</el-button>
              <el-button type="primary" @click="confirmMeta">保存</el-button>
            </template>
          </el-dialog>
        </el-tab-pane>


        <!-- 使用指南（速查 + 图文分步教程，截图在 public/guide/） -->
        <el-tab-pane label="使用指南" name="guide">
          <div class="panel" style="line-height: 1.9">
            <h3 style="margin: 0 0 8px">快速上手</h3>
            <ul class="guide-list">
              <li>在工作台粘贴视频链接（支持整段分享文本，自动提取链接），点击「创建任务」。<b>B站 / 抖音 / 小红书 / YouTube / 微博 / 今日头条 / TikTok / Vimeo / Twitch / X / Instagram / Facebook</b> 完整支持（TikTok/Vimeo/Twitch 与 X/Instagram/Facebook 需代理可用，X/Instagram/Facebook 另需在「Cookie管理」配置登录态）；其它站点会自动试探能否取流（<b>实验性支持</b>，不保证成功）。爱奇艺/腾讯视频/优酷/芒果TV 有 DRM 保护不支持在线解析，请改用「上传视频」或抓流工具。</li>
              <li>微信视频号链接可识别标题与作者，但微信不提供纯链接的在线取流（视频流只下发给微信客户端），请先用 <b>res-downloader</b> 等工具下载视频，再通过「上传本地视频」或「本地媒体库」创建任务。</li>
              <li>或点击「上传本地视频」：<b>「本地媒体库」页签</b>直接勾选磁盘上的视频引入（默认范围 D:\Videos，不复制秒建任务）；「上传副本」页签支持一次多选多个文件，mp4/mkv/mov/flv/webm/mp3/m4a/wav，单个最大 2GB。</li>
              <li>任务自动完成：下载音频 → 转写（带时间戳文稿）→ AI 总结 → 思维导图，完成后点「打开笔记」查看。</li>
              <li>首次使用先展开下方<b>「配置大模型」</b>（约 5 分钟，只需一次），否则任务只出文稿。</li>
              <li>打开笔记点亮右上角<b>「学习模式」</b>：逐句/AB 复读、遮挡板、点词查词、生词本、AI 讲解全套语言学习装备（见第 ⑧ 节）。</li>
            </ul>
            <p class="muted" style="margin: 8px 0 0; font-size: 13px">
              下方是图文分步教程：点标题展开；截图上的红色编号就是操作顺序，点击截图可放大看原图。
            </p>
          </div>

          <el-collapse v-model="guideOpen" class="guide-collapse">
            <el-collapse-item title="① 打开即用（无需注册登录）" name="login">
              <div class="guide-sec">
                <p>开源版是单用户自托管工具：<b>打开站点直接进入工作台</b>，没有登录/注册/会员/兑换流程。</p>
                <p>想改显示名称：右上角「设置」→「常规」→「用户名」，保存后立即生效。</p>
              </div>
            </el-collapse-item>

            <el-collapse-item title="② 配置大模型（必须，只需一次）" name="llm">
              <div class="guide-sec">
                <ol>
                  <li>右上角「设置」→「大模型」页签 → 点「+ 添加供应商」。</li>
                  <li>选预设：火山方舟 / DeepSeek / 通义千问 / 智谱 GLM / Kimi / 硅基流动 / OpenAI / OpenRouter / Ollama（本地）/ 自定义（任意 OpenAI 兼容接口）。</li>
                  <li>填 <b>API Key</b>（火山方舟在控制台「API Key 管理」创建；模型名填具体模型 ID 或 ep-xx 推理接入点 ID）→ 点「测试连通性」提示正常 →「添加」。</li>
                  <li>回列表点卡片上的「启用」，出现<b>「使用中」</b>标签才表示任务会用它；可添加多家随时切换。</li>
                  <li>卡片左侧 <b>⠿ 把手</b>可拖动调整顺序；底部开关：「关闭深度思考」让火山思考模型总结明显提速；「生成总结」默认开，关闭后不调用大模型；「加载双语字幕」任务完成自动预翻译另一语言字幕；「双语字幕关联」控制视频画面与文稿/全屏板块的双语开关联动（默认联动）；「总结定位时间戳格式」开关默认单点、开启后时间段。</li>
                </ol>
                <a class="guide-shot" href="/guide/04-settings-llm.png" target="_blank" rel="noopener" title="点击查看原图">
                  <img src="/guide/04-settings-llm.png" loading="lazy" alt="大模型页：添加供应商①、供应商卡片②、行为开关③" />
                </a>
                <a class="guide-shot" href="/guide/05-provider-presets.png" target="_blank" rel="noopener" title="点击查看原图">
                  <img src="/guide/05-provider-presets.png" loading="lazy" alt="添加供应商弹窗：选择预设卡片" />
                </a>
                <a class="guide-shot" href="/guide/06-provider-form.png" target="_blank" rel="noopener" title="点击查看原图">
                  <img src="/guide/06-provider-form.png" loading="lazy" alt="供应商表单：名称①、Base URL②、模型名③、API Key④" />
                </a>
              </div>
            </el-collapse-item>

            <el-collapse-item title="③ 语音识别（可不配置）" name="asr">
              <div class="guide-sec">
                <ul>
                  <li>默认「内置 FunASR」<b>免费、无需任何配置</b>；服务器 CPU 转写，10 分钟视频约 3–8 分钟。</li>
                  <li>想提速可加云端引擎：火山豆包（同方舟 Key）/ Groq / OpenAI Whisper / 硅基流动 / 自定义，添加后「启用」切换。</li>
                  <li>省钱技巧：B站视频有 AI 字幕时（需配 B站 Cookie）直接用字幕生成文稿，<b>秒出、零成本</b>。</li>
                  <li>云端识别失败会自动回退本地转写，任务不中断。</li>
                </ul>
                <a class="guide-shot" href="/guide/07-settings-asr.png" target="_blank" rel="noopener" title="点击查看原图">
                  <img src="/guide/07-settings-asr.png" loading="lazy" alt="语音识别页：内置 FunASR 卡片与添加供应商入口" />
                </a>
              </div>
            </el-collapse-item>

            <el-collapse-item title="④ 总结模板（可选）" name="template">
              <div class="guide-sec">
                <ul>
                  <li><b>默认模板</b>：固定五段——一句话主题、核心观点、方法与步骤、可执行行动清单、原文关键句。</li>
                  <li><b>内容总结</b>：内置，先给「视频概览」，再按内容要点分节展开（小节可继续用多级小标题细分），最后用「一句话概括」收尾。</li>
                  <li><b>灵活总结</b>：内置，AI 按内容自行组织结构，全面详细。</li>
                  <li><b>内置模板可查看修改</b>：以上三种在页签顶部以虚线卡片展示，点 ✏️ 查看或改结构文案（时间标记要求按「总结定位」设置自动追加，不用写进模板），改过带「已修改」标签，点 ↩️ 恢复默认还原。</li>
                  <li><b>自定义模板</b>：「新建模板」→ 名称 + 结构要求（用 <code>## 小节标题</code> 规定输出结构，系统自动附加「禁止编造」约束）→ 创建任务或重新生成总结时选择。</li>
                </ul>
                <a class="guide-shot" href="/guide/08-template-new.png" target="_blank" rel="noopener" title="点击查看原图">
                  <img src="/guide/08-template-new.png" loading="lazy" alt="新建模板弹窗：模板名①、结构要求②、保存③" />
                </a>
                <a class="guide-shot" href="/guide/09-template-list.png" target="_blank" rel="noopener" title="点击查看原图">
                  <img src="/guide/09-template-list.png" loading="lazy" alt="模板列表卡片" />
                </a>
              </div>
            </el-collapse-item>

            <el-collapse-item title="⑤ Cookie管理（按需，可跳过）" name="cookie">
              <div class="guide-sec">
                <ul>
                  <li><b>B站</b>：充电视频需要（账号须已充电对应 UP 主）；配置后带 AI 字幕的视频可秒出文稿。获取：登录 bilibili.com → F12 → Network → 复制任意请求的 Cookie 请求头，或「Get cookies.txt」扩展导出。</li>
                  <li><b>抖音</b>：无需配置，公开视频直接粘贴分享链接即可。</li>
                  <li><b>YouTube</b>：一般免 Cookie（服务端自动过风控）；仅限龄/会员视频提示登录时需要（挂代理登录后用「Get cookies.txt LOCALLY」扩展导出）。</li>
                  <li>粘贴 →「保存 Cookie」→ 回工作台对失败任务点「重试」即生效。Cookie 加密存储，仅用于你自己的任务下载。</li>
                </ul>
                <a class="guide-shot" href="/guide/10-settings-cookie.png" target="_blank" rel="noopener" title="点击查看原图">
                  <img src="/guide/10-settings-cookie.png" loading="lazy" alt="Cookie管理页：六平台卡片，扫码登录/粘贴导入/自检/删除" />
                </a>
              </div>
            </el-collapse-item>

            <el-collapse-item title="⑥ 创建笔记：粘贴链接 / 上传本地视频" name="create">
              <div class="guide-sec">
                <ol>
                  <li>复制视频链接（手机 App「分享 → 复制链接」）→ <b>直接点击工作台输入框即可自动粘贴</b>，标题、推广语等非链接文字会被自动过滤；整段分享文本手动粘进来也行，同样只保留链接。</li>
                  <li>工作台顶部输入框粘贴 → 需要的话选总结模板 → 点「创建任务」。卡片实时显示进度，完成弹提示，不用守着页面。</li>
                  <li>点「打开笔记」进入播放器页；失败卡片会显示原因，修复后点「重试」<b>从断点继续</b>，不浪费已完成步骤。</li>
                  <li>本地已有文件：上传对话框切 <b>「本地媒体库」页签</b>，浏览勾选后点「引入」即建任务——直接引用原文件不复制、不占磁盘配额；默认范围 D:\Videos（可在本设置页「下载设置」→「媒体库目录」调整），<b>原文件请勿移动 / 删除</b>，否则笔记无法播放。<b>整个文件夹引入</b>：文件夹行「引入」按钮把该文件夹（含子文件夹）整体引入，文件夹自动变分组、子文件夹变子分组。</li>
                  <li>从其他设备传文件：切「上传副本」页签，<b>一次拖入 / 选择多个文件</b> → 选模板 →「开始上传」。逐个自动上传、每个文件独立进度，失败的文件可单独「重试」或移除。支持 mp4/mkv/mov/flv/webm/mp3/m4a/wav，单个 ≤2GB，8MB 分片上传。<b>支持整个文件夹</b>：「选择文件夹」或把文件夹拖进拖拽区（含子文件夹），上传完自动按文件夹结构建分组（子文件夹=子分组）。</li>
                  <li>先打开某个分组再创建/上传/引入，任务会直接归入该分组。同账号最多同时处理 2 个任务，超出自动排队（卡片显示「排队中」）。</li>
                </ol>
                <a class="guide-shot" href="/guide/11-create-task.png" target="_blank" rel="noopener" title="点击查看原图">
                  <img src="/guide/11-create-task.png" loading="lazy" alt="创建任务：粘贴链接①、选模板②、创建任务③、模板下拉④" />
                </a>
                <a class="guide-shot" href="/guide/12-upload-dialog.png" target="_blank" rel="noopener" title="点击查看原图">
                  <img src="/guide/12-upload-dialog.png" loading="lazy" alt="上传本地视频：拖拽区①、总结模板②、开始上传③" />
                </a>
                <a class="guide-shot" href="/guide/13-task-done.png" target="_blank" rel="noopener" title="点击查看原图">
                  <img src="/guide/13-task-done.png" loading="lazy" alt="完成卡片：打开笔记①、分类/归档/删除②" />
                </a>
              </div>
            </el-collapse-item>

            <el-collapse-item title="⑦ 播放器：联动学习与导出" name="player">
              <div class="guide-sec">
                <ul>
                  <li>默认布局：左上视频、左下总结/导图、右列文稿。拖面板顶部 <b>⠿ 抓手</b> 可交换槽位，拖分隔条调宽高，「重置布局」恢复默认；布局自动记忆。</li>
                  <li>文稿联动：<b>点击句子跳转视频</b>；播放时当前句自动高亮居中（右上「同步滚动」可关）；「字幕/文章」两种显示模式；空格播放/暂停、←/→ ±5 秒、F 全屏。</li>
                  <li><b>双语字幕</b>：控制条「字幕」菜单选主字幕语言（关闭/中文/英文/自动）+ 两个双语开关——「双语字幕」管视频画面（开启自动识别视频语言：主字幕=视频语言、副字幕=另一语言，可手动改），文稿（字幕/文章模式）与全屏字幕板块的双语在**文稿工具行「双语」滑块**，默认联动（改任一个另一个同步）；联动开关在设置→大模型「双语字幕关联」。开「加载双语字幕」（第 ② 节开关）后任务完成自动预翻译，开双语秒开。</li>
                  <li><b>总结定位</b>：总结面板右上角开关打开后，每条要点带<b>可点击时间戳胶囊</b>，点击视频跳到对应位置；旧总结需「重新生成」才有时间戳。</li>
                  <li><b>总结编辑</b>：总结面板右上角「编辑」可就地以 Markdown 修改总结（Ctrl+Enter 保存 / Esc 取消），保存后<b>思维导图自动同步</b>（本地重解析秒级完成、不消耗大模型额度）；编辑前的总结会自动快照留存（与重新生成同一历史机制）；只想微调字词时比重新生成更快。</li>
                  <li>「重新生成」：总结（弹窗里可选本次用的模板）/ 导图 / 文稿可单独重做；只出过文稿的笔记配好大模型后点「生成总结」补上，无需重新转写。</li>
                  <li>右上「下载」：文稿 TXT（纯文本/带时间戳）、字幕 SRT、总结、随记、音频、视频 MP4、思维导图 PNG/SVG；字幕（含句笔记）A4 PDF 在「学习中心」导出（第 ⑧ 节）。</li>
                </ul>
                <a class="guide-shot" href="/guide/14-player-overview.png" target="_blank" rel="noopener" title="点击查看原图">
                  <img src="/guide/14-player-overview.png" loading="lazy" alt="播放器全景：视频①、文稿②、总结/导图③、学习模式④、下载⑤" />
                </a>
                <a class="guide-shot" href="/guide/27-bilingual-menu.png" target="_blank" rel="noopener" title="点击查看原图">
                  <img src="/guide/27-bilingual-menu.png" loading="lazy" alt="字幕菜单：主字幕语言①、双语开关与主副字幕②" />
                </a>
                <a class="guide-shot" href="/guide/28-summary-ts.png" target="_blank" rel="noopener" title="点击查看原图">
                  <img src="/guide/28-summary-ts.png" loading="lazy" alt="总结定位：开关①、可点击时间戳胶囊②" />
                </a>
                <a class="guide-shot" href="/guide/16-player-sync.png" target="_blank" rel="noopener" title="点击查看原图">
                  <img src="/guide/16-player-sync.png" loading="lazy" alt="点击文稿句子后高亮跳转，视频字幕同步" />
                </a>
                <a class="guide-shot" href="/guide/15-player-mindmap.png" target="_blank" rel="noopener" title="点击查看原图">
                  <img src="/guide/15-player-mindmap.png" loading="lazy" alt="思维导图页签：滚轮缩放，重置/全网页/全屏" />
                </a>
                <a class="guide-shot" href="/guide/17-download-menu.png" target="_blank" rel="noopener" title="点击查看原图">
                  <img src="/guide/17-download-menu.png" loading="lazy" alt="下载菜单：TXT/SRT/Markdown/音频/视频/导图" />
                </a>
              </div>
            </el-collapse-item>

            <el-collapse-item title="⑧ 学习模式：复读 / 查词 / 句笔记 / AI 讲解" name="learn">
              <div class="guide-sec">
                <ul>
                  <li>点亮播放器右上角<b>「学习模式」</b>解锁全部功能；控制条出现复读按钮组，视频画面叠加当前句双语字幕、句号、句菜单与笔记预览。</li>
                  <li><b>复读</b>：Q 单句循环（可设复读遍数与句间停顿，复读期间文稿高亮、视频字幕叠加与右侧字幕板块都保持显示复读句不跳动，循环回跳也不唤醒控制条与光标）；E 选 A→B 区间循环（按句子/按时间/历史三个页签）；S 遮挡板挡字幕做听写；A/D 上一句/下一句。</li>
                  <li><b>点词查词</b>：点文稿或视频字幕里的英文单词弹查询窗——英美音标（点击发声）、词性释义、更多释义（词形/例句）；查词自动暂停、关闭恢复；📌 可固定拖动；查词优先走本地词典库（设置→学习模式→词典库，内置 ECDICT 约 77 万词）。</li>
                  <li><b>句菜单</b>（句行竖三点）：AI 讲解 / 收藏 ⭐ / 笔记 💬 / 复制；句笔记支持 Markdown，句行下方显示预览。</li>
                  <li><b>AI 讲解</b>：选中句子交大模型按母语讲解（整句翻译/关键词汇/语法拆解/表达积累），可多轮追问；每条回复可「保存为笔记」写进句笔记；工具行「讲解」可一次选最多 10 句。</li>
                  <li><b>词汇表</b>：工具行「词汇」看本视频 A–Z 词汇（含出现次数与视频例句）；任务完成自动生成。</li>
                  <li><b>学习中心</b>：账号菜单「笔记」「生词」——句笔记汇总页可<b>导出 A4 学习手册 PDF</b>（笔记按 Markdown 渲染，可选双语字幕、笔记、时间戳显隐）；视频笔记页按 <b>Markdown 预览</b>显示笔记内容，页签栏「显示笔记」开关可整体隐藏 / 恢复（状态自动记忆）；生词本多本管理，查词 ⭐ 收进「收词中」那本，可导出 TXT。</li>
                </ul>
                <a class="guide-shot" href="/guide/21-ab-dialog.png" target="_blank" rel="noopener" title="点击查看原图">
                  <img src="/guide/21-ab-dialog.png" loading="lazy" alt="AB 复读：控制条 AB 按钮①、选取面板②、起止句下拉③、从此开始复读④" />
                </a>
                <a class="guide-shot" href="/guide/22-word-popup.png" target="_blank" rel="noopener" title="点击查看原图">
                  <img src="/guide/22-word-popup.png" loading="lazy" alt="点词查词悬浮窗：音标发声、释义、更多释义、来源" />
                </a>
                <a class="guide-shot" href="/guide/24-ai-explain.png" target="_blank" rel="noopener" title="点击查看原图">
                  <img src="/guide/24-ai-explain.png" loading="lazy" alt="AI 讲解：已选句上下文①、多轮追问输入②" />
                </a>
                <a class="guide-shot" href="/guide/30-export-pdf.png" target="_blank" rel="noopener" title="点击查看原图">
                  <img src="/guide/30-export-pdf.png" loading="lazy" alt="导出 PDF：样式①、导出范围②、导出打印③、A4 预览④" />
                </a>
              </div>
            </el-collapse-item>

            <el-collapse-item title="⑨ 工作台整理：分组 / 分类 / 归档 / 搜索" name="org">
              <div class="guide-sec">
                <ul>
                  <li><b>长按</b>卡片约半秒进入拖动（卡片浮起、顶部出现提示条），松开完成，Esc 取消：拖到<b>笔记上</b>=建组、拖到<b>分组卡</b>=入组、<b>分组卡拖到分组卡</b>=子分组、拖到<b>空白处</b>=排序、组内拖到<b>顶部标题栏</b>=移出分组。</li>
                  <li>「分组管理」像文件系统：点行<b>选中</b>分组（再点取消）后，新建的分组会成为它的子分组，不选中则建为顶级分组；创建时需从对应层勾选至少一张卡片（分组或笔记）移入新分组，不会产生空分组，树中分组顺序与工作台一致；行操作「打开 / 解散 / 重命名 / 删除」：<b>解散</b>=分组删除、组内笔记自动回到上一层（笔记本身不受影响）；<b>删除</b>=分组连同组内全部子分组与笔记一并永久删除（不可恢复）。两个操作默认都会弹窗确认，可在 设置→常规 关闭确认提示。</li>
                  <li><b>右键点击卡片</b>（正常 / 简洁模式都可以）也能操作：笔记卡=打开 / <b>移动到…</b> / 笔记分类 / 分类管理 / <b>批量管理</b> / 归档 / 删除；分组卡=打开 / <b>移动到…</b> / 解散 / 重命名 / 分组管理 / <b>批量管理</b> / 删除分组。<b>移动到…</b> 在目标树里选「工作台（顶层）」或任意层级分组即可移过去（分组自己与它的子分组是灰色的，防止移进自己）。</li>
                  <li><b>批量管理</b>（卡片或空白处右键菜单进入）：点卡片勾选（或「全选」），底部操作条支持 <b>移动</b>（批量移到某分组 / 工作台）、<b>分组</b>（选中卡片合并成一个新分组，选中的分组成为其子分组）、<b>分类</b>（选中笔记统一移入某分类，可选未分类移出或就地新建；只作用于笔记）、<b>解散</b>（仅选中分组时出现：分组解散、笔记自动回上一层不删笔记）、<b>删除</b>（选中项连同组内笔记永久删除，谨慎）；「完成」或 Esc 退出。</li>
                  <li>「分类」= 标签：卡片「分类」菜单打标/就地新建，筛选栏按类过滤，「分类管理」统一维护。</li>
                  <li>「归档」默认隐藏，勾选「显示已归档」可见；「排序方式」= 自定义（可拖）/ 按创建时间（新在前，分组卡仍可拖）。</li>
                  <li>搜索框模糊匹配标题：「机学」能搜到「机器学习」，组内笔记也能全局搜到并标注所属分组；筛选/分组/排序状态写进网址，返回后原样恢复。</li>
                </ul>
                <a class="guide-shot" href="/guide/19-workbench-group.png" target="_blank" rel="noopener" title="点击查看原图">
                  <img src="/guide/19-workbench-group.png" loading="lazy" alt="工作台分组卡：打开分组/解散分组/重命名/删除" />
                </a>
                <a class="guide-shot" href="/guide/18-group-manage.png" target="_blank" rel="noopener" title="点击查看原图">
                  <img src="/guide/18-group-manage.png" loading="lazy" alt="分组管理弹窗：新建①、分组行操作②" />
                </a>
              </div>
            </el-collapse-item>

            <el-collapse-item title="⑩ 快捷键与常见问题" name="faq">
              <div class="guide-sec">
                <table class="guide-keys">
                  <tr><th>按键</th><th>位置</th><th>作用</th></tr>
                  <tr><td>空格</td><td>播放器</td><td>播放 / 暂停</td></tr>
                  <tr><td>← / →</td><td>播放器</td><td>后退 / 前进 5 秒</td></tr>
                  <tr><td>F</td><td>播放器</td><td>进入 / 退出全屏</td></tr>
                  <tr><td>A / D</td><td>学习模式开启</td><td>上一句 / 下一句</td></tr>
                  <tr><td>Q</td><td>学习模式开启</td><td>单句复读开 / 关</td></tr>
                  <tr><td>E</td><td>学习模式开启</td><td>AB 复读开 / 关</td></tr>
                  <tr><td>S</td><td>学习模式开启</td><td>遮挡板开 / 关</td></tr>
                  <tr><td>Esc</td><td>播放器 / 工作台</td><td>退出网页全屏、宽屏 / 取消拖动 / 关查词弹窗</td></tr>
                  <tr><td>Enter</td><td>工作台输入框 / 讲解追问框</td><td>快速创建任务 / 发送</td></tr>
                </table>
                <ul>
                  <li><b>任务失败？</b>卡片上写着原因：需要登录/风控 → 在「Cookie管理」（第 ⑤ 节）配置对应平台 Cookie后点「重试」，从断点续跑；网络超时 → 直接重试。</li>
                  <li><b>只有文稿没有总结？</b>大模型未配置或关了「生成总结」；配好后打开笔记在总结页签点「生成总结」补上。</li>
                  <li><b>学习模式按钮找不到？</b>先点亮播放器右上角「学习模式」，复读/查词/句菜单/词汇表才会出现。</li>
                  <li><b>查词没结果？</b>设置→学习模式→词典库，把 ECDICT「下载并导入」；或查词来源换「大模型 AI 词典」。</li>
                  <li><b>双语字幕第一次开要等很久？</b>整篇译文需现场翻译；开「加载双语字幕」（第 ② 节）后新任务自动预生成，秒开。</li>
                  <li><b>转写要多久？</b>B站 AI 字幕秒出；云端引擎通常 1 分钟内；本地 FunASR（CPU）10 分钟视频约 3–8 分钟。</li>
                  <li><b>手机能用吗？</b>能。页面自适应手机屏幕（三区自动纵向排列），卡片长按拖拽同样支持。</li>
                  <li><b>删除能恢复吗？</b>不能，删除会连同视频、音频、字幕文件一并清理，请谨慎操作。</li>
                </ul>
              </div>
            </el-collapse-item>
          </el-collapse>
        </el-tab-pane>
      </el-tabs>
      </div>
    </div>

    <!-- 添加/编辑供应商 -->
    <el-dialog v-model="provDialog.visible" :title="provTitle" width="620px" destroy-on-close :persistent="false">
      <template v-if="!provDialog.editing">
        <div class="dlg-label">选择预设供应商，或选「自定义」手动填写</div>
        <div class="preset-grid">
          <div
            v-for="ps in dialogPresets"
            :key="ps.key"
            class="preset-tile"
            :class="{ active: provDialog.presetKey === ps.key }"
            @click="pickPreset(ps)"
          >
            <div class="avatar sm" :style="{ background: `${ps.color}1A`, color: ps.color, border: `1px solid ${ps.color}40` }">
              {{ ps.glyph }}
            </div>
            <span class="tile-name">{{ ps.label }}</span>
          </div>
        </div>
      </template>

      <template v-if="provDialog.presetKey">
        <div class="dlg-label" style="margin-top: 18px">供应商信息</div>
        <!-- #36 autocomplete="off"：弹窗表单含文本框+password 框，浏览器登录启发式会把它当登录表单回填邮箱/密码 -->
        <el-form label-position="top" @submit.prevent autocomplete="off">
          <el-form-item label="名称">
            <el-input v-model="provDialog.form.name" maxlength="32" placeholder="如：DeepSeek / 火山方舟" autocomplete="off" />
          </el-form-item>

          <el-alert
            v-if="formMode === 'local'"
            type="info"
            :closable="false"
            title="内置 FunASR 本地转写"
            description="免费、无需任何配置；服务器 CPU 推理，长视频耗时较长。"
          />
          <template v-else-if="formMode === 'volcano'">
            <el-form-item label="API Key（X-Api-Key）">
              <!-- new-password：浏览器对 password 框尊重该值——不回填已存凭据、不弹「保存的密码」气泡 -->
              <el-input v-model="provDialog.form.apiKey" type="password" show-password :placeholder="apiKeyPlaceholder" autocomplete="new-password" />
              <div class="muted">加密存储，页面只显示尾 4 位</div>
            </el-form-item>
            <el-form-item label="App ID（选填，仅旧版语音控制台应用需要）">
              <el-input v-model="provDialog.form.extra" placeholder="新版方舟 API Key 无需填写；旧版语音应用填 App ID 组合鉴权" autocomplete="off" />
            </el-form-item>
            <el-form-item label="服务端点（选填）">
              <el-input v-model="provDialog.form.baseUrl" placeholder="留空 = Plan 专属端点（订阅用户）；普通开通填 wss://openspeech.bytedance.com/api/v3/sauc/bigmodel_nostream" autocomplete="off" />
            </el-form-item>
          </template>
          <template v-else>
            <el-form-item :label="baseUrlLabel">
              <el-input v-model="provDialog.form.baseUrl" :placeholder="baseUrlPlaceholder" autocomplete="off" />
            </el-form-item>
            <el-form-item label="模型名">
              <el-input
                v-model="provDialog.form.model"
                :placeholder="modelPlaceholder"
                autocomplete="off"
              />
            </el-form-item>
            <el-form-item label="API Key">
              <el-input v-model="provDialog.form.apiKey" type="password" show-password :placeholder="apiKeyPlaceholder" autocomplete="new-password" />
              <div class="muted">加密存储，页面只显示尾 4 位；本地服务无需鉴权时可留空</div>
            </el-form-item>
          </template>

          <div v-if="dialogPreset?.hint && formMode !== 'local'" class="muted" style="font-size: 12px; margin-bottom: 10px">
            {{ dialogPreset.hint }}
          </div>

          <div style="display: flex; gap: 10px">
            <el-button type="primary" :loading="provSaving" @click="saveProv">
              {{ provDialog.editing ? '保存' : '添加' }}
            </el-button>
            <el-button v-if="formMode !== 'local'" :loading="provTesting" @click="testProv">测试连通性</el-button>
          </div>
          <el-alert
            v-if="provTestResult"
            :type="provTestResult.ok ? 'success' : 'error'"
            :title="provTestResult.ok ? `连通正常（${provTestResult.latencyMs}ms）` : '连通失败'"
            :description="provTestResult.message"
            show-icon
            style="margin-top: 14px"
            :closable="false"
          />
        </el-form>
      </template>
    </el-dialog>

    <!-- 新建/编辑总结模板（内置模板编辑：名称固定，仅改结构文案） -->
    <el-dialog v-model="tplDialogVisible" :title="tplEditing ? (tplEditing.builtin ? `编辑内置模板：${tplEditing.name}` : '编辑模板') : '新建模板'" width="620px" :persistent="false">
      <el-form label-position="top">
        <el-form-item label="模板名">
          <el-input v-model="tplForm.name" maxlength="32" :disabled="!!tplEditing && tplEditing.builtin" placeholder="如：学习复盘 / 会议纪要 / 访谈整理" />
        </el-form-item>
        <el-form-item label="模板内容（总结的结构要求，可用 Markdown 小节标题规定输出结构）">
          <el-input
            v-model="tplForm.content"
            type="textarea"
            :rows="12"
            :placeholder="TPL_PLACEHOLDER"
          />
        </el-form-item>
        <el-alert v-if="tplEditing && tplEditing.builtin" type="info" :closable="false">
          <p style="margin: 0">
            内置模板只需维护结构要求：系统会自动附加「禁止编造、忠实原文」等基础约束，
            并按「设置→大模型→总结定位」的格式在末尾追加时间标记要求（无需写进模板，切换单点/时间段同样生效）。
            保存后仅影响之后生成的总结，点列表卡片的「恢复默认」可还原内置文案。
          </p>
        </el-alert>
      </el-form>
      <template #footer>
        <el-button @click="tplDialogVisible = false">取消</el-button>
        <el-button type="primary" :loading="tplSaving" :disabled="!tplForm.name.trim() || !tplForm.content.trim()" @click="saveTpl">
          保存
        </el-button>
      </template>
    </el-dialog>
  </div>
</template>

<style scoped>

/* 发货管理：批量生成结果（账号/兑换码，等宽可复制） */
.gen-result {
  white-space: pre-wrap;
  font-family: ui-monospace, Consolas, monospace;
  font-size: 13px;
  line-height: 1.8;
  background: var(--v2n-panel-2, #f5f7fa);
  border: 1px solid var(--v2n-border, #e4e7ed);
  border-radius: 8px;
  padding: 10px 12px;
  user-select: all;
}

/* 快捷键页签：分组行式布局 + kbd 按键块 */
.sk-group {
  font-size: 12px;
  font-weight: 600;
  color: var(--v2n-text-dim, #909399);
  letter-spacing: 0.05em;
  margin: 16px 0 2px;
}
.sk-row {
  display: flex;
  align-items: center;
  gap: 20px;
  padding: 10px 8px;
  border-radius: 8px;
  cursor: pointer;
}
.sk-row:hover {
  background: var(--v2n-panel-2, #f5f7fa);
}
.sk-row.recording {
  background: rgba(91, 140, 255, 0.1);
  outline: 1px solid var(--v2n-accent, #3b82f6);
}
.sk-text {
  flex: 1;
  min-width: 0;
}
.sk-label {
  font-size: 13.5px;
  color: var(--v2n-text, #303133);
  display: flex;
  align-items: center;
  gap: 8px;
}
.sk-tag {
  font-size: 10px;
  line-height: 1;
  padding: 2px 6px;
  border-radius: 6px;
  background: var(--v2n-panel-2, #f0f2f5);
  color: var(--v2n-text-dim, #909399);
  font-weight: 400;
}
.sk-tag.custom {
  background: rgba(103, 194, 58, 0.15);
  color: var(--el-color-success, #67c23a);
}
.sk-desc {
  font-size: 12px;
  color: var(--v2n-text-dim, #909399);
  margin-top: 2px;
}
.sk-key {
  font-family: ui-monospace, SFMono-Regular, Consolas, monospace;
  font-size: 12px;
  color: var(--v2n-text, #303133);
  background: var(--v2n-panel-2, #f5f7fa);
  border: 1px solid var(--v2n-border, #e4e7ed);
  border-bottom-width: 2px;
  border-radius: 7px;
  padding: 5px 12px;
  min-width: 88px;
  text-align: center;
  cursor: pointer;
  white-space: nowrap;
}
.sk-key:hover {
  border-color: var(--v2n-accent, #3b82f6);
  color: var(--v2n-accent, #3b82f6);
}
.sk-row.recording .sk-key {
  border-color: var(--v2n-accent, #3b82f6);
  color: var(--v2n-accent, #3b82f6);
  animation: sk-pulse 1.2s ease-in-out infinite;
}
@keyframes sk-pulse {
  50% {
    opacity: 0.55;
  }
}
/* 手机端：行距/按键块收紧，标签不换行（板块行 gap 减半、按键块缩窄） */
@media (max-width: 768px) {
  .sk-row {
    gap: 10px;
    padding: 9px 4px;
  }
  .sk-label {
    font-size: 13px;
  }
  .sk-desc {
    font-size: 11px;
  }
  .sk-key {
    min-width: 66px;
    padding: 4px 9px;
    font-size: 11px;
  }
  .sk-group {
    margin: 12px 0 0;
  }
}

/* 常规板块：图三式行布局（标题+描述居左，控件居右，行间分隔线） */
.pref-panel {
  padding: 4px 20px;
  margin-bottom: 16px;
}
/* 下载设置→字幕 PDF 样式默认值：滑条行（标签+滑条+数值）与勾选网格（与导出弹窗同款口径） */
.pdf-pref-sliders {
  display: flex;
  flex-direction: column;
  gap: 2px;
  margin-bottom: 8px;
}
.pdf-pref-slider {
  display: flex;
  align-items: center;
  gap: 12px;
}
.pdf-pref-slider > span {
  width: 72px;
  flex-shrink: 0;
  font-size: 13px;
  color: var(--v2n-text, #303133);
}
.pdf-pref-slider .el-slider {
  flex: 1;
}
.pdf-pref-slider > b {
  width: 46px;
  text-align: right;
  font-variant-numeric: tabular-nums;
  font-size: 12px;
  color: var(--v2n-text-dim, #909399);
  font-weight: 400;
}
.pdf-pref-head {
  display: flex;
  align-items: flex-start;
  gap: 10px;
}
.pdf-pref-head .pref-text {
  flex: 1;
}
.pdf-pref-reset {
  flex-shrink: 0;
}
.pdf-pref-checks {
  display: flex;
  flex-wrap: wrap;
  gap: 2px 18px;
}
.pdf-pref-checks .el-checkbox {
  margin-right: 0;
  height: 26px;
}
/* 字幕 PDF 实时样式预览：白底模拟纸面，字号/间距/徽标随 dlPrefs 1:1 实时变化 */
.pdf-style-preview {
  margin-top: 10px;
}
.psp-tag {
  font-size: 11.5px;
  color: var(--v2n-text-dim, #909399);
  margin-bottom: 6px;
}
.psp-page {
  padding: 14px 16px;
  border: 1px solid var(--el-border-color-lighter);
  border-radius: 8px;
  background: #fff;
}
.psp-line {
  line-height: 1.6;
  color: #1f2329;
}
.psp-no {
  color: #3b82f6;
  font-weight: 600;
  margin-right: 6px;
}
.psp-time {
  color: #8b93a5;
  font-size: 0.82em;
  margin-right: 8px;
  font-variant-numeric: tabular-nums;
}
.psp-spk {
  font-size: 0.72em;
  line-height: 1;
  padding: 2px 6px;
  border-radius: 5px;
  font-weight: 600;
  margin-right: 6px;
  white-space: nowrap;
}
.psp-sec {
  color: #6b7280;
  padding-left: 8px;
}
.psp-note {
  color: #595f6e;
  padding-left: 22px;
}
.pref-row {
  display: flex;
  align-items: center;
  gap: 20px;
  padding: 14px 0;
}
.pref-row + .pref-row {
  border-top: 1px solid var(--v2n-border, #ebeef5);
}
/* 常规页签分组（2026-12-06 整理）：25 项平铺在一屏里靠逐条扫文字才能找到目标，
   按「外观与界面 / 卡片与筛选 / 视频与字幕 / 工作台交互 / 重新生成 / AI 助手与订阅」
   分成 6 组，每组一个 .pref-panel 卡片 + 组标题。组间留白由 .pref-panel 的 margin-bottom 承担。 */
.set-group-title {
  margin: 20px 0 8px;
  font-size: 13px;
  font-weight: 600;
  color: var(--v2n-text-dim);
  letter-spacing: 0.02em;
}
.set-group-title:first-of-type {
  margin-top: 4px;
}
/* 2026-12-14 设置页瘦身：可折叠的高级分组标题 */
.adv-title {
  display: flex;
  align-items: center;
  gap: 8px;
  cursor: pointer;
  user-select: none;
}
.adv-title:hover {
  color: var(--v2n-accent, #3a6ff0);
}
.adv-sub {
  font-weight: 400;
  font-size: 11.5px;
  color: var(--v2n-text-dim, #8b93a5);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.adv-arrow {
  margin-left: auto;
  font-size: 12px;
  color: var(--v2n-text-dim, #8b93a5);
  transition: transform 0.18s;
}
.adv-arrow.open {
  transform: rotate(180deg);
}
/* 组内首行不画顶部分割线（它上方是组标题，不是上一项） */
.pref-panel-group > .pref-row:first-child {
  border-top: none;
}
.pref-text {
  flex: 1;
  min-width: 0;
}
/* 双端独立开关组（2026-12-15：AI 助手自动聚焦 电脑/手机） */
.focus-switches {
  display: flex;
  align-items: center;
  gap: 14px;
  flex: none;
}
.mini-switch {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  font-size: 12px;
  color: var(--v2n-text-dim, #8b93a5);
  white-space: nowrap;
}
.pref-title {
  font-weight: 600;
  font-size: 14px;
  color: var(--v2n-text, #303133);
}
.pref-desc {
  margin-top: 3px;
  color: var(--v2n-text-dim, #8b93a5);
  font-size: 12px;
  line-height: 1.6;
}
/* 批量报价挡位/优惠行（2026-11-09）：标签+数字输入横排 */
.quote-tier-row {
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 6px 0;
}
.quote-tier-label {
  font-size: 13px;
  color: var(--v2n-text-dim, #8b93a5);
  white-space: nowrap;
}
.dict-row {
  display: flex;
  align-items: center;
  gap: 12px;
  padding: 8px 0;
  border-bottom: 1px solid var(--v2n-border, #ebeef5);
}
.dict-row:last-of-type {
  border-bottom: none;
}
.dict-row.dim {
  opacity: 0.55;
}
.dict-main {
  flex: 1;
  min-width: 0;
  display: flex;
  flex-direction: column;
  gap: 2px;
}
.dict-name {
  font-size: 14px;
  font-weight: 600;
  color: var(--v2n-text, #303133);
  display: inline-flex;
  align-items: center;
  gap: 6px;
}
.dict-ops {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-shrink: 0;
}
.dict-upload {
  display: flex;
  align-items: center;
  gap: 10px;
  margin-top: 12px;
}
.learn-set-row {
  display: flex;
  align-items: center;
  gap: 14px;
  margin: 10px 0;
}
.learn-set-label {
  width: 150px;
  flex-shrink: 0;
  font-size: 13.5px;
  color: var(--v2n-text, #303133);
}
/* 供应商/模板卡片列表（CC Switch 风格） */
.list-head {
  display: flex;
  justify-content: space-between;
  align-items: center;
  margin-top: 4px;
}
/* 便携版本地语音识别扩展包卡片 */
.asr-ext-card {
  margin: 4px 0 16px;
  padding: 14px 16px;
  border: 1.5px solid var(--el-border-color-lighter);
  border-radius: 14px;
  background: var(--el-bg-color);
  box-sizing: border-box;
}
.asr-ext-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  flex-wrap: wrap;
}
.asr-ext-title {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
  min-width: 0;
  font-size: 15px;
  font-weight: 600;
  color: var(--el-text-color-primary);
}
.asr-ext-actions {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}
.asr-ext-actions :deep(.el-button + .el-button) {
  margin-left: 0;
}
.asr-ext-desc {
  margin-top: 8px;
  font-size: 13px;
  line-height: 1.65;
  color: var(--el-text-color-secondary);
  word-break: break-word;
}
.asr-ext-meta {
  margin-top: 6px;
  font-size: 12.5px;
  line-height: 1.65;
  color: var(--el-text-color-secondary);
  word-break: break-word;
}
.asr-ext-progress {
  margin-top: 10px;
}
.asr-ext-hint {
  margin-top: 8px;
  font-size: 12px;
  line-height: 1.65;
  color: var(--el-text-color-secondary);
  word-break: break-word;
}
.asr-ext-hint code {
  padding: 0 4px;
  border-radius: 4px;
  background: var(--el-fill-color-light);
  font-size: 11.5px;
}
.asr-ext-alert {
  margin-top: 10px;
}
@media (max-width: 600px) {
  .asr-ext-card {
    padding: 12px;
  }
  .asr-ext-actions {
    width: 100%;
  }
}
.prov-card {
  display: flex;
  align-items: center;
  gap: 14px;
  padding: 16px 18px;
  margin-top: 12px; /* 标题行与首卡的最小间距（与相邻卡片 12px margin 折叠，不影响列表节奏） */
  margin-bottom: 12px;
  background: var(--el-bg-color);
  border: 1.5px solid var(--el-border-color-lighter);
  border-radius: 14px;
  transition: border-color 0.15s, background 0.15s;
  /* 拖动悬浮（position:fixed + 内联 width=边框盒测量值）必须 border-box：content-box 下
     浮动宽度=测量值+左右 padding 36px+边框 3px，手机卡宽 366→405(+11%) 溢出屏边=「变形」 */
  box-sizing: border-box;
}
.prov-card:hover {
  border-color: var(--el-border-color);
}
/* 内置模板卡片（默认模板/灵活总结）：与自定义卡片区分的浅色边框，无拖拽把手 */
.prov-card.prov-builtin {
  border-style: dashed;
}
.prov-card.active {
  border-color: var(--el-color-primary);
  background: var(--el-color-primary-light-9);
}
.avatar {
  width: 42px;
  height: 42px;
  border-radius: 50%;
  display: flex;
  align-items: center;
  justify-content: center;
  font-size: 17px;
  font-weight: 600;
  flex-shrink: 0;
  user-select: none;
}
.avatar.sm {
  width: 32px;
  height: 32px;
  font-size: 14px;
}
.prov-main {
  flex: 1;
  min-width: 0;
}
.prov-name {
  display: flex;
  align-items: center;
  gap: 8px;
  font-size: 15px;
  font-weight: 600;
  color: var(--el-text-color-primary);
}
.prov-sub {
  margin-top: 3px;
  font-size: 13px;
  color: var(--el-text-color-secondary);
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}
.tpl-preview {
  white-space: normal;
  display: -webkit-box;
  -webkit-box-orient: vertical;
  -webkit-line-clamp: 2;
  line-clamp: 2;
  max-height: 38px;
}
.prov-actions {
  display: flex;
  align-items: center;
  gap: 2px;
  flex-shrink: 0;
}
.empty-card {
  margin-top: 12px;
  border: 1.5px dashed var(--el-border-color);
  border-radius: 14px;
  padding: 28px 18px;
  text-align: center;
  color: var(--el-text-color-secondary);
  font-size: 14px;
  margin-bottom: 12px;
}
/* 卡片拖拽排序：把手 + 悬浮卡片 + 落点占位条 */
.drag-handle {
  flex-shrink: 0;
  cursor: grab;
  color: var(--el-text-color-secondary);
  font-size: 15px;
  line-height: 1;
  padding: 8px 2px;
  user-select: none;
  touch-action: none; /* 触屏从把手起拖时不触发页面滚动 */
}
.drag-handle:active {
  cursor: grabbing;
}
.prov-card.prov-drag-float {
  position: fixed;
  z-index: 2600;
  margin: 0;
  pointer-events: none;
  opacity: 0.92;
  box-shadow: var(--el-box-shadow);
}
.prov-drop-slot {
  border: 1.5px dashed var(--el-color-primary);
  border-radius: 14px;
  background: var(--el-color-primary-light-9);
  margin: 12px 0; /* 与卡片上下 12px margin 同节奏，占位不跳动 */
  box-sizing: border-box; /* 同上：height=卡片边框盒测量值，content-box 会多出 3px 边框 */
}
/* 行为开关卡片 */
.opts-card {
  margin-top: 18px;
  border: 1px solid var(--el-border-color-lighter);
  border-radius: 14px;
  padding: 4px 18px;
}
.opt-row {
  display: flex;
  align-items: center;
  gap: 16px;
  padding: 14px 0;
}
.opt-title {
  font-size: 14px;
  font-weight: 600;
  color: var(--el-text-color-primary);
}
.opt-desc {
  margin-top: 2px;
  font-size: 12px;
  color: var(--el-text-color-secondary);
}
/* 添加供应商弹窗：预设网格 */
.dlg-label {
  font-size: 13px;
  font-weight: 600;
  color: var(--el-text-color-regular);
  margin-bottom: 10px;
}
.preset-grid {
  display: grid;
  grid-template-columns: repeat(auto-fill, minmax(150px, 1fr));
  gap: 10px;
}
.preset-tile {
  display: flex;
  align-items: center;
  gap: 10px;
  padding: 10px 12px;
  border: 1.5px solid var(--el-border-color-lighter);
  border-radius: 12px;
  cursor: pointer;
  transition: border-color 0.15s, background 0.15s;
}
.preset-tile:hover {
  border-color: var(--el-border-color);
}
.preset-tile.active {
  border-color: var(--el-color-primary);
  background: var(--el-color-primary-light-9);
}
.tile-name {
  font-size: 13px;
  color: var(--el-text-color-primary);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

/* 图文使用指南 */
.guide-collapse {
  margin-top: 14px;
  --el-collapse-header-height: 46px;
}
.guide-collapse :deep(.el-collapse-item__header) {
  font-weight: 600;
  font-size: 14.5px;
}
.guide-sec {
  line-height: 1.9;
  font-size: 13.5px;
  color: var(--el-text-color-regular);
}
.guide-sec ol,
.guide-sec ul {
  margin: 6px 0;
  padding-left: 20px;
}
.guide-sec li {
  margin: 4px 0;
}
.guide-sec code {
  background: var(--el-fill-color);
  border-radius: 4px;
  padding: 1px 6px;
  font-size: 12.5px;
}
.guide-shot {
  display: block;
  margin: 10px 0 14px;
  border: 1px solid var(--el-border-color-lighter);
  border-radius: 10px;
  overflow: hidden;
  line-height: 0;
  transition: border-color 0.15s;
}
.guide-shot:hover {
  border-color: var(--el-color-primary);
}
.guide-shot img {
  display: block;
  width: 100%;
  height: auto;
}
.guide-keys {
  border-collapse: collapse;
  margin: 8px 0 12px;
  font-size: 13.5px;
}
.guide-keys th,
.guide-keys td {
  border: 1px solid var(--el-border-color-lighter);
  padding: 4px 14px;
  text-align: left;
}
.guide-keys th {
  background: var(--el-fill-color-light);
  font-weight: 600;
}

/* ---------- 设置项说明块 + 操作按钮行（Cookie / 词典 API 等） ---------- */
.set-block + .set-block {
  margin-top: 18px;
}
.set-h3 {
  margin: 0 0 6px;
  font-size: 15px;
}
.set-desc {
  margin: 0 0 8px;
  font-size: 13px;
  line-height: 1.65;
  color: var(--v2n-text-dim);
}
/* 按钮行必须可换行：窄屏（360px 级）下「保存 YouTube Cookie + 清除已存 Cookie」两枚
   中文长标签装不下一行，nowrap 会顶出面板被裁剪（=用户反馈的「Cookie 横向溢出」） */
.set-actions {
  display: flex;
  flex-wrap: wrap;
  gap: 10px;
  margin-top: 12px;
}
/* EP 相邻按钮自带 margin-left:12px，会叠加在 gap 上并阻止收缩，这里归零统一走 gap */
.set-actions .el-button {
  margin-left: 0;
}
.set-hint {
  align-self: center;
  font-size: 12px;
  color: var(--v2n-text-dim);
}
.set-note {
  margin-top: 14px;
}
.set-note :deep(.el-alert__content) {
  font-size: 12.5px;
  line-height: 1.6;
}

/* ---------- 手机端：供应商卡装不下时操作钮整组换行，名称区保底不被挤扁 ---------- */
@media (max-width: 768px) {
  .prov-card {
    flex-wrap: wrap;
    row-gap: 8px;
  }
  .prov-main {
    min-width: 150px;
  }
  .prov-actions {
    margin-left: auto;
  }
  .prov-sub {
    white-space: normal;
    word-break: break-all;
  }
  /* 8 个页签窄屏改原生横向滑动：隐藏 EP 的左右箭头滚动模式，手机上直接滑页签更顺手。
     el-tabs 内部 DOM 无本组件 scoped 属性，必须 :deep() 穿透 */
  :deep(.el-tabs__nav-scroll) {
    overflow-x: auto;
    scrollbar-width: none;
    /* 水平手势不交给浏览器（它对这个容器的手势滚动判定失效、还会抢走触摸流）——
       由 bindTabsTouchDrag 的 touch 流全程驱动 scrollLeft；纵向仍交浏览器滚页面 */
    touch-action: pan-y;
  }
  :deep(.el-tabs__nav-scroll)::-webkit-scrollbar {
    display: none;
  }
  :deep(.el-tabs__nav-prev),
  :deep(.el-tabs__nav-next) {
    display: none;
  }
  :deep(.el-tabs__nav-wrap.is-scrollable) {
    /* EP 认为需要滚动时会加 is-scrollable，此处去掉其预留的箭头内边距，让 nav 铺满滑动手感 */
    padding: 0;
    box-sizing: border-box;
  }
  /* EP 还会用 inline transform 把 nav 平移到激活页签（为隐藏的箭头滚动服务）——与上面的原生
     overflow 滚动叠加成双重位移，页签条能一直往左滚出内容边界（2026-11-04 真机反馈）。
     手机端禁掉 transform，只留原生滚动：滚动范围=内容宽-容器宽，滚到头自然停 */
  :deep(.el-tabs__nav) {
    transform: none !important;
  }
  /* 常规页偏好行：下拉内联 150px 收窄，给左侧长描述让出更多宽度 */
  .pref-row .el-select {
    width: 128px !important;
  }
  /* 播放器设置行（label 固定 150px + 下拉 240px 窄屏必然溢出）：改纵向堆叠，控件占满整行 */
  .learn-set-row {
    flex-wrap: wrap;
    row-gap: 6px;
  }
  .learn-set-label {
    width: auto;
    min-width: 112px;
  }
  .learn-set-row .el-select,
  .learn-set-row .el-input-number {
    width: 100% !important; /* 覆盖内联 240px/160px */
  }
  .learn-set-row .muted {
    flex-basis: 100%; /* 停顿秒说明文字换到控件下方整行 */
  }

  /* ---------- 手机端：设置页文字密度整体收紧（用户反馈「一屏文字太多」） ----------
     面板内边距、行距、说明字号同步压缩；说明仍保留，只是不再一行占三行高度 */
  .panel {
    padding: 14px;
  }
  .pref-panel {
    padding: 2px 14px;
  }
  /* 批量报价挡位行：窄屏允许换行，避免标签+两个数字输入挤爆 */
  .quote-tier-row {
    flex-wrap: wrap;
    row-gap: 4px;
  }
  .panel h3 {
    font-size: 15px;
  }
  .pref-row,
  .opt-row {
    padding: 11px 0;
    gap: 12px;
  }
  .focus-switches {
    flex-direction: column;
    align-items: flex-end;
    gap: 6px;
  }
  .pref-title,
  .opt-title {
    font-size: 13.5px;
  }
  .pref-desc,
  .opt-desc {
    font-size: 11.5px;
    line-height: 1.5;
  }
  .opts-card {
    padding: 2px 14px;
    margin-top: 14px;
  }
  .set-desc {
    font-size: 12px;
    line-height: 1.55;
  }
  /* 按钮行：等分占满整行（装不下自动换行，每个按钮各自整行），不再挤在右侧被裁 */
  .set-actions .el-button {
    flex: 1 1 auto;
  }
  .set-note {
    margin-top: 12px;
  }
  .set-note :deep(.el-alert__content),
  .el-tab-pane :deep(.el-alert__content) {
    font-size: 12px;
    line-height: 1.55;
  }
  /* 词典库行：操作钮在窄屏换到信息区下方，避免名称/词数被压成一列 */
  .dict-row {
    flex-wrap: wrap;
    row-gap: 6px;
  }
  .dict-ops {
    margin-left: auto;
  }
  .dict-upload {
    flex-wrap: wrap;
    row-gap: 6px;
  }
}

/* ---------- 文字大小（设置→常规）：双滑块 + 字幕/总结实时预览 + 重置 ---------- */
.text-size-panel {
  padding: 2px 12px 12px;
  margin: -4px 0 8px;
  border: 1px solid var(--v2n-border);
  border-radius: 8px;
  background: var(--v2n-panel-2, transparent);
}
.ts-row {
  display: flex;
  align-items: center;
  gap: 12px;
  margin: 10px 0 6px;
}
.ts-label {
  flex-shrink: 0;
  width: 40px;
  font-size: 13px;
  color: var(--v2n-text);
}
.ts-slider {
  flex: 1;
}
.ts-val {
  flex-shrink: 0;
  width: 48px;
  text-align: right;
  font-size: 12px;
  color: var(--v2n-text-dim);
  font-variant-numeric: tabular-nums;
}
/* 字幕预览：仿视频叠加气泡（黑底圆角白字），主行随滑块、副行 0.85em 与播放器同比例 */
.ts-sub-preview {
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 4px;
  padding: 12px 10px;
  margin: 4px 0 10px;
  background: rgba(0, 0, 0, 0.82);
  color: #fff;
  border-radius: 8px;
  text-align: center;
}
.ts-sub-preview .ts-sec-line {
  font-size: 0.85em;
  color: rgba(255, 255, 255, 0.88);
}
/* 文稿预览：仿文稿行（灰时间戳 + 文本行） */
.ts-tx-preview {
  display: flex;
  align-items: baseline;
  gap: 10px;
  padding: 8px 12px;
  margin: 4px 0 10px;
  border: 1px solid var(--v2n-border);
  border-radius: 8px;
}
.ts-tx-time {
  flex-shrink: 0;
  font-size: 12px;
  color: var(--v2n-text-dim);
  font-variant-numeric: tabular-nums;
}
.ts-tx-text {
  color: var(--v2n-text);
  line-height: 1.5;
  word-break: break-word;
}
/* 总结预览：与总结页签排版同款（标题下划线 + 1.75 行高） */
.ts-sum-preview {
  padding: 10px 14px;
  border: 1px dashed var(--v2n-border);
  border-radius: 8px;
  color: var(--v2n-text);
  line-height: 1.75;
}
.ts-sum-preview p {
  margin: 0;
}
.ts-sum-preview .ts-sum-h {
  margin-bottom: 6px;
  padding-bottom: 4px;
  border-bottom: 1px solid var(--v2n-border);
  color: var(--v2n-accent);
  font-size: 1.14em;
  font-weight: 600;
}
/* ---------- Cookie管理卡片（2026-11-20 卡片化改版） ---------- */
.ck-grid {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 14px;
}
.ck-card {
  border: 1px solid var(--v2n-border);
  border-radius: 10px;
  padding: 14px 16px;
  background: var(--el-bg-color);
}
.ck-card-empty {
  border-style: dashed;
  opacity: 0.92;
}
.ck-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
}
.ck-head .set-h3 {
  margin: 0;
}
.ck-state {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  font-size: 13px;
  color: var(--el-text-color-secondary);
  white-space: nowrap;
}
.ck-dot {
  width: 8px;
  height: 8px;
  border-radius: 50%;
  background: var(--el-text-color-placeholder);
  flex: none;
}
.ck-st-ok {
  color: var(--el-color-success);
}
.ck-st-ok .ck-dot {
  background: var(--el-color-success);
}
.ck-st-expired,
.ck-st-invalid {
  color: var(--el-color-danger);
}
.ck-st-expired .ck-dot,
.ck-st-invalid .ck-dot {
  background: var(--el-color-danger);
}
.ck-meta {
  margin: 10px 0;
  font-size: 13px;
  color: var(--el-text-color-regular);
  display: grid;
  gap: 4px;
}
.ck-meta p {
  margin: 0;
  line-height: 1.5;
}
.ck-meta span {
  color: var(--el-text-color-secondary);
  margin-right: 6px;
}
.ck-meta .ck-check {
  font-style: normal;
  margin-left: 8px;
}
.ck-meta .ck-check.ok {
  color: var(--el-color-success);
}
.ck-meta .ck-check.bad {
  color: var(--el-color-danger);
}
/* 按钮行用 gap 排布：EP 相邻按钮默认 margin-left 12px 会叠加 gap（间距坑），统一归零 */
.ck-actions {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
  align-items: center;
}
.ck-actions .el-button {
  margin-left: 0;
}
.ck-import-row {
  display: flex;
  align-items: center;
  gap: 10px;
  margin-top: 14px;
}
.ck-import-label {
  font-size: 13px;
  color: var(--el-text-color-secondary);
  white-space: nowrap;
}
.ck-qr {
  text-align: center;
}
.ck-qr img {
  width: 220px;
  height: 220px;
  border-radius: 8px;
  border: 1px solid var(--v2n-border);
  background: #fff;
}
.ck-qr-empty {
  width: 220px;
  height: 220px;
  line-height: 220px;
  margin: 0 auto;
  border: 1px dashed var(--v2n-border);
  border-radius: 8px;
  color: var(--el-text-color-secondary);
  font-size: 13px;
}
.ck-qr-state {
  margin: 10px 0 4px;
  font-size: 14px;
  color: var(--el-text-color-regular);
}
.ck-qr-state.ok {
  color: var(--el-color-success);
}
.ck-qr-tip {
  margin: 0;
  font-size: 12px;
  color: var(--el-text-color-secondary);
}
@media (max-width: 768px) {
  .ck-grid {
    grid-template-columns: 1fr;
  }
  .ck-card {
    padding: 12px;
  }
}

/* #65 长期记忆面板 */
.mem-row {
  display: flex;
  align-items: flex-start;
  gap: 10px;
  padding: 10px 12px;
  border: 1px solid var(--v2n-border, #e5e7eb);
  border-radius: 10px;
  margin-top: 8px;
}
.mem-main { flex: 1; min-width: 0; }
.mem-head { display: flex; align-items: center; gap: 8px; flex-wrap: wrap; }
.mem-title { font-size: 13.5px; }
.mem-meta { font-size: 12px; }
.mem-content {
  margin-top: 4px;
  font-size: 13px;
  color: var(--v2n-text-dim, #6b7280);
  white-space: pre-wrap;
  word-break: break-word;
}
.mem-acts { display: flex; flex-shrink: 0; gap: 2px; }
@media (max-width: 768px) {
  .mem-row { flex-direction: column; }
  .mem-acts { align-self: flex-end; }
}
</style>
