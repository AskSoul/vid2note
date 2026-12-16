/* Vid2Note 极简 Service Worker：离线壳 + 静态资源缓存（PWA「安装到桌面」用）
   策略刻意保守，避免任何业务数据过期问题：
   - 只缓存导航壳（index.html）与带内容 hash 的 /assets/ 构建产物；
   - /api/ 等动态请求一律直连网络（不拦截）；
   - 其余同源 GET（favicon、manifest、guide 图片等）也直连，不做缓存。 */
const CACHE = 'v2n-shell-v1'

self.addEventListener('install', (e) => {
  e.waitUntil(
    caches
      .open(CACHE)
      .then((c) => c.add('/'))
      .then(() => self.skipWaiting()),
  )
})

self.addEventListener('activate', (e) => {
  e.waitUntil(
    caches
      .keys()
      .then((keys) => Promise.all(keys.filter((k) => k !== CACHE).map((k) => caches.delete(k))))
      .then(() => self.clients.claim()),
  )
})

self.addEventListener('fetch', (e) => {
  const req = e.request
  if (req.method !== 'GET') return
  const url = new URL(req.url)
  if (url.origin !== self.location.origin) return
  if (url.pathname.startsWith('/api/')) return

  // 导航请求：网络优先，成功即刷新壳缓存；断网时回退缓存壳（SPA 接管路由）
  if (req.mode === 'navigate') {
    e.respondWith(
      fetch(req)
        .then((res) => {
          const copy = res.clone()
          caches.open(CACHE).then((c) => c.put('/', copy))
          return res
        })
        .catch(() => caches.match('/')),
    )
    return
  }

  // 带 hash 的构建产物：内容不变文件名变，缓存优先
  if (url.pathname.startsWith('/assets/')) {
    e.respondWith(
      caches.match(req).then(
        (hit) =>
          hit ||
          fetch(req).then((res) => {
            if (res.ok) {
              const copy = res.clone()
              caches.open(CACHE).then((c) => c.put(req, copy))
            }
            return res
          }),
      ),
    )
  }
})
