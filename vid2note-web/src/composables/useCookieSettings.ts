import { onBeforeUnmount, ref, watch } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { checkCookie, getCookieCards, pollCookieQr, saveCookieMeta, saveSettings, startCookieQr } from '@/api/settings'
import type { CookieCardVO } from '@/api/types'
import { t as tr } from '@/i18n'

/** Cookie 管理（2026-12-25 从 Settings.vue 抽出）：六平台卡片 + 扫码登录/粘贴导入/自检/有效期元数据 */
export function useCookieSettings() {
  const cookieCards = ref<CookieCardVO[]>([])
  const checkingId = ref('')

  /** 粘贴导入弹窗顶部各平台说明（沿用旧版说明文案） */
  const CK_TIPS: Record<string, string> = {
    get bilibili() { return tr('settings.c8ed778f') },
    get douyin() { return tr('settings.a470cf93') },
    get youtube() { return tr('settings.9397ae06') },
    get twitter() { return tr('settings.29bd838b') },
    get instagram() { return tr('settings.1fc723ae') },
    get facebook() { return tr('settings.443107b0') },
  }
  /** saveSettings 请求体里各平台的保存/清除字段名 */
  const CK_FIELD: Record<string, string> = {
    bilibili: 'bilibiliCookie', douyin: 'douyinCookie', youtube: 'youtubeCookie',
    twitter: 'twitterCookie', instagram: 'instagramCookie', facebook: 'facebookCookie',
  }
  const CK_CLEAR: Record<string, string> = {
    bilibili: 'clearBilibiliCookie', douyin: 'clearDouyinCookie', youtube: 'clearYoutubeCookie',
    twitter: 'clearTwitterCookie', instagram: 'clearInstagramCookie', facebook: 'clearFacebookCookie',
  }

  async function loadCookieCards() {
    try {
      cookieCards.value = await getCookieCards()
    } catch {
      cookieCards.value = []
    }
  }

  /** 卡片状态：未保存 / 已过期（有效期已过）/ 已失效（最近自检失败）/ 正常 */
  function ckState(c: CookieCardVO): 'unsaved' | 'expired' | 'invalid' | 'ok' {
    if (!c.has) return 'unsaved'
    if (c.expiresAt && new Date(c.expiresAt).getTime() < Date.now()) return 'expired'
    if (c.checkedAt && c.checkOk === false) return 'invalid'
    return 'ok'
  }
  function ckStateLabel(c: CookieCardVO): string {
    return { unsaved: tr('settings.dd018ef8'), expired: tr('settings.340c843f'), invalid: tr('settings.e2234750'), ok: tr('settings.aaf00f48') }[ckState(c)]
  }
  function fmtDateTime(v: string | null): string {
    if (!v) return ''
    const d = new Date(v)
    if (isNaN(+d)) return ''
    const p = (n: number) => String(n).padStart(2, '0')
    return `${d.getFullYear()}-${p(d.getMonth() + 1)}-${p(d.getDate())} ${p(d.getHours())}:${p(d.getMinutes())}`
  }
  function fmtDay(v: string | null): string {
    if (!v) return ''
    const d = new Date(v)
    if (isNaN(+d)) return ''
    const p = (n: number) => String(n).padStart(2, '0')
    return `${d.getFullYear()}-${p(d.getMonth() + 1)}-${p(d.getDate())}`
  }

  /* ----- 粘贴导入弹窗 ----- */
  const importVisible = ref(false)
  const importCard = ref<CookieCardVO | null>(null)
  const importText = ref('')
  const importExpires = ref('')
  const importNote = ref('')

  function openImport(c: CookieCardVO) {
    importCard.value = c
    importText.value = ''
    importExpires.value = c.expiresAt ? fmtDay(c.expiresAt) : ''
    importNote.value = c.expireNote || ''
    importVisible.value = true
  }

  async function confirmImport() {
    const c = importCard.value
    const text = importText.value.trim()
    if (!c || !text) return
    try {
      const body: Parameters<typeof saveSettings>[0] = {}
      ;(body as Record<string, unknown>)[CK_FIELD[c.platform]] = text
      await saveSettings(body)
      await saveCookieMeta(c.platform, { expiresAt: importExpires.value || null, expireNote: importNote.value || null })
      ElMessage.success(tr('settings.fa4b743b', [c.name]))
      importVisible.value = false
      await loadCookieCards()
    } catch (e) {
      ElMessage.error(e instanceof Error ? e.message : tr('settings.00337186'))
    }
  }

  /* ----- 扫码登录弹窗（B站）：QR 渲染 + 1.5s 轮询，确认后 Cookie 自动入库 ----- */
  const qrVisible = ref(false)
  const qrCard = ref<CookieCardVO | null>(null)
  const qrImg = ref('')
  const qrStateText = ref('')
  const qrOk = ref(false)
  let qrTicket = ''
  let qrTimer: number | undefined

  async function openQr(c: CookieCardVO) {
    qrOk.value = false
    qrCard.value = c
    qrImg.value = ''
    qrStateText.value = tr('settings.9b6cd964')
    qrVisible.value = true
    try {
      const start = await startCookieQr(c.platform)
      qrTicket = start.ticket
      const QRCode = await import('qrcode')
      qrImg.value = await QRCode.toDataURL(start.qrContent, { width: 220, margin: 1 })
      qrStateText.value = tr('settings.9e0f62f1')
      stopQrTimer()
      qrTimer = window.setInterval(pollQr, 1500)
    } catch (e) {
      qrStateText.value = e instanceof Error ? e.message : tr('settings.a4eea82a')
    }
  }

  async function pollQr() {
    if (!qrTicket) return
    try {
      const st = await pollCookieQr(qrTicket)
      if (st.state === 'confirmed') {
        stopQrTimer()
        qrOk.value = true
        qrStateText.value = st.msg || tr('settings.51da3acc')
        ElMessage.success(st.msg || tr('settings.873bc3a7'))
        await loadCookieCards()
        window.setTimeout(() => {
          qrVisible.value = false
        }, 900)
      } else if (st.state === 'expired' || st.state === 'error') {
        stopQrTimer()
        qrStateText.value = st.msg || tr('settings.52018bb6')
      } else {
        qrStateText.value = st.msg || tr('settings.9e0f62f1')
      }
    } catch {
      /* 瞬时网络错误：下一轮继续 */
    }
  }

  function stopQrTimer() {
    if (qrTimer) {
      window.clearInterval(qrTimer)
      qrTimer = undefined
    }
  }
  watch(qrVisible, (v) => {
    if (!v) stopQrTimer()
  })
  onBeforeUnmount(() => stopQrTimer())

  /* ----- 自检 / 删除 ----- */
  async function doCheck(c: CookieCardVO) {
    if (checkingId.value) return
    checkingId.value = c.platform
    try {
      const r = await checkCookie(c.platform)
      if (r.ok) ElMessage.success(r.msg)
      else ElMessage.warning(r.msg)
    } catch (e) {
      ElMessage.error(e instanceof Error ? e.message : tr('settings.83dd7d84'))
    } finally {
      checkingId.value = ''
      await loadCookieCards()
    }
  }

  async function removeCookie(c: CookieCardVO) {
    try {
      await ElMessageBox.confirm(
        tr('settings.44f54f5e', [c.name]),
        tr('settings.d7865252'),
        { type: 'warning', confirmButtonText: tr('settings.ac19f557'), cancelButtonText: tr('settings.0764d69a') },
      )
    } catch {
      return
    }
    try {
      const body: Parameters<typeof saveSettings>[0] = {}
      ;(body as Record<string, unknown>)[CK_CLEAR[c.platform]] = true
      await saveSettings(body)
      ElMessage.success(tr('settings.e16f9744'))
      await loadCookieCards()
    } catch (e) {
      ElMessage.error(e instanceof Error ? e.message : tr('settings.3bfe2a05'))
    }
  }

  /* ----- 有效期/过期提示编辑弹窗 ----- */
  const metaVisible = ref(false)
  const metaCard = ref<CookieCardVO | null>(null)
  const metaExpires = ref('')
  const metaNote = ref('')

  function openMeta(c: CookieCardVO) {
    metaCard.value = c
    metaExpires.value = c.expiresAt ? fmtDay(c.expiresAt) : ''
    metaNote.value = c.expireNote || ''
    metaVisible.value = true
  }

  async function confirmMeta() {
    const c = metaCard.value
    if (!c) return
    try {
      await saveCookieMeta(c.platform, { expiresAt: metaExpires.value || null, expireNote: metaNote.value || null })
      ElMessage.success(tr('settings.8c50e024'))
      metaVisible.value = false
      await loadCookieCards()
    } catch (e) {
      ElMessage.error(e instanceof Error ? e.message : tr('settings.00337186'))
    }
  }

  return {
    cookieCards,
    checkingId,
    CK_TIPS,
    loadCookieCards,
    ckState,
    ckStateLabel,
    fmtDateTime,
    fmtDay,
    importVisible,
    importCard,
    importText,
    importExpires,
    importNote,
    openImport,
    confirmImport,
    qrVisible,
    qrCard,
    qrImg,
    qrStateText,
    qrOk,
    openQr,
    doCheck,
    removeCookie,
    metaVisible,
    metaCard,
    metaExpires,
    metaNote,
    openMeta,
    confirmMeta,
  }
}
