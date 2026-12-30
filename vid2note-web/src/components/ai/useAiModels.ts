import { computed, ref, type Ref } from 'vue'
import type { Router } from 'vue-router'
import { fetchAiChatConfig, type AiChatConfig } from '@/api/aiChat'
import { checkModelHealth as checkModelHealthApi, getProviderSettings } from '@/api/providers'
import { MODEL_HEALTH_TTL_MS, getModelHealthMap, parseResetAtLocal, setModelHealth } from '@/utils/modelHealth'
import type { ChatModelOption, ChatProviderGroup, ModelHealthState, ThinkingDepth } from './types'
import { thinkDepths, healthDetailOf, healthLabelOf, healthStateOf } from './model'
import { t as tr } from '@/i18n'

export interface AiModelsCtx {
  open: Ref<boolean>
  chatCfg: Ref<AiChatConfig | null>
  router: Router
  closeSheet: () => void
  historyOpen: Ref<boolean>
  chatCtxBudget: Ref<number>
}

/** 对话模型选择、思考深度与模型健康状态（从 AiAssistant 拆出） */
export function useAiModels(ctx: AiModelsCtx) {
  const { open, chatCfg, router, closeSheet, historyOpen, chatCtxBudget } = ctx

const PROVIDER_KEY = 'v2n_ai_provider'
const chatProviders = ref<ChatModelOption[]>([])
/** 当前选中的模型 id（null=跟随默认口径，即 AI 助手用途 / 大模型用途） */
const pickedProviderId = ref<number | null>(Number(localStorage.getItem(PROVIDER_KEY)) || null)
/** 当前实际生效的模型名（服务端回传，可能与 pickedProviderId 不同——指定的模型失效时会回退） */
const activeProviderName = computed(() => {
  const name = chatCfg.value?.providerName
  const model = chatCfg.value?.model
  return [name, model].filter(Boolean).join(' · ') || tr('ai.14fd2833')
})
/** 当前生效的模型行 id（高亮模型卡片；服务端按实际生效回传，失效回退时也对得上） */
const activeModelId = computed<number | null>(() => chatCfg.value?.providerId ?? pickedProviderId.value ?? null)
/** 按供应商分组（模型面板：供应商分组标题 + 模型列表） */
const chatProviderGroups = computed(() => {
  const groups: ChatProviderGroup[] = []
  const byId = new Map<number, ChatProviderGroup>()
  for (const p of chatProviders.value) {
    let g = byId.get(p.providerId)
    if (!g) {
      g = { providerId: p.providerId, providerName: p.providerName, providerPreset: p.providerPreset || '', models: [] }
      byId.set(p.providerId, g)
      groups.push(g)
    }
    g.models.push(p)
  }
  return groups
})
/** 模型面板只展示「当前正在使用的供应商」及其添加的模型（2026-12-21 用户反馈：不列其它供应商与模型；
 *  切换供应商走「管理模型」进设置→供应商修改用途/模型）。
 *  当前模型取服务端实际生效的 chatCfg.providerId（失效回退时也对得上）；找不到时不展示模型卡片。 */
const activeProviderGroup = computed(() => {
  const id = activeModelId.value
  if (id == null) return null
  return chatProviderGroups.value.find((g) => g.models.some((m) => m.id === id)) ?? null
})
/* ---------- 2026-12-22 模型选择浮层（参考图重设计）：锚定输入栏上方 ----------
 * 主视图：当前供应商头（logo + 名称 + API + ›）+ 模型搜索/列表 + 思考深度滑杆；
 * 点供应商头进入「上一步」视图：配置了语言模型的供应商列表（当前打勾）+ 底部「管理模型」进设置。
 * 主视图仍默认只展示当前正在使用的供应商及其模型（不把全部供应商铺在主视图）。 */
const modelPanelStep = ref<'models' | 'providers'>('models')
const modelSearch = ref('')
const modelPanelProviderId = ref<number | null>(null)
const modelPanelGroup = computed(() => {
  if (modelPanelProviderId.value != null) {
    const g = chatProviderGroups.value.find((x) => x.providerId === modelPanelProviderId.value)
    if (g) return g
  }
  return activeProviderGroup.value
})
const modelPanelModels = computed(() => {
  const q = modelSearch.value.trim().toLowerCase()
  const models = modelPanelGroup.value?.models ?? []
  return q ? models.filter((m) => (m.model || '').toLowerCase().includes(q)) : models
})
function openProviderStep() {
  modelSearch.value = ''
  modelPanelStep.value = 'providers'
}
function backToModels() {
  modelSearch.value = ''
  modelPanelStep.value = 'models'
}
function pickPanelProvider(g: { providerId: number }) {
  modelPanelProviderId.value = g.providerId
  modelSearch.value = ''
  modelPanelStep.value = 'models'
}
/** 思考深度（2026-12-21 模型面板图七）：不思考 / 低 / 高 / 最高 → 随请求 thinkingDepth 下发。
 *  设备本地记忆（v2n_ai_thinking_depth）；未设置时跟随全局「关闭深度思考」开关（chatCfg.thinkingOn）。 */
const THINK_DEPTH_KEY = 'v2n_ai_thinking_depth'
function readStoredDepth(): ThinkingDepth | null {
  try {
    const v = localStorage.getItem(THINK_DEPTH_KEY)
    return v === 'off' || v === 'low' || v === 'high' || v === 'max' ? v : null
  } catch {
    return null
  }
}
const storedThinkingDepth = ref<ThinkingDepth | null>(readStoredDepth())
const currentThinkingDepth = computed<ThinkingDepth>(() => {
  const s = storedThinkingDepth.value
  if (chatCfg.value?.thinkingFixedOn && s === 'off') return 'high' // 恒开模型不能选不思考
  if (s) return s
  if (chatCfg.value && chatCfg.value.thinkingOn === false) return 'off'
  return 'high'
})
function setThinkingDepth(v: ThinkingDepth) {
  if (v === 'off' && chatCfg.value?.thinkingFixedOn) return
  storedThinkingDepth.value = v
  try { localStorage.setItem(THINK_DEPTH_KEY, v) } catch { /* ignore */ }
}
/** 思考深度滑杆（参考图：绿→青→蓝渐变轨道 + 白色圆钮，四档对应 不思考/低/高/最高） */
const depthIndex = computed(() => {
  const i = thinkDepths().findIndex((d) => d.value === currentThinkingDepth.value)
  return i < 0 ? 2 : i
})
/** 输入框工具行模型胶囊文案（图五：「模型名 + 深度短名」，如 deepseek-v4.1-flash 高） */
const modelChipText = computed(() => {
  const model = chatCfg.value?.model || chatCfg.value?.providerName || tr('ai.63496f44')
  const d = thinkDepths().find((x) => x.value === currentThinkingDepth.value)
  return d ? `${model} ${d.short}` : model
})
const modelChipHealth = computed<ModelHealthState>(() => {
  const id = activeModelId.value
  if (id == null) return 'unknown'
  const found = chatProviders.value.find((m) => m.id === id)
  return found ? healthStateOf(found) : 'unknown'
})
const modelChipTitle = computed(() => {
  const found = chatProviders.value.find((m) => m.id === activeModelId.value)
  const state = modelChipHealth.value
  const detail = found ? healthDetailOf(found) : ''
  return tr('ai.a4f32700', [activeProviderName.value, healthLabelOf(state), detail ? ` · ${detail}` : '', thinkDepths().find((x) => x.value === currentThinkingDepth.value)?.label || tr('ai.81c2fa31')])
})
/** 运行时判断模型还能不能用：只对模型/账号不可用类错误（401/403/404/429 配额 Key 模型不存在）标红；
 *  400 请求格式错误（如历史消息角色不合法）属于请求侧问题，不代表模型不可用，不能标红（2026-12-22 修复误标）。 */
function isModelCallError(msg: string | null | undefined): boolean {
  const m = msg || ''
  if (/invalid_request_error|must follow a user message|LLM\s*调用失败\(400\)|bad_request/i.test(m)) return false
  return /LLM\s*调用失败\((401|403|404|429|5\d\d)\)|insufficient_quota|invalid[_ ]?api[_ ]?key|invalid[_ ]?key|unauthorized|authentication|model[_ ]?not[_ ]?found|does not exist|配额|余额|额度|欠费|Key[^。]{0,8}(无效|错误|过期)|token-plan.*quota/i.test(m)
}
function markActiveModelHealth(ok: boolean, msg?: string) {
  const id = activeModelId.value
  if (id == null) return
  const retryAt = ok ? null : parseResetAtLocal(msg) ?? null
  setModelHealth(id, ok, msg, retryAt)
  const found = chatProviders.value.find((m) => m.id === id)
  if (found) {
    found.healthOk = ok
    found.healthMsg = ok ? '' : (msg || '').slice(0, 500)
    found.healthCheckedAt = Date.now()
    found.healthRetryAt = retryAt
    found.checking = false
  }
}

/** 自动可用性检测（A+C）：打开模型面板/切换模型时后台调用；10 分钟缓存内复用，配额耗尽冷却期内不重复请求 */
async function checkModelHealthOption(id: number, force = false) {
  const m = chatProviders.value.find((x) => x.id === id)
  if (!m || m.checking) return
  const now = Date.now()
  if (!force) {
    if (m.healthOk === false && m.healthRetryAt != null && m.healthRetryAt > now) return
    if (m.healthCheckedAt != null && now - m.healthCheckedAt < MODEL_HEALTH_TTL_MS) return
  }
  m.checking = true
  try {
    const r = await checkModelHealthApi(id, force)
    m.healthOk = !!r.ok
    m.healthMsg = r.message || ''
    m.healthCheckedAt = r.checkedAt || Date.now()
    m.healthRetryAt = r.retryAt ?? null
    setModelHealth(id, m.healthOk, m.healthMsg, m.healthRetryAt)
  } catch {
    /* 检测接口失败：保留原有状态，不清空 */
  } finally {
    m.checking = false
  }
}
function ensureActiveModelHealth() {
  const id = activeModelId.value
  if (id != null) void checkModelHealthOption(id)
}

async function loadChatProviders() {
  try {
    const s = await getProviderSettings()
    const health = getModelHealthMap()
    const opts: ChatModelOption[] = []
    for (const p of s.providers) {
      for (const m of p.models) {
        if (m.kind === 'llm') {
          // 2026-12-22 A+C：服务端健康状态优先（跨设备）；旧接口/探针无 healthOk 字段时回退本地缓存；否则未检测（灰）
          let healthOk: boolean | null = null
          let healthMsg = ''
          let healthCheckedAt: number | null = null
          let healthRetryAt: number | null = null
          if (m.healthOk !== undefined) {
            if (m.healthOk !== null) {
              healthOk = !!m.healthOk
              healthMsg = m.healthMsg || ''
              healthCheckedAt = m.healthCheckedAt ?? null
              healthRetryAt = m.healthRetryAt ?? null
            }
          } else {
            const h = health[String(m.id)]
            if (h) {
              healthOk = !!h.ok
              healthMsg = h.msg || ''
              healthCheckedAt = h.at || null
              healthRetryAt = h.retryAt ?? null
            }
          }
          opts.push({
            id: m.id,
            providerId: p.id,
            providerName: p.name,
            providerPreset: p.preset || '',
            model: m.model || tr('ai.14fd2833'),
            healthOk,
            healthMsg,
            healthCheckedAt,
            healthRetryAt,
            checking: false,
            vision: m.visionSupported === true,
            webSearch: m.webSearchSupported === true,
          })
        }
      }
    }
    chatProviders.value = opts
  } catch {
    chatProviders.value = [] // 拉取失败=模型面板显示空态（不影响对话）
  }
}

/** 切卡：写偏好 → 重拉能力配置（视觉/模型能力跟随新卡） */
async function onPickProvider(id: number | null) {
  pickedProviderId.value = id
  try {
    if (id) localStorage.setItem(PROVIDER_KEY, String(id))
    else localStorage.removeItem(PROVIDER_KEY)
  } catch { /* ignore */ }
  await loadConfig()
  if (pickedProviderId.value && chatCfg.value?.providerId !== pickedProviderId.value) {
    // 服务端回退说明该卡已不可用（被删/停用）→ 清掉本地偏好，回到跟随默认
    pickedProviderId.value = null
    try { localStorage.removeItem(PROVIDER_KEY) } catch { /* ignore */ }
  }
}
/** 模型面板点选模型：关闭面板 → 切卡重拉配置 */
async function onPickModelFromSheet(m: ChatModelOption) {
  closeSheet()
  await onPickProvider(m.id)
  // 2026-12-22 A+C：切换模型后后台自动检测一次（缓存内/冷却期内自动跳过）
  void checkModelHealthOption(m.id)
}
/** 管理模型：去设置 → 供应商（可修改供应商、增删模型、调整「AI 助手」用途） */
function goProviderSettings() {
  closeSheet()
  historyOpen.value = false
  open.value = false
  void router.push({ path: '/settings', query: { tab: 'providers' } })
}

async function loadConfig() {
  try {
    chatCfg.value = await fetchAiChatConfig(pickedProviderId.value)
    // 上下文档位下发（2026-11-18 文稿全量注入）：页面上下文提供者（Player noteCtxProvider）读此预算分配注入量
    chatCtxBudget.value = chatCfg.value.ctxBudget ?? 16000
  } catch { /* 配置拉取失败：沿用旧值；视觉/模型信息保持默认 */ }
}

  return {
    pickedProviderId, activeModelId, chatProviderGroups, modelPanelStep, modelSearch,
    modelPanelProviderId, modelPanelGroup, modelPanelModels, openProviderStep, backToModels,
    pickPanelProvider, storedThinkingDepth, setThinkingDepth, depthIndex, modelChipText,
    modelChipHealth, modelChipTitle, isModelCallError, markActiveModelHealth,
    ensureActiveModelHealth, loadChatProviders, onPickModelFromSheet, goProviderSettings, loadConfig,
  }
}
