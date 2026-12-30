import { createRouter, createWebHistory } from 'vue-router'
import { t as tr } from '@/i18n'

/**
 * 2026-12-15 开源单用户化：账号体系已移除，不再有登录/买家/管理后台路由与守卫。
 * /login 仅保留为重定向（旧链接与探针仍会先访问它），落地即工作台。
 */
const router = createRouter({
  history: createWebHistory(),
  routes: [
    { path: '/login', redirect: '/workbench' },
    { path: '/workbench', component: () => import('@/views/Workbench.vue'), meta: { title: 'ui.92fe60c4' } },
    // 观看历史（个人数据）
    { path: '/history', component: () => import('@/views/HistoryView.vue'), meta: { title: 'ui.d136f2f2' } },
    // 关注/追更（#47 2026-12-05）
    { path: '/following', component: () => import('@/views/Following.vue'), meta: { title: 'ui.9e6aba5b' } },
    // 网盘（#87 2026-12-15）
    { path: '/drive', component: () => import('@/views/Drive.vue'), meta: { title: 'ui.4381cca4' } },
    // 频道专属任务页：复用工作台的「频道模式」
    {
      path: '/channel/:id',
      redirect: (to) => ({
        path: '/workbench',
        query: { ...to.query, channel: String(to.params.id) },
      }),
      meta: { title: 'ui.461455f6' },
    },
    // 合集详情页（2026-12-26）：全页复用工作台顶栏/任务卡/回填条目样式，不再用弹窗
    { path: '/collection/:id(\\d+)', component: () => import('@/views/CollectionPage.vue'), meta: { title: 'ui.958330c9' } },
    { path: '/home', component: () => import('@/views/Workbench.vue'), meta: { title: 'ui.92fe60c4' } },
    { path: '/settings', component: () => import('@/views/Settings.vue'), meta: { title: 'ui.3cb0d62f' } },
    // 播放器先给占位标题，笔记加载后 Player 会覆盖为「笔记名 · Vid2Note」
    { path: '/player/:id', component: () => import('@/views/Player.vue'), meta: { title: 'ui.cec2706e' } },
    // 语言学习：字幕笔记聚合 / 单视频字幕笔记 / 默认生词本
    { path: '/notes', component: () => import('@/views/learn/NotesHome.vue'), meta: { title: 'ui.ec4da261' } },
    { path: '/notes/:taskId(\\d+)', component: () => import('@/views/learn/VideoNotes.vue'), meta: { title: 'ui.ec4da261' } },
    { path: '/vocab', component: () => import('@/views/learn/VocabBook.vue'), meta: { title: 'ui.4303a829' } },
    { path: '/', redirect: '/home' },
    { path: '/:pathMatch(.*)*', redirect: '/home' },
  ],
})

// SPA 路由切换同步浏览器标签页标题
router.afterEach((to) => {
  const key = (to.meta.title as string) ?? 'ui.92fe60c4'
  document.title = `${tr(key)} · Vid2Note`
})

export default router
