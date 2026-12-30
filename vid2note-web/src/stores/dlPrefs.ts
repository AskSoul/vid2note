import { reactive, watch } from 'vue'
import { t as tr } from '@/i18n'

/** 导图下载格式 */
export type MapFormat = 'png' | 'svg'
/** 批量下载文件夹组织方式：video=按视频分文件夹 / kind=按文件类型分文件夹 */
export type BatchLayout = 'video' | 'kind'
/** 视频下载清晰度档位（链接任务，档位上限；0=原画，无高度上限取平台最高可播 H.264 档，多数平台即 1080P） */
export type VideoQuality = 0 | 1080 | 720 | 480 | 360
/** 视频下载容器（链接任务合流，-c copy 只换容器不重编码；上传任务保持源文件） */
export type VideoFmt = 'mp4' | 'mkv' | 'ts'
/** 音频下载格式（#63 2026-12-04 四选项统一语义）：
 *  source=原样（直出源文件，扩展名跟随源）/ m4a=源 AAC 直接 copy、否则转 192k AAC /
 *  mp3=从源转码 / wav=从源转 PCM */
export type AudioFmt = 'source' | 'm4a' | 'mp3' | 'wav'
/** 文档类下载格式（文稿/文章/字幕/笔记；docx 由前端生成，内容与原生格式同口径） */
export type DocFmt = 'txt' | 'docx'

/** 批量下载类型（与视频笔记页下载菜单一一对应；导图一种，按 mapFmt 暂存 PNG 或 SVG 内部 kind；
 *  视频容器随 videoFmt、音频随 audioFmt、文档四类随 docFmt） */
export const DOWNLOAD_KINDS = [
  { key: 'txt', get label() { return tr('ui.6999c2f1') } },
  { key: 'article', get label() { return tr('ui.e1ae7ef3') } },
  { key: 'srt', get label() { return tr('ui.ef44a4f4') } },
  { key: 'md', get label() { return tr('ui.b7293316') } },
  { key: 'quick', get label() { return tr('ui.bd6b5b3c') } },
  { key: 'audio', get label() { return tr('ui.dd3232e5') } },
  { key: 'video', get label() { return tr('ui.e81ed0f6') } },
  { key: 'map', get label() { return tr('ui.b5cca2e4') } },
  { key: 'pdf', get label() { return tr('ui.277102c8') } },
] as const
const KIND_KEYS: string[] = DOWNLOAD_KINDS.map((k) => k.key)

const bool = (key: string, def: boolean): boolean => {
  const v = localStorage.getItem(key)
  return v === null ? def : v === '1'
}
const num = (key: string, def: number): number => {
  const v = localStorage.getItem(key)
  if (v === null || v === '') return def
  const n = Number(v)
  return Number.isFinite(n) ? n : def
}
const str = <T extends string>(key: string, def: T, allowed: readonly T[]): T => {
  const v = localStorage.getItem(key)
  return v && (allowed as readonly string[]).includes(v) ? (v as T) : def
}

/**
 * 下载偏好（设置 → 下载设置 与 播放器/工作台下载弹窗读写同一份响应式状态）：
 * - confirm=下载时弹出选择窗口（关闭后文稿/笔记/导图/视频按下方默认直接下载；字幕 PDF 始终弹出导出窗口）；
 * - txtTs/txtSpk/mdKeepTs/mapFmt/videoQ=各下载类型默认选项（弹窗确认后写回，下次预填）；
 * - batchKinds/batchLayout=批量下载默认勾选类型与文件夹组织（批量弹窗内改动同步写回）；
 * - pdf*=字幕 PDF 样式（ExportPdfDialog 三处入口共享：学习中心/播放器/批量），showSpk 沿用旧 key
 *   v2n_pdf_speaker（老用户勾选状态无缝迁移）；
 * - localStorage 写入失败（隐私模式等）静默忽略，仅本次会话生效。
 */
/** 双语输出旧单开关（2026-11-08 早版）：拆分为按类型三开关时读旧值作默认，老用户开启状态无缝迁移 */
const legacyBilingual = bool('v2n_dl_bilingual', false)

export const dlPrefs = reactive({
  confirm: bool('v2n_dl_confirm', true),
  /** 双语输出（按类型独立）：开启的下载类型逐句附带译文（批量下载同样生效；副语言跟随学习模式副字幕
   *  偏好，与视频语言相同时自动翻转；未翻译的任务下载时先在线翻译） */
  biTxt: bool('v2n_dl_bi_txt', legacyBilingual),
  biArticle: bool('v2n_dl_bi_article', legacyBilingual),
  biSrt: bool('v2n_dl_bi_srt', legacyBilingual),
  txtTs: bool('v2n_dl_txt_ts', false),
  txtSpk: bool('v2n_dl_txt_spk', false),
  mdKeepTs: bool('v2n_dl_md_ts', true),
  /** 下载总结使用译文（#105，默认关；无译文回退原文） */
  mdTrans: bool('v2n_dl_md_trans', false),
  /** 下载导图使用译文树（#105，默认关；无译文回退原图） */
  mapTrans: bool('v2n_dl_map_trans', false),
  mapFmt: str<MapFormat>('v2n_dl_map_fmt', 'png', ['png', 'svg']),
  videoQ: num('v2n_dl_video_q', 720) as VideoQuality,
  /** 视频容器（链接任务合流下载，mkv/ts 仅换容器零质量损失；上传任务下载保持源文件不受影响） */
  videoFmt: str<VideoFmt>('v2n_dl_video_fmt', 'mp4', ['mp4', 'mkv', 'ts']),
  /** 音频格式（#63：单一语义口径，设置/批量/播放器三处同绑；旧值 m4a=原样 → 迁移为 source） */
  audioFmt: ((): AudioFmt => {
    const v = localStorage.getItem('v2n_dl_audio_fmt')
    if (v === 'm4a') {
      // 旧语义 'm4a' 实为「原样直出」→ 迁移为 source（#63 第 6 点）
      try { localStorage.setItem('v2n_dl_audio_fmt', 'source') } catch { /* ignore */ }
      return 'source'
    }
    return v === 'mp3' || v === 'wav' || v === 'source' ? (v as AudioFmt) : 'source'
  })(),
  /** 文档类格式（文稿/文章/字幕/笔记，docx 前端生成暂存；默认 txt 原生格式） */
  docFmt: str<DocFmt>('v2n_dl_doc_fmt', 'txt', ['txt', 'docx']),
  batchKinds: ((): string[] => {
    try {
      const v = JSON.parse(localStorage.getItem('v2n_dl_batch_kinds') ?? '[]')
      if (Array.isArray(v)) {
        const valid = v.filter((k): k is string => typeof k === 'string' && KIND_KEYS.includes(k))
        if (valid.length) return valid
      }
    } catch {
      /* ignore */
    }
    return ['txt', 'srt', 'md']
  })(),
  batchLayout: str<BatchLayout>('v2n_dl_batch_layout', 'video', ['video', 'kind']),
  /* 字幕 PDF 样式 */
  pdfMainSize: num('v2n_pdf_main_size', 14),
  pdfSubSize: num('v2n_pdf_sub_size', 12),
  pdfLineGap: num('v2n_pdf_line_gap', 10),
  pdfShowNo: bool('v2n_pdf_show_no', true),
  pdfShowTime: bool('v2n_pdf_show_time', true),
  pdfShowNotes: bool('v2n_pdf_show_notes', true),
  pdfBilingual: bool('v2n_pdf_bilingual', false),
  pdfRangeFav: bool('v2n_pdf_range_fav', false),
  pdfRangeNoted: bool('v2n_pdf_range_noted', false),
  pdfShowSpk: bool('v2n_pdf_speaker', true),
})

const PERSIST: [keyof typeof dlPrefs, string][] = [
  ['confirm', 'v2n_dl_confirm'],
  ['biTxt', 'v2n_dl_bi_txt'],
  ['biArticle', 'v2n_dl_bi_article'],
  ['biSrt', 'v2n_dl_bi_srt'],
  ['txtTs', 'v2n_dl_txt_ts'],
  ['txtSpk', 'v2n_dl_txt_spk'],
  ['mdKeepTs', 'v2n_dl_md_ts'],
  ['mdTrans', 'v2n_dl_md_trans'],
  ['mapTrans', 'v2n_dl_map_trans'],
  ['mapFmt', 'v2n_dl_map_fmt'],
  ['videoQ', 'v2n_dl_video_q'],
  ['videoFmt', 'v2n_dl_video_fmt'],
  ['audioFmt', 'v2n_dl_audio_fmt'],
  ['docFmt', 'v2n_dl_doc_fmt'],
  ['batchKinds', 'v2n_dl_batch_kinds'],
  ['batchLayout', 'v2n_dl_batch_layout'],
  ['pdfMainSize', 'v2n_pdf_main_size'],
  ['pdfSubSize', 'v2n_pdf_sub_size'],
  ['pdfLineGap', 'v2n_pdf_line_gap'],
  ['pdfShowNo', 'v2n_pdf_show_no'],
  ['pdfShowTime', 'v2n_pdf_show_time'],
  ['pdfShowNotes', 'v2n_pdf_show_notes'],
  ['pdfBilingual', 'v2n_pdf_bilingual'],
  ['pdfRangeFav', 'v2n_pdf_range_fav'],
  ['pdfRangeNoted', 'v2n_pdf_range_noted'],
  ['pdfShowSpk', 'v2n_pdf_speaker'],
]
for (const [k, key] of PERSIST) {
  watch(
    () => dlPrefs[k],
    (v) => {
      try {
        localStorage.setItem(
          key,
          typeof v === 'boolean' ? (v ? '1' : '0') : typeof v === 'string' ? v : JSON.stringify(v),
        )
      } catch {
        /* ignore */
      }
    },
  )
}
