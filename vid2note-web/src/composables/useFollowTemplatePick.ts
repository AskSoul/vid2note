import { ref } from 'vue'
import { uiPrefs } from '@/stores/uiPrefs'
import { workbenchTemplateId } from '@/utils/template'

/**
 * 订阅相关「生成前选总结模板」共享逻辑（2026-12-26 从 Following.vue 抽出，供动态/合集共用）：
 * 设置→常规「生成时选择总结模板」开时弹窗选；关时沿用工作台左侧已选模板。
 */
export function useFollowTemplatePick() {
  const tplPickVisible = ref(false)
  let pendingGen: ((templateId: number | null) => Promise<void>) | null = null

  function askTemplateThen(next: (templateId: number | null) => Promise<void>) {
    if (!uiPrefs.followTemplatePick) {
      void next(workbenchTemplateId())
      return
    }
    pendingGen = next
    tplPickVisible.value = true
  }

  async function onTplPickConfirm(templateId: number) {
    const fn = pendingGen
    pendingGen = null
    if (fn) await fn(templateId)
  }

  function onTplPickCancel() {
    pendingGen = null
  }

  return { tplPickVisible, askTemplateThen, onTplPickConfirm, onTplPickCancel }
}
