import { computed, onBeforeUnmount, ref, watch } from 'vue'
import { ElMessage } from 'element-plus'
import {
  shortcutDefs,
  bindingLabel,
  bindingOf,
  eventBinding,
  isModifierKey,
  resetAllBindings,
  setBinding,
  shortcuts,
  type ShortcutDef,
} from '@/stores/shortcuts'
import { t as tr } from '@/i18n'

/** 快捷键设置（设置→快捷键）：点击行进入录制，捕获阶段拦下按键写回绑定 */
export function useShortcutSettings() {
  const shortcutGroups = computed<{ name: ShortcutDef['group']; items: ShortcutDef[] }[]>(() => {
    const groups: { name: ShortcutDef['group']; items: ShortcutDef[] }[] = []
    for (const d of shortcutDefs()) {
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
      ElMessage.success(tr('settings.e41666c9'))
      return
    }
    if (isModifierKey(e)) return
    const key = eventBinding(e)
    const displaced = shortcutDefs().filter((d) => d.id !== id && bindingOf(d.id) === key)
    setBinding(id, key)
    recordingKeyId.value = null
    ElMessage.success(
      displaced.length
        ? tr('settings.534aa63e', [bindingLabel(key), displaced.map((d) => d.label).join(tr('common.listSep'))])
        : tr('settings.f61f9d70', [bindingLabel(key)]),
    )
  }
  watch(recordingKeyId, (v, old) => {
    if (v && !old) window.addEventListener('keydown', onRecordKeydown, true)
    else if (!v && old) window.removeEventListener('keydown', onRecordKeydown, true)
  })
  function onResetAllKeys() {
    resetAllBindings()
    recordingKeyId.value = null
    ElMessage.success(tr('settings.7b45a9bd'))
  }
  onBeforeUnmount(() => window.removeEventListener('keydown', onRecordKeydown, true))

  return { shortcutGroups, recordingKeyId, isCustomBinding, startKeyRecord, onResetAllKeys }
}
