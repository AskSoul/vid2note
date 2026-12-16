import { http } from './http'
import type { UserVO } from './types'

/** 本地用户资料（开源单用户版）：只有昵称可改，没有登录名/密码/会员。 */
export const fetchMe = () => http.get<UserVO>('/me')

export const updateMe = (nickname: string) => http.put<UserVO>('/me', { nickname })
