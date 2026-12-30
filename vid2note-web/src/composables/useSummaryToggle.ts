import { reactive } from 'vue'
import { ElMessage } from 'element-plus'
import { getSettings, saveSettings } from '@/api/settings'
import { t as tr } from '@/i18n'

/**
 * #90（2026-12-15）：空白右键「总结开启/关闭」。
 * 与 设置→大模型「生成总结」是同一个账号设置（后端 noSummary 取反），默认开。
 * 每次打开菜单前 refresh() 拉一次，避免设置页改过后菜单还显示旧值。
 */
const summary = reactive({
  on: true,
  loaded: false,
  loading: false,
})

export function useSummaryToggle() {
  async function refreshSummary() {
    try {
      const s = await getSettings()
      summary.on = !s.noSummary
      summary.loaded = true
    } catch {
      /* 拉取失败保持当前显示 */
    }
  }

  async function toggleSummary() {
    if (summary.loading) return
    const next = !summary.on
    summary.loading = true
    try {
      await saveSettings({ noSummary: !next })
      summary.on = next
      ElMessage.success(next ? tr('ui.b238f60c') : tr('ui.42ba6ad4'))
    } catch (e) {
      ElMessage.error(e instanceof Error ? e.message : tr('ui.02a6dc83'))
    } finally {
      summary.loading = false
    }
  }

  return { summary, refreshSummary, toggleSummary }
}
