/** 模型连通性测试结果（本地缓存，供 AI 模型列表显示可用状态竖杠；2026-12-22 用户需求）
 *  键=user_provider_model.id，值={ ok, at, msg? }；Settings 测试模型时写入，AI 面板读取。
 *  仅在浏览器本地，不涉及真实数据写入。 */
export interface ModelHealth {
  ok: boolean
  at: number
  msg?: string
  /** 配额耗尽冷却截止时间（epoch ms） */
  retryAt?: number
}

const KEY = 'v2n_ai_model_health'
const MAX_ENTRIES = 80
/** 自动检测结果缓存时间（与后端 ModelHealthPolicy.CACHE_TTL_MS 一致：10 分钟） */
export const MODEL_HEALTH_TTL_MS = 10 * 60 * 1000

/** 解析配额耗尽报错中的 "reset at MM-DD HH:mm:ss UTC" → epoch ms（解析失败返回 undefined） */
export function parseResetAtLocal(msg?: string | null): number | undefined {
  const m = /reset(?:s)?\s+at\s+(\d{1,2})-(\d{1,2})\s+(\d{1,2}):(\d{2}):(\d{2})\s*UTC/i.exec(msg || '')
  if (!m) return undefined
  const month = Number(m[1]); const day = Number(m[2])
  const hour = Number(m[3]); const minute = Number(m[4]); const second = Number(m[5])
  const now = new Date()
  const year = now.getUTCFullYear()
  let ts = Date.UTC(year, month - 1, day, hour, minute, second)
  if (!(month >= 1 && month <= 12 && day >= 1 && day <= 31 && hour <= 23 && minute <= 59 && second <= 59)) return undefined
  if (ts <= Date.now()) ts = Date.UTC(year + 1, month - 1, day, hour, minute, second)
  return ts
}

const STALE_REQUEST_ERROR = /LLM\s*调用失败\(400\)|invalid_request_error|must follow a user message/i

export function getModelHealthMap(): Record<string, ModelHealth> {
  try {
    const raw = localStorage.getItem(KEY)
    if (!raw) return {}
    const obj = JSON.parse(raw) as Record<string, ModelHealth>
    if (!obj || typeof obj !== 'object') return {}
    // 2026-12-22：旧逻辑曾把 400 请求格式错误（非模型不可用）也标红；读取时清理这类脏缓存
    for (const k of Object.keys(obj)) {
      const v = obj[k]
      if (!v || typeof v.ok !== 'boolean' || (!v.ok && STALE_REQUEST_ERROR.test(String(v.msg || '')))) {
        delete obj[k]
      }
    }
    return obj
  } catch {
    return {}
  }
}

export function setModelHealth(modelId: number, ok: boolean, msg?: string, retryAt?: number | null) {
  try {
    const map = getModelHealthMap()
    map[String(modelId)] = {
      ok: !!ok,
      at: Date.now(),
      ...(ok ? {} : { msg: (msg || '').slice(0, 300) }),
      ...(ok ? {} : { retryAt: retryAt ?? parseResetAtLocal(msg) }),
    }
    const keys = Object.keys(map)
    if (keys.length > MAX_ENTRIES) {
      keys.sort((a, b) => (map[a]?.at || 0) - (map[b]?.at || 0))
      for (const k of keys.slice(0, keys.length - MAX_ENTRIES)) delete map[k]
    }
    localStorage.setItem(KEY, JSON.stringify(map))
  } catch {
    /* localStorage 不可用：忽略，不影响测试结果提示 */
  }
}
