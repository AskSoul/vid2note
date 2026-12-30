import { http } from './http'
import type {
  ArtifactHistoryVO,
  CategoryVO,
  GroupVO,
  HistoryContentVO,
  NoteVO,
  PageVO,
  RegenTarget,
  SummarySavedVO,
  TaskVO,
} from './types'

/** templateId：0/缺省=标准总结，-1=灵活总结，>0=自定义模板 id；groupId=直接创建到该分组内；
 *  subLang=字幕轨语言偏好（2026-11-16 B 站英文素材选轨）：素材批量创建传 'en'（无 en 轨走语音转写），个人创建不传=auto 现行为 */
export const createTask = (url: string, templateId?: number, groupId?: number | null, subLang?: string) => {
  const body: { url: string; templateId?: number; groupId?: number; subLang?: string } = { url }
  if (templateId) body.templateId = templateId
  if (groupId != null) body.groupId = groupId
  if (subLang) body.subLang = subLang
  return http.post<TaskVO>('/tasks', body)
}

/** authorId（2026-12-05-7 订阅频道专属任务页）：按平台作者 ID 过滤，只在频道页用 */
export const listTasks = (params: {
  status?: string
  categoryId?: number
  archived?: boolean
  authorId?: string
  /** 2026-12-26 任务来源过滤：工作台普通列表传 manual（只显示普通任务）；频道模式/笔记页不传 */
  taskOrigin?: string
  page: number
  size: number
}) => http.get<PageVO<TaskVO>>('/tasks', { params })

/** 分类下拉计数（2026-12-04 #48）：按当前视图条件聚合、忽略 categoryId 自身；none=未分类。
 *  authorId（2026-12-08）：频道页传订阅创作者 ID，计数只统计该创作者的任务。
 *  taskOrigin（2026-12-26）：工作台普通列表传 manual，与列表同口径。 */
export const fetchCategoryCounts = (params: { status?: string; archived?: boolean; platforms?: string; authorId?: string; taskOrigin?: string }) =>
  http.get<{ counts: Record<string, number>; none: number; total: number }>('/tasks/category-counts', { params })

/** 难度 AI 精判（#16B 2026-11-17，admin 端点人工触发）：四维判读，结果落库并返回 */
export const levelAiJudge = (id: number) =>
  http.post<{ overall: string; vocab: string; syntax: string; discourse: string; schema: string; reason: string }>(
    `/admin/tasks/${id}/level-ai`,
  )

/** 批量 AI 判读（#28③ 2026-11-19，上架候选一键判读）：并发 2 限速，单批 ≤200，逐条 ok/error */
export const levelAiBatch = (taskIds: number[]) =>
  http.post<{ taskId: number; ok: boolean; overall?: string; error?: string }[]>('/admin/tasks/level-ai-batch', {
    taskIds,
  })

export const archiveTask = (id: number, archived: boolean) =>
  http.put<TaskVO>(`/tasks/${id}/archive`, { archived })

export const setTaskCategory = (id: number, categoryId: number | null) =>
  http.put<TaskVO>(`/tasks/${id}/category`, { categoryId })

// ================= 笔记分组（手机应用式） =================

/** 移入/移出分组。scope（2026-12-06 分组隔离）：缺省=工作台；'notes'=笔记页（只改 notes_group_id） */
export const setTaskGroup = (id: number, groupId: number | null, scope?: 'notes') =>
  http.put<TaskVO>(`/tasks/${id}/group`, { groupId }, scope ? { params: { scope } } : undefined)

/** @deprecated 旧版整层顺序保存：序号权威已收归服务端，仅保留兼容（服务端忽略写入） */
export const saveBoardOrder = (items: { type: 'task' | 'group'; id: number }[]) =>
  http.put<void>('/tasks/board-order', { items })

/**
 * 拖拽落位（意图）：把卡片插到某张锚点卡的前/后，服务端事务内重读整层稠密落库。
 *
 * ★ 2026-12-08 由「绝对 index」改为「相对锚点」。原因：前端可见序列受筛选影响
 * （状态/平台/难度/时长/可商用/归档/订阅作者），服务端规范序列是全量集合，两边下标空间
 * 不同——实测同一用户前端可见 10 张未分组卡、服务端序列 23 张，传 index=3 会落到另一张卡
 * 旁边，表现为「拖到 A 位置却落到 B / 顺序乱套」。
 *
 * 新语义：anchor=null 时 before=放到最前、after=放到最后。锚点卡若已失效，服务端回退到末尾。
 */
export const moveBoardCard = (
  layerGroupId: number | null,
  type: 'task' | 'group',
  id: number,
  anchor: { type: 'task' | 'group'; id: number } | null,
  side: 'before' | 'after',
  scope?: 'notes',
) =>
  http.post<void>(
    '/tasks/board/move',
    {
      layerGroupId,
      type,
      id,
      anchorType: anchor?.type ?? null,
      anchorId: anchor?.id ?? null,
      anchorSide: side,
    },
    scope ? { params: { scope } } : undefined,
  )

/** 时间排序组卡重排（意图）：组卡新序合并进混排序列的组卡槽位（槽位保留、笔记卡不动） */
export const saveBoardGroupOrder = (layerGroupId: number | null, groupIds: number[], scope?: 'notes') =>
  http.post<void>('/tasks/board/group-order', { layerGroupId, groupIds }, scope ? { params: { scope } } : undefined)

/** 分组列表。scope（2026-12-06 分组隔离）：缺省=工作台；'notes'=笔记页独立分组树 */
export const listGroups = (scope?: 'notes') =>
  http.get<GroupVO[]>('/tasks/groups', scope ? { params: { scope } } : undefined)

/** 创建分组（taskIds 可选：拖拽卡片合并建组时一次移入） */
export const createGroup = (
  name: string,
  taskIds?: number[],
  parentGroupId?: number | null,
  scope?: 'notes',
) =>
  http.post<GroupVO>(
    '/tasks/groups',
    taskIds?.length || parentGroupId != null
      ? { name, taskIds: taskIds || [], parentGroupId: parentGroupId ?? undefined }
      : { name },
    scope ? { params: { scope } } : undefined,
  )

/** 文件夹批量建组+归位（整文件夹上传完成后）：每个文件夹路径映射分组、子文件夹映射子分组，返回归位任务数 */
export const assignFolderGroups = (items: { path: string; taskIds: number[] }[], rootParentId?: number | null) =>
  http.post<number>('/tasks/groups/folder-tree', { items, rootParentId: rootParentId ?? null })

export const renameGroup = (id: number, name: string) => http.put<GroupVO>(`/tasks/groups/${id}`, { name })

/** 删除分组：解散（默认，组与子组删除、笔记移出到上一层）或真删（deleteTasks=true，子分组与笔记一并永久删除） */
export const deleteGroup = (id: number, deleteTasks?: boolean) =>
  http.delete<void>(`/tasks/groups/${id}`, deleteTasks ? { params: { deleteTasks: true } } : undefined)

/** 移动分组到指定父层：parentGroupId=null 升为顶级，否则挂为该分组的子分组（嵌套分组） */
export const moveGroup = (id: number, parentGroupId: number | null) =>
  http.post<GroupVO>(`/tasks/groups/${id}/move`, { parentGroupId })

export const listCategories = () => http.get<CategoryVO[]>('/tasks/categories')

export const createCategory = (name: string) => http.post<CategoryVO>('/tasks/categories', { name })

export const renameCategory = (id: number, name: string) =>
  http.put<CategoryVO>(`/tasks/categories/${id}`, { name })

export const deleteCategory = (id: number) => http.delete<void>(`/tasks/categories/${id}`)

export const getTask = (id: number) => http.get<TaskVO>(`/tasks/${id}`)

export const getNote = (id: number) => http.get<NoteVO>(`/tasks/${id}/note`)

/* note 预取（2026-11-13 起播提速）：素材库点卡片时提前发起 note 请求，Player 挂载时消费——
 * 省掉「进页后才开始请求」的一整段等待（后端 cues/summary 解析 + 网络 RTT），预取失败自然回落正常拉取 */
const notePrefetch = new Map<number, Promise<NoteVO>>()
export const prefetchNote = (id: number) => {
  if (!notePrefetch.has(id)) notePrefetch.set(id, getNote(id))
}
export const takePrefetchedNote = (id: number): Promise<NoteVO> | null => {
  const p = notePrefetch.get(id) ?? null
  notePrefetch.delete(id)
  return p
}

export const retryTask = (id: number) => http.post<TaskVO>(`/tasks/${id}/retry`)

/** 重新生成产物（2026-12-28 三产物解耦：只重建被选中的目标，不再自动级联下游）：transcript=强制语音识别重转（可显式关联 summary/mindmap）；summary=重出总结（可显式关联 mindmap）；mindmap=按当前总结调 LLM 生成；
 * templateId 可选换总结模板（0=标准总结，-1=灵活总结，>0=自定义；缺省=沿用任务当前模板） */
/** 字幕 PDF 矢量生成（批量打包用）：payload=前端按导出预览同口径组装的总结数据，后端 openhtmltopdf 渲染矢量 PDF */
export const buildTaskPdf = (id: number, payload: Record<string, unknown>) =>
  http.post<Blob>(`/tasks/${id}/pdf`, payload, { responseType: 'blob' })

export const regenTask = (id: number, targets: RegenTarget[], templateId?: number, clearLearn?: boolean) => {
  const body: { targets: RegenTarget[]; templateId?: number; clearLearn?: boolean } = { targets }
  if (templateId !== undefined) body.templateId = templateId
  if (clearLearn) body.clearLearn = true
  return http.post<TaskVO>(`/tasks/${id}/regen`, body)
}

/** 产物历史版本（重新生成前自动快照的旧产物，新→旧） */
export const getTaskHistory = (id: number) => http.get<ArtifactHistoryVO[]>(`/tasks/${id}/history`)

/** 历史版本内容（type=summary→text / cues→cues / map→mapTree / vocab→vocab） */
export const getTaskHistoryContent = (id: number, hid: number) =>
  http.get<HistoryContentVO>(`/tasks/${id}/history/${hid}/content`)

/** 总结编辑保存：整篇覆盖 summary.md（不自动重建导图；返回现有导图 + revision + mapStale 待更新标记） */
export const saveTaskSummary = (
  id: number,
  md: string,
  opts?: { snapshot?: boolean; baseRevision?: string | null },
) =>
  http.put<SummarySavedVO>(`/tasks/${id}/summary`, {
    md,
    snapshot: opts?.snapshot,
    baseRevision: opts?.baseRevision,
  })

/** 翻译总结/导图为指定第一/第二语言码（同语言有效缓存不重复请求；目标==源语言后端直接返回状态） */
export const translateTaskSummary = (id: number, lang: string) =>
  http.post<import('./types').TranslationState>(`/tasks/${id}/summary/translate`, { lang })

export const translateTaskMap = (id: number, lang: string) =>
  http.post<import('./types').TranslationState>(`/tasks/${id}/map/translate`, { lang })

/** 保存总结译文编辑（lang 定位译文版本；自动保存 + baseRevision 冲突保护） */
export const saveTaskSummaryTranslation = (
  id: number,
  md: string,
  opts?: { baseRevision?: string | null; lang?: string | null },
) =>
  http.put<import('./types').TranslationState>(`/tasks/${id}/summary/translation`, {
    md,
    baseRevision: opts?.baseRevision,
    lang: opts?.lang ?? undefined,
  })

/** 同步总结原文/译文（lang 定位译文版本）：side 缺省自动（单侧改动增量同步 / 两侧都改冲突返回 conflict=true） */
export const syncTaskSummaryTranslation = (id: number, side?: 'source' | 'translation', lang?: string | null) =>
  http.post<import('./types').SummarySyncResult>(
    `/tasks/${id}/summary/translation/sync`,
    { ...(side ? { side } : {}), ...(lang ? { lang } : {}) },
  )

export const deleteTask = (id: number) => http.delete<void>(`/tasks/${id}`)

/** 批量下载：暂存前端生成内容（kind=map 导图 PNG / mapSvg 导图 SVG / article 文章 TXT，纯 base64，
 *  后端打包 zip 时取用，1h 过期自动清理；fmt=docx 时文档类四 kind 按 Word 文档取用）；
 *  返回成功暂存数 */
export const stageBatchArtifacts = (items: { taskId: number; kind: string; data: string; fmt?: string }[]) =>
  http.post<number>('/tasks/batch-download/stage', { items })

/** SSE 进度订阅（EventSource 无法携带 Header，用 access_token 参数认证） */
/** 用户级聚合进度流：单条 SSE 连接接收该用户全部处理中任务的进度（批量创建不超出浏览器并发连接限制） */
export function openAllTaskEvents(
  accessToken: string,
  onProgress: (taskId: number, status: string, progress: number, stepDetail: string | null) => void,
  onTerminal: () => void,
): EventSource {
  const es = new EventSource(`/api/tasks/events?access_token=${encodeURIComponent(accessToken)}`)
  es.addEventListener('progress', (ev) => {
    try {
      const data = JSON.parse((ev as MessageEvent).data) as {
        taskId: number
        status: string
        progress: number
        stepDetail: string | null
      }
      onProgress(data.taskId, data.status, data.progress, data.stepDetail)
      if (data.status === 'DONE' || data.status === 'FAILED') {
        es.close()
      }
    } catch {
      /* 忽略坏帧 */
    }
  })
  es.onerror = () => {
    es.close()
    onTerminal()
  }
  return es
}