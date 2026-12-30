import { computed, inject, onBeforeUnmount, reactive, ref, watch, type InjectionKey } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import {
  addProviderModel,
  createProvider,
  deleteProvider as apiDeleteProvider,
  deleteProviderModel,
  fetchProviderModels,
  getProviderSettings,
  testProviderModel,
  updateProvider,
  type ModelKind,
  type ProviderDetailVO,
  type ProviderModelVO,
  type ProviderRole,
  type ProviderRolesVO,
} from '@/api/providers'
import { PROVIDER_PRESETS, avatarOf, defaultModelFor, findPreset, presetLogo, presetSupportsKind, type ProviderPreset } from '@/presets/providers'
import { testAsr, testLlm } from '@/api/settings'
import { parseResetAtLocal, setModelHealth } from '@/utils/modelHealth'
import type { ProviderTestResult } from '@/api/types'
import { modelText } from './providerMeta'
import { t as tr } from '@/i18n'

export interface FormModelRow {
  kind: ModelKind
  model: string
}

/** 供应商设置状态（2026-12-25 从 Settings.vue 抽出）：列表/用途信息、模型菜单、添加/编辑弹层与模型级操作 */
export function useProviderSettings() {
  const providers = ref<ProviderDetailVO[]>([])
  const roles = ref<ProviderRolesVO>({ llm: null, chat: null, asr: null })

  const modelById = computed(() => {
    const map = new Map<number, { model: ProviderModelVO; provider: ProviderDetailVO }>()
    for (const p of providers.value) {
      for (const m of p.models) map.set(m.id, { model: m, provider: p })
    }
    return map
  })
  function roleModelOf(role: ProviderRole) {
    const id = roles.value[role]
    return id != null ? (modelById.value.get(id) ?? null) : null
  }
  function roleInfo(role: ProviderRole): { provider: string; model: string; unset: boolean; text: string } {
    const hit = roleModelOf(role)
    if (hit) return { provider: hit.provider.name, model: modelText(hit.model, hit.provider), unset: false, text: '' }
    if (role === 'chat') {
      const llm = roleModelOf('llm')
      return {
        provider: '',
        model: '',
        unset: true,
        text: llm ? tr('settings.4e6125e6', [llm.provider.name, modelText(llm.model, llm.provider)]) : tr('settings.f8091b4c'),
      }
    }
    if (role === 'asr') return { provider: '', model: '', unset: true, text: tr('settings.54574e6e') }
    return { provider: '', model: '', unset: true, text: tr('settings.8cfda1d9') }
  }
  function currentModelVision(p: ProviderDetailVO): boolean {
    const m = displayModelOf(p)
    return currentModelKind(p) === 'llm' && m?.visionSupported === true
  }
  function currentModelWebSearch(p: ProviderDetailVO): boolean {
    const m = displayModelOf(p)
    return currentModelKind(p) === 'llm' && m?.webSearchSupported === true
  }
  function rolesOfModel(m: ProviderModelVO): { role: ProviderRole; label: string }[] {
    const out: { role: ProviderRole; label: string }[] = []
    if (roles.value.llm === m.id) out.push({ role: 'llm', label: tr('settings.ab2202a6') })
    if (roles.value.chat === m.id) out.push({ role: 'chat', label: tr('settings.07b85949') })
    if (roles.value.asr === m.id) out.push({ role: 'asr', label: tr('settings.ca8e3370') })
    return out
  }
  function providerAvatar(p: ProviderDetailVO) {
    // 2026-12-21：预设供应商优先显示官方 logo（本地图片）；未知预设/无 logo 回退字符头像
    const logo = presetLogo(p.preset)
    if (logo) {
      return { style: { background: '#fff', border: '1px solid var(--el-border-color-lighter)' }, glyph: '', logo }
    }
    const a = avatarOf(p.kind, p.preset, p.name)
    return { style: { background: `${a.color}1A`, color: a.color, border: `1px solid ${a.color}40` }, glyph: a.glyph, logo: '' }
  }
  function providerSub(p: ProviderDetailVO): string {
    if (p.preset === 'local') return tr('settings.2c5bb9f9')
    if (p.preset === 'volcano' && !p.baseUrl) return tr('settings.ca8f25ac')
    return p.baseUrl || '—'
  }

  /** 当前语音识别模型：说话人分离只在火山 ASR 或内置 FunASR 支持 */
  const activeAsrModel = computed(() => roleModelOf('asr'))
  const asrDiarizationSupported = computed(() => {
    const a = activeAsrModel.value
    return !a || ['volcano', 'local'].includes(a.provider.preset || '')
  })
  const asrDiarizationReason = computed(() => {
    const a = activeAsrModel.value
    if (!a || ['volcano', 'local'].includes(a.provider.preset || '')) return ''
    return tr('settings.03a38a3d', [a.provider.name, modelText(a.model, a.provider)])
  })

  async function loadProviders() {
    try {
      const s = await getProviderSettings()
      providers.value = s.providers
      roles.value = s.roles
    } catch (e) {
      ElMessage.error(e instanceof Error ? e.message : tr('settings.80a11e13'))
    }
  }

  /* 供应商卡片默认只展示一个模型：优先当前用途使用的模型，否则首个；点击在卡片上层浮出已添加模型列表切换 */
  const selectedModelByProvider = reactive<Record<number, number>>({})
  /** 浮层菜单（fixed 定位在触发模型行下方/上方，不撑开卡片） */
  const modelMenu = reactive({ providerId: null as number | null, top: 0, left: 0, width: 0 })
  const modelMenuProvider = computed(() => providers.value.find((p) => p.id === modelMenu.providerId) ?? null)
  const menuCurrentModelId = computed(() => (modelMenuProvider.value ? displayModelOf(modelMenuProvider.value)?.id ?? null : null))
  function closeModelMenu() {
    modelMenu.providerId = null
  }
  function onModelMenuDocDown(e: PointerEvent) {
    const t = e.target as HTMLElement | null
    if (t?.closest('.prov-model-overlay')) return
    if (t?.closest('.prov-model-current')) return
    closeModelMenu()
  }
  function onModelMenuKey(e: KeyboardEvent) {
    if (e.key === 'Escape') closeModelMenu()
  }
  function onModelMenuScroll(e: Event) {
    const t = e.target as HTMLElement | null
    if (t?.closest?.('.prov-model-overlay')) return
    closeModelMenu()
  }
  function onModelMenuResize() {
    closeModelMenu()
  }
  function stopModelMenuListeners() {
    document.removeEventListener('pointerdown', onModelMenuDocDown, true)
    window.removeEventListener('keydown', onModelMenuKey)
    window.removeEventListener('scroll', onModelMenuScroll, true)
    window.removeEventListener('resize', onModelMenuResize)
  }
  watch(
    () => modelMenu.providerId,
    (v) => {
      stopModelMenuListeners()
      if (v != null) {
        document.addEventListener('pointerdown', onModelMenuDocDown, true)
        window.addEventListener('keydown', onModelMenuKey)
        window.addEventListener('scroll', onModelMenuScroll, true)
        window.addEventListener('resize', onModelMenuResize)
      }
    },
  )
  onBeforeUnmount(stopModelMenuListeners)

  function displayModelOf(p: ProviderDetailVO): ProviderModelVO | null {
    const sel = selectedModelByProvider[p.id]
    if (sel != null) {
      const hit = p.models.find((m) => m.id === sel)
      if (hit) return hit
    }
    for (const rid of [roles.value.llm, roles.value.chat, roles.value.asr]) {
      if (rid != null) {
        const hit = p.models.find((m) => m.id === rid)
        if (hit) return hit
      }
    }
    return p.models[0] ?? null
  }
  function currentModelText(p: ProviderDetailVO): string {
    const m = displayModelOf(p)
    return m ? modelText(m, p) : ''
  }
  function currentModelKind(p: ProviderDetailVO): ModelKind {
    return displayModelOf(p)?.kind ?? 'llm'
  }
  function currentModelRoles(p: ProviderDetailVO) {
    const m = displayModelOf(p)
    return m ? rolesOfModel(m) : []
  }
  function toggleProviderModels(p: ProviderDetailVO, e?: Event) {
    if (p.models.length <= 1) return
    if (modelMenu.providerId === p.id) {
      closeModelMenu()
      return
    }
    const row = (e?.currentTarget as HTMLElement | null) ?? null
    const rect = row?.getBoundingClientRect()
    if (!rect) return
    const vw = window.innerWidth
    const vh = window.innerHeight
    const width = Math.min(rect.width, vw - 16)
    const left = Math.max(8, Math.min(rect.left, vw - width - 8))
    const listH = Math.min(p.models.length * 44 + 12, 300)
    const spaceBelow = vh - rect.bottom - 12
    const spaceAbove = rect.top - 12
    let top = spaceBelow >= listH || spaceBelow >= spaceAbove ? rect.bottom + 4 : Math.max(8, rect.top - Math.min(listH, spaceAbove) - 4)
    top = Math.max(8, Math.min(top, vh - Math.min(listH, vh - 16) - 8))
    modelMenu.providerId = p.id
    modelMenu.top = top
    modelMenu.left = left
    modelMenu.width = width
  }
  function selectProviderModel(p: ProviderDetailVO, m: ProviderModelVO) {
    selectedModelByProvider[p.id] = m.id
    closeModelMenu()
  }
  function selectMenuModel(m: ProviderModelVO) {
    const p = modelMenuProvider.value
    if (p) selectProviderModel(p, m)
  }
  function clearModelSelection() {
    for (const k of Object.keys(selectedModelByProvider)) delete selectedModelByProvider[Number(k)]
  }
  function testCurrentModel(p: ProviderDetailVO) {
    const m = displayModelOf(p)
    if (m) void testModel(m, p)
  }

  /* 供应商添加/编辑弹窗（参考 Mika：选预设 → 填 Key/地址 → 可添加多个模型 → 测试并保存） */
  const provDialog = reactive({
    visible: false,
    editing: null as ProviderDetailVO | null,
    presetKey: '',
    filter: 'all' as 'all' | 'llm' | 'asr',
    search: '',
    form: { name: '', baseUrl: '', apiKey: '', extra: '', models: [] as FormModelRow[] },
  })
  const provSaving = ref(false)
  const provTesting = ref(false)
  const provTestResult = ref<ProviderTestResult | null>(null)
  const dialogPreset = computed<ProviderPreset | null>(() => findPreset(provDialog.presetKey) ?? null)
  const dialogPresets = computed(() => {
    const q = provDialog.search.trim().toLowerCase()
    const list = PROVIDER_PRESETS.filter((p) => {
      if (p.key === 'local') return false // 内置 FunASR 自动存在，无需重复添加
      const okFilter = provDialog.filter === 'all' || p.kinds.includes(provDialog.filter)
      const okSearch = !q || p.label.toLowerCase().includes(q) || p.key.toLowerCase().includes(q)
      return okFilter && okSearch
    })
    // 2026-12-21 用户需求：自定义放最前面（其余保持预设目录顺序）
    return list.sort((a, b) => Number(b.key === 'custom') - Number(a.key === 'custom'))
  })
  const provTitle = computed(() => (provDialog.editing ? tr('settings.b63f56af') : tr('settings.c4719e4a')))
  const apiKeyPlaceholder = computed(() =>
    provDialog.editing?.apiKeyMasked ? tr('settings.898fe914', [provDialog.editing.apiKeyMasked]) : 'sk-...',
  )
  const baseUrlPlaceholder = computed(() => {
    const key = dialogPreset.value?.key
    if (key === 'qwen' || key === 'bailian') return tr('settings.830c0c07')
    if (key === 'ollama') return 'http://localhost:11434/v1'
    if (key === 'volcano') return tr('settings.1c368d54')
    return 'https://api.deepseek.com/v1'
  })

  function openAddProvider() {
    provDialog.editing = null
    provDialog.presetKey = ''
    provDialog.filter = 'all'
    provDialog.search = ''
    provDialog.form = { name: '', baseUrl: '', apiKey: '', extra: '', models: [] }
    provTestResult.value = null
    provDialog.visible = true
  }
  function pickPreset(p: ProviderPreset) {
    provDialog.presetKey = p.key
    provTestResult.value = null
    const primary: ModelKind = p.kind === 'asr' ? 'asr' : 'llm'
    provDialog.form = {
      name: p.key === 'custom' ? '' : p.label,
      baseUrl: p.baseUrl,
      apiKey: '',
      extra: '',
      models: [{ kind: primary, model: defaultModelFor(p.key, primary) }],
    }
  }
  function addFormModel() {
    const primary: ModelKind = dialogPreset.value?.kinds[0] ?? 'llm'
    provDialog.form.models.push({ kind: primary, model: '' })
  }
  function removeFormModel(i: number) {
    if (provDialog.form.models.length > 1) provDialog.form.models.splice(i, 1)
  }
  function onFormKindChange(row: FormModelRow) {
    row.model = defaultModelFor(provDialog.presetKey, row.kind)
  }
  function openEditProvider(p: ProviderDetailVO) {
    provDialog.editing = p
    provDialog.presetKey = p.preset || 'custom'
    provDialog.filter = 'all'
    provDialog.search = ''
    provDialog.form = {
      name: p.name,
      baseUrl: p.baseUrl || '',
      apiKey: '',
      extra: p.extra || '',
      models: p.models.map((m) => ({ kind: m.kind, model: m.model || '' })),
    }
    provTestResult.value = null
    resetEditModelForm()
    provDialog.visible = true
  }
  function validateProv(): string | null {
    const f = provDialog.form
    const preset = dialogPreset.value
    if (!f.name.trim()) return tr('settings.3434cb08')
    if (!preset) return tr('settings.22d2aa9c')
    if (preset.key === 'local') return null
    if (preset.apiKeyRequired && !f.apiKey.trim() && !provDialog.editing?.apiKeyMasked) return tr('settings.e580d983')
    const models = f.models.filter((m) => presetSupportsKind(preset.key, m.kind))
    if (!models.length) return tr('settings.09d9bd0a')
    if (preset.key === 'volcano') return f.apiKey.trim() || provDialog.editing?.apiKeyMasked ? null : tr('settings.e580d983')
    const needUrl = models.some((m) => m.kind === 'llm') || (models.some((m) => m.kind === 'asr') && !['local', 'volcano'].includes(preset.key))
    if (needUrl && !f.baseUrl.trim() && !provDialog.editing?.baseUrl) return tr('settings.98541420')
    for (const m of models) {
      if (m.kind === 'llm' && !m.model.trim()) return tr('settings.90698282')
      if (m.kind === 'asr' && !['local', 'volcano', 'bailian', 'qwen'].includes(preset.key) && !m.model.trim()) return tr('settings.e96c4b12')
    }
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
      const presetKey = provDialog.presetKey
      const models = f.models
        .filter((m) => presetSupportsKind(presetKey, m.kind))
        .map((m) => ({ kind: m.kind, model: m.model.trim() }))
      if (provDialog.editing) {
        await updateProvider(provDialog.editing.id, {
          name: f.name.trim(),
          baseUrl: f.baseUrl.trim(),
          apiKey: f.apiKey || undefined,
          extra: f.extra.trim(),
        })
        ElMessage.success(tr('settings.8c50e024'))
      } else {
        await createProvider({
          preset: presetKey,
          name: f.name.trim(),
          baseUrl: f.baseUrl.trim() || undefined,
          apiKey: f.apiKey || undefined,
          extra: f.extra.trim(),
          models,
        })
        ElMessage.success(tr('settings.1a5040b0'))
      }
      provDialog.visible = false
      await loadProviders()
    } catch (e) {
      ElMessage.error(e instanceof Error ? e.message : tr('settings.00337186'))
    } finally {
      provSaving.value = false
    }
  }
  async function testProv() {
    const preset = dialogPreset.value
    const f = provDialog.form
    const first = f.models[0]
    if (!preset || !first) {
      ElMessage.warning(tr('settings.7b0c3e83'))
      return
    }
    provTesting.value = true
    provTestResult.value = null
    try {
      if (provDialog.editing && !f.apiKey) {
        const target = provDialog.editing.models.find((m) => m.kind === first.kind && (m.model || '') === first.model) ?? provDialog.editing.models[0]
        if (!target) throw new Error(tr('settings.7b0c3e83'))
        provTestResult.value = await testProviderModel(target.id)
      } else if (first.kind === 'llm') {
        provTestResult.value = await testLlm({ baseUrl: f.baseUrl, model: first.model, apiKey: f.apiKey || undefined })
      } else {
        const engine = preset.key === 'volcano' ? 'volcano' : (preset.key === 'qwen' || preset.key === 'bailian') ? 'bailian' : 'cloud'
        provTestResult.value = await testAsr({
          baseUrl: f.baseUrl || undefined,
          apiKey: f.apiKey || undefined,
          model: first.model || undefined,
          engine,
        })
      }
    } catch (e) {
      provTestResult.value = { ok: false, message: e instanceof Error ? e.message : tr('settings.17b8bd8d'), latencyMs: 0 }
    } finally {
      provTesting.value = false
    }
  }

  /* ---------- 模型级操作（测试 / 添加模型 / 获取远程模型列表 / 删除） ---------- */
  /** 2026-12-22 用户反馈：模型测试错误提示长 JSON 溢出 → 提取服务商 message、截断过长文本；配合全局 .el-message 断行 */
  function compactTestError(raw: string): string {
    const s = (raw || '').trim()
    const brace = s.indexOf('{')
    if (brace >= 0) {
      try {
        const obj = JSON.parse(s.slice(brace)) as { message?: unknown; error?: { message?: unknown } }
        const m =
          typeof obj.message === 'string' ? obj.message : typeof obj.error?.message === 'string' ? obj.error.message : ''
        if (m.trim()) {
          const head = s.slice(0, brace).trim().replace(/[:：]\s*$/, '')
          const text = head ? `${head}${tr('common.punct.colon')}${m.trim()}` : m.trim()
          return text.length > 240 ? text.slice(0, 240) + '…' : text
        }
      } catch {
        /* 非 JSON 报错：走原文截断 */
      }
    }
    return s.length > 300 ? s.slice(0, 300) + '…' : s
  }
  const testingModelId = ref<number | null>(null)
  async function testModel(m: ProviderModelVO, p: ProviderDetailVO) {
    if (testingModelId.value !== null) return
    testingModelId.value = m.id
    try {
      const r = await testProviderModel(m.id)
      const retryAt = r.ok ? null : parseResetAtLocal(r.message) ?? null
      // 2026-12-22 A+C：显式测试同时更新卡片模型健康状态（服务端已落库）
      m.healthOk = !!r.ok
      m.healthMsg = r.ok ? '' : (r.message || '')
      m.healthCheckedAt = Date.now()
      m.healthRetryAt = retryAt
      setModelHealth(m.id, !!r.ok, r.message, retryAt)
      const name = `${p.name} · ${modelText(m, p)}`
      if (r.ok) {
        ElMessage.success(r.latencyMs > 0 ? tr('settings.1bb77fd3', [name, r.latencyMs]) : `${tr('common.punct.lquote')}${name}${tr('common.punct.rquote')}${r.message}`)
      } else {
        ElMessage.error({ message: tr('settings.89c2dbf4', [name, compactTestError(r.message)]), duration: 8000, showClose: true, grouping: true })
      }
    } catch (e) {
      const msg = e instanceof Error ? e.message : tr('settings.17b8bd8d')
      const retryAt = parseResetAtLocal(msg) ?? null
      m.healthOk = false
      m.healthMsg = msg
      m.healthCheckedAt = Date.now()
      m.healthRetryAt = retryAt
      setModelHealth(m.id, false, msg, retryAt)
      ElMessage.error({ message: compactTestError(msg), duration: 8000, showClose: true, grouping: true })
    } finally {
      testingModelId.value = null
    }
  }
  async function removeProvider(p: ProviderDetailVO) {
    try {
      await ElMessageBox.confirm(
        tr('settings.7afe5c38', [p.name, p.models.length]),
        tr('settings.14321aed'),
        { type: 'warning', confirmButtonText: tr('settings.ac19f557'), cancelButtonText: tr('settings.0764d69a') },
      )
    } catch {
      return
    }
    try {
      await apiDeleteProvider(p.id)
      ElMessage.success(tr('settings.8b60b732'))
      await loadProviders()
    } catch (e) {
      ElMessage.error(e instanceof Error ? e.message : tr('settings.8ca302bb'))
    }
  }

  /* 编辑供应商弹层内：模型列表管理（添加/删除/获取远程列表） */
  const editModel = reactive({
    kind: 'llm' as ModelKind,
    model: '',
    remoteLoading: false,
    remoteGroups: { llm: [] as string[], asr: [] as string[], other: [] as string[] },
    remoteMessage: '',
  })
  const editModelKinds = computed<ModelKind[]>(() => {
    const p = provDialog.editing
    if (!p) return ['llm']
    const ks: ModelKind[] = []
    if (presetSupportsKind(p.preset, 'llm')) ks.push('llm')
    if (presetSupportsKind(p.preset, 'asr')) ks.push('asr')
    return ks.length ? ks : [p.kind]
  })
  const editModelAllowsBlank = computed(() => {
    const p = provDialog.editing
    return editModel.kind === 'asr' && ['local', 'volcano', 'bailian', 'qwen'].includes(p?.preset || '')
  })
  function resetEditModelForm() {
    const p = provDialog.editing
    if (!p) return
    const kinds = editModelKinds.value
    editModel.kind = p.models[0] && kinds.includes(p.models[0].kind) ? p.models[0].kind : (kinds[0] ?? 'llm')
    editModel.model = defaultModelFor(p.preset, editModel.kind) || ''
    editModel.remoteGroups = { llm: [], asr: [], other: [] }
    editModel.remoteMessage = ''
  }
  function onEditModelKindChange() {
    editModel.model = defaultModelFor(provDialog.editing?.preset, editModel.kind) || ''
  }
  function pickRemoteModel(kind: ModelKind, id: string) {
    if (!editModelKinds.value.includes(kind)) return
    editModel.kind = kind
    editModel.model = id
  }
  async function refreshEditingProvider() {
    const id = provDialog.editing?.id
    await loadProviders()
    if (id != null) provDialog.editing = providers.value.find((p) => p.id === id) ?? null
  }
  async function fetchRemoteModelsForEdit() {
    const p = provDialog.editing
    if (!p) return
    editModel.remoteLoading = true
    editModel.remoteMessage = ''
    try {
      const r = await fetchProviderModels(p.id)
      editModel.remoteGroups = {
        llm: r.llmModels ?? [],
        asr: r.asrModels ?? [],
        other: r.otherModels ?? [],
      }
      editModel.remoteMessage = r.message
      if (!r.ok) ElMessage.warning(r.message)
    } catch (e) {
      editModel.remoteMessage = e instanceof Error ? e.message : tr('settings.787013ca')
      ElMessage.error(editModel.remoteMessage)
    } finally {
      editModel.remoteLoading = false
    }
  }
  async function addModelInEdit() {
    const p = provDialog.editing
    if (!p) return
    const name = editModel.model.trim()
    if (!name && !editModelAllowsBlank.value) {
      ElMessage.warning(tr('settings.2c726475'))
      return
    }
    try {
      await addProviderModel(p.id, { kind: editModel.kind, model: name })
      ElMessage.success(tr('settings.58e3be90'))
      await refreshEditingProvider()
      editModel.remoteGroups = { llm: [], asr: [], other: [] }
      editModel.remoteMessage = ''
      editModel.model = defaultModelFor(provDialog.editing?.preset, editModel.kind) || ''
    } catch (e) {
      ElMessage.error(e instanceof Error ? e.message : tr('settings.c3641932'))
    }
  }
  async function removeModelInEdit(m: ProviderModelVO) {
    const p = provDialog.editing
    if (!p) return
    try {
      await ElMessageBox.confirm(
        tr('settings.93a0c4ff', [p.name, modelText(m, p)]),
        tr('settings.5b0a722e'),
        { type: 'warning', confirmButtonText: tr('settings.ac19f557'), cancelButtonText: tr('settings.0764d69a') },
      )
    } catch {
      return
    }
    try {
      await deleteProviderModel(m.id)
      ElMessage.success(tr('settings.2f78ee65'))
      await refreshEditingProvider()
    } catch (e) {
      ElMessage.error(e instanceof Error ? e.message : tr('settings.8ca302bb'))
    }
  }

  return {
    providers,
    roles,
    modelText,
    modelById,
    roleModelOf,
    roleInfo,
    currentModelVision,
    currentModelWebSearch,
    rolesOfModel,
    providerAvatar,
    providerSub,
    activeAsrModel,
    asrDiarizationSupported,
    asrDiarizationReason,
    loadProviders,
    selectedModelByProvider,
    modelMenu,
    modelMenuProvider,
    menuCurrentModelId,
    closeModelMenu,
    displayModelOf,
    currentModelText,
    currentModelKind,
    currentModelRoles,
    toggleProviderModels,
    selectProviderModel,
    selectMenuModel,
    clearModelSelection,
    testCurrentModel,
    provDialog,
    provSaving,
    provTesting,
    provTestResult,
    dialogPreset,
    dialogPresets,
    provTitle,
    apiKeyPlaceholder,
    baseUrlPlaceholder,
    openAddProvider,
    pickPreset,
    addFormModel,
    removeFormModel,
    onFormKindChange,
    openEditProvider,
    validateProv,
    saveProv,
    testProv,
    compactTestError,
    testingModelId,
    testModel,
    removeProvider,
    editModel,
    editModelKinds,
    editModelAllowsBlank,
    resetEditModelForm,
    onEditModelKindChange,
    pickRemoteModel,
    refreshEditingProvider,
    fetchRemoteModelsForEdit,
    addModelInEdit,
    removeModelInEdit,
  }
}

export type ProviderSettingsApi = ReturnType<typeof useProviderSettings>
export const PROVIDER_SETTINGS_KEY: InjectionKey<ProviderSettingsApi> = Symbol('providerSettings')

export function injectProviderSettings(): ProviderSettingsApi {
  const api = inject(PROVIDER_SETTINGS_KEY)
  if (!api) throw new Error(tr('settings.a5233ae0'))
  return api
}
