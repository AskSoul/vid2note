/**
 * 媒体/封面地址的 HTTPS 安全处理（2026-12-26）：
 * 手机通过 https://<IP>:8443 访问时，页面里若直接加载 http:// 封面（B站 CDN 原始地址多为 http），
 * 浏览器会判定为混合内容（Mixed Content）——即使证书已受信任，站点信息仍显示「连接不安全」。
 */

/** HTTPS 页面下把 http:// 资源升级为 https://（同一 CDN 的 https 入口）；非 HTTPS 页面/相对地址原样返回 */
export function httpsSafeUrl(raw: string | null | undefined): string {
  const u = (raw || '').trim()
  if (!u) return ''
  if (typeof location !== 'undefined' && location.protocol === 'https:' && /^http:\/\//i.test(u)) {
    return u.replace(/^http:\/\//i, 'https://')
  }
  return u
}

/**
 * 任务封面地址：远端 http(s) 封面统一走同源 `/api/tasks/{taskId}/cover-proxy`
 * （避免混合内容，且由服务端带 Referer 回源）；本地签名/相对地址原样返回。
 */
export function coverSrcFor(raw: string | null | undefined, taskId: number | string | null | undefined): string | null {
  const u = (raw || '').trim()
  if (!u) return null
  if (/^https?:\/\//i.test(u)) {
    return taskId != null && taskId !== '' ? `/api/tasks/${taskId}/cover-proxy` : httpsSafeUrl(u)
  }
  return u
}
