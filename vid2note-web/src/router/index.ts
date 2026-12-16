import { createRouter, createWebHistory } from 'vue-router'

/**
 * 2026-12-15 开源单用户化：账号体系已移除，不再有登录/买家/管理后台路由与守卫。
 * /login 仅保留为重定向（旧链接与探针仍会先访问它），落地即工作台。
 */
const router = createRouter({
  history: createWebHistory(),
  routes: [
    { path: '/login', redirect: '/workbench' },
    { path: '/workbench', component: () => import('@/views/Workbench.vue'), meta: { title: '视频笔记工作台' } },
    // 观看历史（个人数据）
    { path: '/history', component: () => import('@/views/HistoryView.vue'), meta: { title: '历史记录' } },
    // 关注/追更（#47 2026-12-05）
    { path: '/following', component: () => import('@/views/Following.vue'), meta: { title: '订阅' } },
    // 网盘（#87 2026-12-15）
    { path: '/drive', component: () => import('@/views/Drive.vue'), meta: { title: '网盘' } },
    // 频道专属任务页：复用工作台的「频道模式」
    {
      path: '/channel/:id',
      redirect: (to) => ({
        path: '/workbench',
        query: { ...to.query, channel: String(to.params.id) },
      }),
      meta: { title: '频道任务' },
    },
    { path: '/home', component: () => import('@/views/Workbench.vue'), meta: { title: '视频笔记工作台' } },
    { path: '/settings', component: () => import('@/views/Settings.vue'), meta: { title: '设置' } },
    // 播放器先给占位标题，笔记加载后 Player 会覆盖为「笔记名 · Vid2Note」
    { path: '/player/:id', component: () => import('@/views/Player.vue'), meta: { title: '视频笔记' } },
    // 语言学习：字幕笔记聚合 / 单视频字幕笔记 / 默认生词本
    { path: '/notes', component: () => import('@/views/learn/NotesHome.vue'), meta: { title: '笔记' } },
    { path: '/notes/:taskId(\\d+)', component: () => import('@/views/learn/VideoNotes.vue'), meta: { title: '笔记' } },
    { path: '/vocab', component: () => import('@/views/learn/VocabBook.vue'), meta: { title: '生词本' } },
    { path: '/', redirect: '/home' },
    { path: '/:pathMatch(.*)*', redirect: '/home' },
  ],
})

// SPA 路由切换同步浏览器标签页标题
router.afterEach((to) => {
  const t = (to.meta.title as string) ?? '视频笔记工作台'
  document.title = `${t} · Vid2Note`
})

export default router
