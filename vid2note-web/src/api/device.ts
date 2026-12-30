import { http } from './http'

/** #98 设备配对鉴权接口 */
export interface DeviceAuthStatusVO {
  loopback: boolean
  paired: boolean
  deviceId: string | null
  deviceName: string | null
}

export interface DevicePairingCodeVO {
  code: string
  expiresInSeconds: number
  expiresAt: string
}

export interface DevicePairResultVO {
  token: string
  deviceId: string
  deviceName: string
  expiresInDays: number
}

export interface PairedDeviceVO {
  id: string
  name: string
  createdAt: string | null
  lastSeenAt: string | null
  current: boolean
}

export interface RevokeAllResultVO {
  revoked: number
  devices: PairedDeviceVO[]
}

export const getDeviceAuthStatus = () => http.get<DeviceAuthStatusVO>('/device/auth-status')

export const createDevicePairingCode = () => http.post<DevicePairingCodeVO>('/device/pairing-code')

export const pairDevice = (code: string, deviceName: string) =>
  http.post<DevicePairResultVO>('/device/pair', { code, deviceName })

export const listPairedDevices = () => http.get<PairedDeviceVO[]>('/device/devices')

export const renamePairedDevice = (id: string, name: string) =>
  http.put<PairedDeviceVO[]>(`/device/devices/${encodeURIComponent(id)}`, { name })

export const revokePairedDevice = (id: string) =>
  http.delete<PairedDeviceVO[]>(`/device/devices/${encodeURIComponent(id)}`)

export const revokeAllPairedDevices = (keepCurrent = false) =>
  http.post<RevokeAllResultVO>('/device/devices/revoke-all', { keepCurrent })
