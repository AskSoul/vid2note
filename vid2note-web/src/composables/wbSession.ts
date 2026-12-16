/**
 * 工作台会话快照（2026-11-18 #1/#2）：筛选控件状态 + 滚动位置按「标签页」持久（sessionStorage）。
 * URL query 仍是首选恢复源（打开笔记返回/刷新场景原样带回来）；快照只兜「设置等页面
 * push 回 /workbench 不带 query」的空档，语义=刷新后控件不变。新开标签页 sessionStorage
 * 为空 → 全默认，搜索词等状态不跨标签页泄漏。
 */
export type WbSnapshot = {
  status?: string
  sort?: string
  cat?: string
  level?: string
  /** 语言筛选（2026-12-06）：zh/en/ja/ko/none */
  lang?: string
  /** 可商用筛选（2026-12-14 工作台已下线）：字段只保留兼容旧快照，不再读写 */
  cc?: string
  q?: string
  platforms?: string
  group?: string
  tpl?: number
  scrollY?: number
}

const KEY = 'v2n_wb_session_v1'

export function loadWbSnapshot(): WbSnapshot {
  try {
    return JSON.parse(sessionStorage.getItem(KEY) || '{}') || {}
  } catch {
    return {}
  }
}

export function saveWbSnapshot(s: WbSnapshot): void {
  try {
    sessionStorage.setItem(KEY, JSON.stringify(s))
  } catch {
    /* ignore */
  }
}

/* ---------- 频道页筛选快照（2026-12-08 用户需求「每个创作者的订阅视频页独立一份筛选」） ----------
 * 频道页与工作台是同一个 Workbench.vue（频道模式），若共用上面的通用快照：
 *  · 工作台选的分类/状态会被带进频道页；
 *  · 频道页选的又会带出去，下一个创作者页也继承上一个的筛选。
 * 用户口径：**筛选按频道独立**（分类体系仍账号级共用，不做频道私有分类）。
 * 故这里按 subId 分桶，各频道各记各的；工作台通用的那份完全不受影响。 */
export type WbChannelSnapshot = Omit<WbSnapshot, 'sort' | 'group' | 'tpl'>

const CH_KEY = 'v2n_wb_channel_state_v1'

type ChannelBuckets = Record<string, WbChannelSnapshot>

function loadChannelBuckets(): ChannelBuckets {
  try {
    const raw = JSON.parse(sessionStorage.getItem(CH_KEY) || '{}')
    return raw && typeof raw === 'object' ? (raw as ChannelBuckets) : {}
  } catch {
    return {}
  }
}

/** 读某个频道（订阅 id）上次的筛选状态；没有=空对象 */
export function loadChannelSnapshot(subId: number): WbChannelSnapshot {
  if (!subId) return {}
  return loadChannelBuckets()[String(subId)] || {}
}

/** 写某个频道（订阅 id）的筛选状态 */
export function saveChannelSnapshot(subId: number, s: WbChannelSnapshot): void {
  if (!subId) return
  try {
    const all = loadChannelBuckets()
    all[String(subId)] = s
    // 上限保护：频道数量增长时只保留最近 50 个桶（对象键顺序即写入顺序，最旧的先删）
    const keys = Object.keys(all)
    if (keys.length > 50) for (const k of keys.slice(0, keys.length - 50)) delete all[k]
    sessionStorage.setItem(CH_KEY, JSON.stringify(all))
  } catch {
    /* ignore */
  }
}
