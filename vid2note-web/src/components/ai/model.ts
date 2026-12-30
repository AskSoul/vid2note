import type { ChatModelOption, ModelHealthState, ThinkingDepth } from './types'
import { t as tr } from '@/i18n'

export function thinkDepths(): { value: ThinkingDepth; label: string; short: string }[] {
  return [
    { value: 'off', label: tr('ai.3f02daae'), short: tr('ai.3f02daae') },
    { value: 'low', label: tr('ai.7e18df2f'), short: tr('ai.7e18df2f') },
    { value: 'high', label: tr('ai.81c2fa31'), short: tr('ai.81c2fa31') },
    { value: 'max', label: tr('ai.08fff0d1'), short: tr('ai.08fff0d1') },
  ]
}

export function healthStateOf(m: ChatModelOption): ModelHealthState {
  if (m.checking) return 'checking'
  if (m.healthOk === true) return 'ok'
  if (m.healthOk === false) return 'fail'
  return 'unknown'
}

export function healthLabelOf(state: ModelHealthState): string {
  return state === 'ok' ? tr('ai.bb826465') : state === 'fail' ? tr('ai.eb1cbbc5') : state === 'unknown' ? tr('ai.72c57559') : tr('ai.381628f4')
}

export function fmtHealthRetry(ts: number | null | undefined): string {
  if (!ts) return ''
  const d = new Date(ts)
  const p = (n: number) => String(n).padStart(2, '0')
  return `${p(d.getMonth() + 1)}-${p(d.getDate())} ${p(d.getHours())}:${p(d.getMinutes())}`
}

export function healthDetailOf(m: ChatModelOption): string {
  if (m.checking) return ''
  if (m.healthOk === false) {
    if (m.healthRetryAt && m.healthRetryAt > Date.now()) return tr('ai.a5c43b50', [fmtHealthRetry(m.healthRetryAt)])
    const msg = (m.healthMsg || '').trim()
    return msg.length > 80 ? msg.slice(0, 80) + '…' : msg
  }
  return ''
}
