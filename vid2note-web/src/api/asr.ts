import { http } from './http'

/** 本地 ASR Sidecar 状态（首次引导页用；云端 ASR 用户可忽略） */
export interface AsrStatusVO {
  available: boolean
  stub: boolean
  device: string | null
  modelLoaded: boolean
  error: string | null
}

export const fetchAsrStatus = () => http.get<AsrStatusVO>('/asr/status')

/** Windows 便携版本地语音识别（FunASR）扩展包状态（非 portable 返回 portable=false） */
export interface AsrLocalExtensionStatus {
  portable: boolean
  installed: boolean
  /** NOT_INSTALLED | DOWNLOADING | VERIFYING | EXTRACTING | INSTALLED | FAILED */
  state: string
  progress: number
  downloadedBytes: number
  totalBytes: number
  message: string
  error: string | null
  version: string | null
  installedBytes: number
  sidecarAlive: boolean
  sidecarHealthy: boolean
  modelLoaded: boolean
  stub: boolean
  device: string | null
  localActive: boolean
  localProviderId: number | null
  sidecarError: string | null
}

export const fetchLocalExtensionStatus = () =>
  http.get<AsrLocalExtensionStatus>('/asr/local-extension/status')

export const installLocalExtension = () =>
  http.post<AsrLocalExtensionStatus>('/asr/local-extension/install')

export const cancelLocalExtension = () =>
  http.post<AsrLocalExtensionStatus>('/asr/local-extension/cancel')

export const uninstallLocalExtension = () =>
  http.delete<AsrLocalExtensionStatus>('/asr/local-extension')

export const activateLocalExtension = () =>
  http.post<AsrLocalExtensionStatus>('/asr/local-extension/activate')

export const startLocalSidecar = () =>
  http.post<AsrLocalExtensionStatus>('/asr/local-extension/sidecar/start')

export const stopLocalSidecar = () =>
  http.post<AsrLocalExtensionStatus>('/asr/local-extension/sidecar/stop')

/** 手动选择本地 zip 安装（multipart/form-data，字段名 file） */
export const uploadLocalExtension = (file: File, onProgress?: (pct: number) => void) => {
  const fd = new FormData()
  fd.append('file', file)
  return http.post<AsrLocalExtensionStatus>('/asr/local-extension/install-upload', fd, {
    timeout: 0,
    onUploadProgress: (e) => {
      if (onProgress && e.total) {
        onProgress(Math.min(100, Math.round((e.loaded * 100) / e.total)))
      }
    },
  })
}
