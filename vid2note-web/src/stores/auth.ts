import { defineStore } from 'pinia'
import { fetchMe } from '@/api/profile'
import type { UserVO } from '@/api/types'
import { t as tr } from '@/i18n'

/**
 * 2026-12-15 开源单用户化：不再有登录/注册/买家/会员。
 * 保留同名 store 与 isStaff/isBuyer 等字段，是为了让现有页面（AI 助手显隐、设置分组）
 * 与探针注入（window.__v2n_token / pinia.auth）零改动过渡。
 */
function localUser(): UserVO {
  return {
    id: 1,
    email: null,
    nickname: tr('ui.cfe13ff6'),
    accountId: 'local',
    role: 'ADMIN',
    expiresAt: null,
    mustChangePassword: 0,
  }
}

export const useAuthStore = defineStore('auth', {
  state: () => ({
    user: localUser() as UserVO | null,
    /** 仅为探针/旧代码兼容保留；服务端已不做鉴权。 */
    accessToken: 'local' as string | null,
  }),
  getters: {
    isAuthed: () => true,
    isStaff: () => true,
    isBuyer: () => false,
    isExpired: () => false,
  },
  actions: {
    /** 启动/刷新时拉一次本地用户资料（昵称等）。失败保持默认值，不阻塞界面。 */
    async load() {
      try {
        this.user = await fetchMe()
      } catch {
        /* 后端未起/首启：沿用默认本地用户 */
      }
    },
    setSession(_accessToken: string, user: UserVO) {
      this.accessToken = 'local'
      this.user = user
    },
    setUser(user: UserVO) {
      this.user = user
    },
    setToken(_accessToken: string) {
      this.accessToken = 'local'
    },
    clear() {
      this.accessToken = 'local'
      this.user = localUser()
    },
  },
})
