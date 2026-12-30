import { ElMessage } from 'element-plus'
import type { ComputedRef } from 'vue'
import { stripTsTokens } from '@/utils/timestamp'
import { ApiError } from '@/api/http'
import { confirmAiChatAction } from '@/api/aiChat'
import { deleteMemory } from '@/api/aiMemory'
import type { ChatMsg, ConfirmCard } from './types'
import { t as tr } from '@/i18n'

export interface AiMessageActionsCtx {
  msgs: ComputedRef<ChatMsg[]>
  persistSessions: () => void
}

/** 确认卡片回传、记忆撤销与报错瞬时化（2026-12-25 从 AiAssistant 拆出） */
export function useAiMessageActions(ctx: AiMessageActionsCtx) {
  const { msgs, persistSessions } = ctx

  /** #93：用户点确认卡片的「确认执行 / 取消」→ POST /api/ai-chat/confirm 解除后端等待 */
  async function onConfirmClick(c: ConfirmCard, approved: boolean) {
    if (c.status !== 'pending') return
    c.status = approved ? 'running' : 'rejected'
    try {
      await confirmAiChatAction(c.id, approved)
    } catch (e) {
      c.status = 'pending'
      if (e instanceof ApiError && e.code !== -1) ElMessage.error(e.message || tr('ai.613e9924'))
      else ElMessage.error(tr('ai.02a412b3') + (e instanceof Error ? e.message : tr('ai.b9269ace')))
    }
  }

  /** #65：撤销「已记住」记忆（软删除后从胶囊列表移除） */
  async function undoMemo(m: ChatMsg, id: number) {
    try {
      await deleteMemory(id)
      if (m.memos) {
        m.memos = m.memos.filter((x) => x.id !== id)
      }
      ElMessage.success(tr('ai.d9ec0062'))
    } catch (e) {
      ElMessage.error(e instanceof Error ? e.message : tr('ai.d0cb1be6'))
    }
  }

  /** 报错瞬时化（2026-11-16 用户要求）：错误气泡 6s 自动淡出移除，不留空泡；历史已剥离 error */
  const errTimers = new Map<ChatMsg, number>()
  function scheduleErrorDismiss(m: ChatMsg) {
    if (errTimers.has(m)) window.clearTimeout(errTimers.get(m))
    const t = window.setTimeout(() => {
      errTimers.delete(m)
      m.error = null
      // 仅报错无正文/思考的助手气泡整条消失，不留空泡
      const i = msgs.value.indexOf(m)
      if (i >= 0 && m.role === 'assistant' && !m.content && !m.reasoning) {
        msgs.value.splice(i, 1)
      }
      persistSessions()
    }, 6000)
    errTimers.set(m, t)
  }

  /** 复制 AI 回复（2026-11-16）：clipboard API 优先，非安全上下文（局域网 http）回退 execCommand；复制 Markdown 原文 */
  /** #55（2026-12-04）：复制时默认去掉原文定位时间戳（【mm:ss】/【m:ss-m:ss】/半角同形），
   *  只复制回复正文；界面胶囊与点击跳转不受影响。代码块内的时间示例原样保留（stripTsTokens 内部保护）。 */
  async function copyMsg(m: ChatMsg) {
    const text = stripTsTokens(m.content || m.reasoning || '')
    if (!text) return
    try {
      if (navigator.clipboard?.writeText && window.isSecureContext) {
        await navigator.clipboard.writeText(text)
      } else {
        const ta = document.createElement('textarea')
        ta.value = text
        ta.style.position = 'fixed'
        ta.style.opacity = '0'
        document.body.appendChild(ta)
        ta.select()
        document.execCommand('copy')
        ta.remove()
      }
      ElMessage.success(tr('ai.dad65c53'))
    } catch {
      ElMessage.error(tr('ai.3dd3a90d'))
    }
  }

  return { onConfirmClick, undoMemo, scheduleErrorDismiss, copyMsg }
}
