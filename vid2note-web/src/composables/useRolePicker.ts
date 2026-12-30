import { computed, inject, reactive, type ComputedRef, type InjectionKey, type Ref } from 'vue'
import { ElMessage } from 'element-plus'
import {
  setProviderRole,
  type ModelKind,
  type ProviderDetailVO,
  type ProviderModelVO,
  type ProviderRole,
  type ProviderRolesVO,
} from '@/api/providers'
import { presetLogo } from '@/presets/providers'
import { ROLE_META, modelText } from './providerMeta'
import { t as tr } from '@/i18n'

export interface RolePickerCtx {
  providers: Ref<ProviderDetailVO[]>
  roles: Ref<ProviderRolesVO>
  modelById: ComputedRef<Map<number, { model: ProviderModelVO; provider: ProviderDetailVO }>>
  loadProviders: () => Promise<void>
  clearModelSelection: () => void
}

/** 用途选择弹层（2026-12-22 方案 A：桌面左右分栏「供应商 / 模型」两级，手机端两步切换） */
export function useRolePicker(ctx: RolePickerCtx) {
  const { providers, roles, modelById, loadProviders, clearModelSelection } = ctx

  const roleDialog = reactive({
    visible: false,
    role: 'llm' as ProviderRole,
    query: '',
    /** 左栏选中的供应商（null=按当前过滤结果取第一个） */
    providerId: null as number | null,
    /** 手机端两级页：providers=供应商列表 / models=该供应商的模型列表（桌面端两栏始终同时显示） */
    stage: 'providers' as 'providers' | 'models',
  })
  const roleDialogTitle = computed(() => ROLE_META.find((r) => r.role === roleDialog.role)?.title ?? tr('ui.61e03963'))
  /** 某用途可用模型类型：文本生成/助手对话取语言模型，语音识别取语音模型 */
  function roleWantKind(): ModelKind {
    return roleDialog.role === 'asr' ? 'asr' : 'llm'
  }
  /** 按供应商分组并应用搜索（命中供应商名时保留该供应商全部对应类型模型；否则只留模型名命中的） */
  const roleGroups = computed(() => {
    const wantKind = roleWantKind()
    const q = roleDialog.query.trim().toLowerCase()
    return providers.value
      .map((p) => {
        const all = p.models.filter((m) => m.kind === wantKind)
        if (!all.length) return { provider: p, models: [] as ProviderModelVO[], total: 0 }
        const hitProvider = !!q && p.name.toLowerCase().includes(q)
        const models = !q || hitProvider ? all : all.filter((m) => modelText(m, p).toLowerCase().includes(q))
        return { provider: p, models, total: all.length }
      })
      .filter((g) => g.models.length)
  })
  /** 当前右栏展示的供应商组：优先左栏选中的；搜索过滤后若不在结果里自动取第一个命中 */
  const roleSelectedGroup = computed(() => {
    const groups = roleGroups.value
    if (!groups.length) return null
    return groups.find((g) => g.provider.id === roleDialog.providerId) ?? groups[0]
  })
  /** 该用途当前已分配模型所在供应商 id（左栏显示 ✓ 使用中） */
  const roleCurrentProviderId = computed<number | null>(() => {
    const id = roles.value[roleDialog.role]
    if (id == null) return null
    return modelById.value.get(id)?.provider.id ?? null
  })
  function roleProviderLogo(p: ProviderDetailVO): string {
    return presetLogo(p.preset)
  }
  function selectRoleProvider(p: ProviderDetailVO) {
    roleDialog.providerId = p.id
    roleDialog.stage = 'models'
  }
  function backToRoleProviders() {
    roleDialog.stage = 'providers'
  }
  function openRolePicker(role: ProviderRole) {
    roleDialog.role = role
    roleDialog.query = ''
    roleDialog.stage = 'providers'
    const cur = roles.value[role]
    const curProvider = cur != null ? modelById.value.get(cur)?.provider.id ?? null : null
    const wantKind: ModelKind = role === 'asr' ? 'asr' : 'llm'
    roleDialog.providerId =
      curProvider ?? providers.value.find((p) => p.models.some((m) => m.kind === wantKind))?.id ?? null
    roleDialog.visible = true
  }
  async function chooseRoleModel(modelId: number | null) {
    try {
      await setProviderRole(roleDialog.role, modelId)
      roleDialog.visible = false
      await loadProviders()
      clearModelSelection()
      ElMessage.success(tr('ui.66521a49'))
    } catch (e) {
      ElMessage.error(e instanceof Error ? e.message : tr('ui.216cc6bc'))
    }
  }
  async function setModelAs(m: ProviderModelVO, role: ProviderRole) {
    try {
      await setProviderRole(role, m.id)
      await loadProviders()
      clearModelSelection()
      const label = ROLE_META.find((r) => r.role === role)?.title || role
      ElMessage.success(tr('ui.eb84b6ba', [label]))
    } catch (e) {
      ElMessage.error(e instanceof Error ? e.message : tr('ui.216cc6bc'))
    }
  }

  return {
    roleDialog,
    roleDialogTitle,
    roleGroups,
    roleSelectedGroup,
    roleCurrentProviderId,
    roleProviderLogo,
    selectRoleProvider,
    backToRoleProviders,
    openRolePicker,
    chooseRoleModel,
    setModelAs,
  }
}

export type RolePickerApi = ReturnType<typeof useRolePicker>
export const ROLE_PICKER_KEY: InjectionKey<RolePickerApi> = Symbol('aiRolePicker')

export function injectRolePicker(): RolePickerApi {
  const api = inject(ROLE_PICKER_KEY)
  if (!api) throw new Error(tr('ui.de91b50e'))
  return api
}
