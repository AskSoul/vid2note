import { http } from './http'
import type { TaskVO } from './types'

const PART_SIZE = 8 * 1024 * 1024 // 8MB（技术文档 §5.9）

export interface UploadHandle {
  uploadId: string
  totalParts: number
}

export const uploadInit = (filename: string, size: number, totalParts: number) =>
  http.post<{ uploadId: string; totalParts: number }>('/upload/init', {
    filename,
    size,
    totalParts,
  })

export async function uploadPart(
  uploadId: string,
  partNo: number,
  chunk: Blob,
): Promise<{ receivedParts: number; totalParts: number }> {
  return http.put<{ receivedParts: number; totalParts: number }>(
    `/upload/${uploadId}/${partNo}`,
    chunk,
    { headers: { 'Content-Type': 'application/octet-stream' } },
  )
}

export const uploadComplete = (uploadId: string, md5?: string, templateId?: number, groupId?: number | null) => {
  const body: { md5?: string; templateId?: number; groupId?: number } = {}
  if (md5) body.md5 = md5
  if (templateId) body.templateId = templateId
  if (groupId != null) body.groupId = groupId
  return http.post<TaskVO>(`/upload/${uploadId}/complete`, body)
}

export { PART_SIZE }
