import { createApp } from 'vue'
import { createPinia } from 'pinia'
import ElementPlus from 'element-plus'
import zhCn from 'element-plus/es/locale/lang/zh-cn'
import 'element-plus/dist/index.css'
import 'element-plus/theme-chalk/dark/css-vars.css'
import App from './App.vue'
import router from './router'
import './styles/main.css'
import { useThemeStore } from '@/stores/theme'
import { useAuthStore } from '@/stores/auth'

const app = createApp(App)
app.use(createPinia())
app.use(router)
app.use(ElementPlus, { locale: zhCn })
useThemeStore().init() // 昼夜主题：默认跟随系统，首次渲染前挂好 .dark 类
// 开源单用户版：启动拉一次本地用户资料（昵称），失败沿用默认值、不阻塞界面
void useAuthStore().load()
app.mount('#app')

// PWA：安全上下文（HTTPS 或 localhost）下注册极简 Service Worker（离线壳+静态资源缓存）；
// HTTP 局域网访问会静默跳过，不影响主流程
if ('serviceWorker' in navigator && window.isSecureContext) {
  window.addEventListener('load', () => {
    navigator.serviceWorker.register('/sw.js').catch((err) => console.warn('[pwa] SW 注册失败', err))
  })
}
