<script setup lang="ts">
import { computed, nextTick, ref, watch } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { uploadComplete, uploadInit, uploadPart, PART_SIZE } from '@/api/upload'
import { assignFolderGroups, createGroup } from '@/api/tasks'
import { listMedia, importFromLocal, scanFolder, importFolder, type MediaEntry, type MediaListVO } from '@/api/localMedia'
import type { TaskVO } from '@/api/types'
import { dateLabel, humanSize } from '@/utils/format'
import { isNarrow, isTouch } from '@/composables/useDevice'
import TemplateSelect from '@/components/TemplateSelect.vue'

const visible = defineModel<boolean>({ default: false })
const props = defineProps<{ groupId?: number | null }>()
const emit = defineEmits<{ (e: 'created'): void }>()

// ================= 上传副本（原有分片上传） =================

type ItemStatus = 'pending' | 'uploading' | 'done' | 'failed'
interface Item {
  file: File
  /** 所在文件夹的相对路径（如「剧/S1」，散文件无）——上传完成后按它建分组归位 */
  folder?: string
  createdId?: number
  status: ItemStatus
  partsDone: number
  partsTotal: number
  error?: string
}

/** 待加入项：file + 可选的所在文件夹相对路径 */
interface Picked {
  file: File
  folder?: string
}

const ALLOWED_EXT = ['mp4', 'mkv', 'mov', 'flv', 'webm', 'mp3', 'm4a', 'wav']

/** 多选/文件夹批量加入：列表为唯一事实源，逐个顺序上传（互相独立，单个失败不阻断后续） */
const items = ref<Item[]>([])
const uploading = ref(false)

const pendingCount = computed(() => items.value.filter((i) => i.status === 'pending').length)
const doneCount = computed(() => items.value.filter((i) => i.status === 'done').length)
const failedCount = computed(() => items.value.filter((i) => i.status === 'failed').length)

/** quiet=true（文件夹批量来源）时格式/超限错误聚合为一条提示，避免逐文件刷屏 */
function addFiles(picked: Picked[], opts?: { quiet?: boolean }) {
  const badExt: string[] = []
  const tooLarge: string[] = []
  for (const p of picked) {
    const f = p.file
    if (!f) continue
    const ext = f.name.slice(f.name.lastIndexOf('.') + 1).toLowerCase()
    if (!ALLOWED_EXT.includes(ext)) {
      badExt.push(f.name)
      continue
    }
    if (f.size > 2 * 1024 ** 3) {
      tooLarge.push(f.name)
      continue
    }
    items.value.push({ file: f, folder: p.folder, status: 'pending', partsDone: 0, partsTotal: 0 })
  }
  const sample = (names: string[]) => names.slice(0, 3).join('、') + (names.length > 3 ? ` 等 ${names.length} 个` : '')
  if (opts?.quiet) {
    const parts: string[] = []
    if (badExt.length) parts.push(`${badExt.length} 个不支持的格式（${sample(badExt)}）`)
    if (tooLarge.length) parts.push(`${tooLarge.length} 个超过 2GB（${sample(tooLarge)}）`)
    if (parts.length) ElMessage.warning(`已跳过 ${parts.join('、')}`)
  } else {
    for (const n of badExt) ElMessage.error(`「${n}」不是支持的格式（mp4/mkv/mov/flv/webm/mp3/m4a/wav）`)
    for (const n of tooLarge) ElMessage.error(`「${n}」超过 2GB 上限`)
  }
}

function onChange(f: { raw?: File }) {
  addFiles(f.raw ? [{ file: f.raw }] : [])
}

// ================= 文件夹选择与拖拽（2026-11-08：每层文件夹=一个分组，子文件夹=子分组） =================

/** webkitdirectory 非标准属性 vue-tsc 不认，程序化设置（dialog 内容首次开窗才挂载，故在开窗后设置） */
const dirInput = ref<HTMLInputElement | null>(null)

function pickFolder() {
  dirInput.value?.click()
}

function onDirChange(e: Event) {
  const input = e.target as HTMLInputElement
  addFiles(
    Array.from(input.files ?? []).map((f) => ({ file: f, folder: dirPartOf(f.webkitRelativePath) })),
    { quiet: true },
  )
  input.value = '' // 清空以允许重复选择同一文件夹
}

/** 相对路径去掉文件名 → 所在文件夹（首段=所选/所拖的顶层文件夹，也作为一层分组） */
function dirPartOf(rel: string | undefined): string | undefined {
  if (!rel) return undefined
  const i = Math.max(rel.lastIndexOf('/'), rel.lastIndexOf('\\'))
  return i > 0 ? rel.slice(0, i) : undefined
}

/** readEntries 每次最多返回 100 条，须循环调到空数组才算遍历完 */
function readAllEntries(reader: FileSystemDirectoryReader): Promise<FileSystemEntry[]> {
  return new Promise((resolve, reject) => {
    const out: FileSystemEntry[] = []
    const step = () => {
      reader.readEntries(
        (batch) => {
          if (!batch.length) {
            resolve(out)
            return
          }
          out.push(...batch)
          step()
        },
        (err) => reject(err),
      )
    }
    step()
  })
}

async function entryToPicked(entry: FileSystemEntry, base: string): Promise<Picked[]> {
  const rel = base + entry.name
  if (entry.isFile) {
    const file = await new Promise<File>((resolve, reject) =>
      (entry as FileSystemFileEntry).file(resolve, reject),
    )
    return [{ file, folder: dirPartOf(rel) }]
  }
  if (entry.isDirectory) {
    const children = await readAllEntries((entry as FileSystemDirectoryEntry).createReader())
    const out: Picked[] = []
    for (const c of children) {
      out.push(...(await entryToPicked(c, rel + '/')))
    }
    return out
  }
  return []
}

/** el-upload 只认 dataTransfer.files（文件夹拖入为空），含文件夹时在 capture 阶段拦截自行遍历 */
async function onDropCapture(e: DragEvent) {
  const dt = e.dataTransfer
  if (!dt || !dt.items?.length) return
  // webkitGetAsEntry 必须在事件派发期间同步调用（await 后 items 失效），先收集 entry
  const entries: FileSystemEntry[] = []
  for (const item of Array.from(dt.items)) {
    const en = item.webkitGetAsEntry?.()
    if (en) entries.push(en)
  }
  // 只在有文件夹拖入时接管；纯文件交给 el-upload 原逻辑
  if (!entries.some((en) => en.isDirectory)) return
  e.preventDefault()
  e.stopPropagation()
  const picked: Picked[] = []
  try {
    for (const en of entries) picked.push(...(await entryToPicked(en, '')))
  } catch {
    ElMessage.error('读取拖入的文件夹失败')
    return
  }
  addFiles(picked, { quiet: true })
}

function removeItem(idx: number) {
  const it = items.value[idx]
  if (!it || it.status === 'uploading') return
  items.value.splice(idx, 1)
}

/** 失败重试：回到待传队列（重新走 init，从头传） */
function retryItem(idx: number) {
  const it = items.value[idx]
  if (!it || it.status !== 'failed') return
  it.status = 'pending'
  it.partsDone = 0
  it.partsTotal = 0
  it.error = undefined
  if (!uploading.value) void start()
}

async function uploadOne(it: Item): Promise<TaskVO> {
  it.status = 'uploading'
  const totalParts = Math.ceil(it.file.size / PART_SIZE)
  it.partsTotal = totalParts
  const { uploadId } = await uploadInit(it.file.name, it.file.size, totalParts)
  for (let i = 1; i <= totalParts; i++) {
    const chunk = it.file.slice((i - 1) * PART_SIZE, i * PART_SIZE)
    await uploadPart(uploadId, i, chunk)
    it.partsDone = i
  }
  // 「完成后放入同一分组」开启：组页内=归入当前分组（原行为），顶层=任务先散建、全部成功后统一新建分组收纳
  return await uploadComplete(uploadId, undefined, templateId.value, sameGroup.value ? props.groupId : null)
}

async function start() {
  if (uploading.value) return
  uploading.value = true
  const looseIds: number[] = [] // 散文件（无文件夹归属）——沿用 sameGroup 自动归组逻辑
  try {
    // while 取队首待传项：支持上传中途追加文件 / 重试失败项，移除的项自然跳过
    for (;;) {
      const next = items.value.find((i) => i.status === 'pending')
      if (!next) break
      try {
        const t = await uploadOne(next)
        next.status = 'done'
        next.createdId = t.id
        if (!next.folder) looseIds.push(t.id)
        emit('created')
      } catch (e) {
        next.status = 'failed'
        next.error = e instanceof Error ? e.message : '上传失败'
      }
    }
  } finally {
    uploading.value = false
  }

  // 文件夹项：按文件夹建分组并归位（结构即分组，不看 sameGroup；组页内上传=挂为当前分组的子分组）。
  // 组内顺序=任务在该文件夹内按文件名自然排序（e01、e02…e10）
  const byFolder = new Map<string, number[]>()
  for (const it of [...items.value]
    .filter((i) => i.status === 'done' && i.createdId && i.folder)
    .sort((a, b) => a.file.name.localeCompare(b.file.name, 'zh', { numeric: true }))) {
    const list = byFolder.get(it.folder!) ?? []
    list.push(it.createdId!)
    byFolder.set(it.folder!, list)
  }
  let folderGrouped = 0
  let groupError = ''
  if (byFolder.size) {
    try {
      folderGrouped = await assignFolderGroups(
        [...byFolder.entries()].map(([path, taskIds]) => ({ path, taskIds })),
        props.groupId ?? null,
      )
      emit('created')
    } catch (e) {
      groupError = e instanceof Error ? e.message : '按文件夹建分组失败'
    }
  }

  // 散文件自动归组（原逻辑）：顶层成功 ≥2 个时新建分组收纳（建组失败不影响已创建的任务，仅提示）
  let groupName = ''
  if (sameGroup.value && props.groupId == null && looseIds.length >= 2) {
    try {
      groupName = (await createGroup(`本地视频 ${dateLabel()}`, looseIds)).name
    } catch {
      ElMessage.warning('任务已全部创建，但自动建分组失败，可在工作台手动分组')
    }
  }
  const okCount = doneCount.value
  if (failedCount.value === 0) {
    if (groupError) {
      ElMessage.warning(`已创建 ${okCount} 个笔记任务，但按文件夹建分组失败：${groupError}，可在工作台手动分组`)
    } else {
      const parts: string[] = []
      if (groupName) parts.push(`并放入新分组「${groupName}」`)
      if (folderGrouped > 0) parts.push('并按文件夹归入分组')
      ElMessage.success(`已创建 ${okCount} 个笔记任务${parts.length ? parts.join('，') : ''}，超出同时生成数量的将自动排队`)
    }
    items.value = []
    visible.value = false
  } else {
    ElMessage.warning(`${doneCount.value} 个成功，${failedCount.value} 个失败，可单独重试或移除`)
    if (groupError) ElMessage.warning(`按文件夹建分组失败：${groupError}，可在工作台手动分组`)
  }
  if (groupName) emit('created')
}

// ================= 本地媒体库（引用模式，不复制文件） =================

const mode = ref<'upload' | 'local'>('upload')
const media = ref<MediaListVO | null>(null)
const mediaLoading = ref(false)
const mediaError = ref('')
/** 勾选的文件 Windows 路径 */
const checked = ref<string[]>([])
const importing = ref(false)

async function loadMedia(dir?: string) {
  mediaLoading.value = true
  mediaError.value = ''
  try {
    media.value = await listMedia(dir)
    checked.value = []
  } catch (e) {
    media.value = null
    mediaError.value = e instanceof Error ? e.message : '读取媒体库失败'
  } finally {
    mediaLoading.value = false
  }
}

function toggleCheck(path: string) {
  const i = checked.value.indexOf(path)
  if (i >= 0) {
    checked.value.splice(i, 1)
  } else {
    checked.value.push(path)
  }
}

function checkAll() {
  const all = media.value?.files.map((f) => f.path) ?? []
  const every = all.length > 0 && all.every((p) => checked.value.includes(p))
  checked.value = every ? [] : all
}

async function doImport() {
  if (!checked.value.length || importing.value) return
  importing.value = true
  try {
    const tasks = await importFromLocal(
      [...checked.value],
      templateId.value,
      sameGroup.value ? props.groupId : null,
    )
    // 顶层批量引入自动归组（与上传副本页签同款）
    let groupName = ''
    if (sameGroup.value && props.groupId == null && tasks.length >= 2) {
      try {
        groupName = (await createGroup(`本地视频 ${dateLabel()}`, tasks.map((t) => t.id))).name
      } catch {
        ElMessage.warning('任务已全部创建，但自动建分组失败，可在工作台手动分组')
      }
    }
    emit('created')
    if (groupName) ElMessage.success(`已创建 ${tasks.length} 个笔记任务，并放入新分组「${groupName}」`)
    else ElMessage.success(`已创建 ${tasks.length} 个笔记任务，超出同时生成数量的将自动排队`)
    checked.value = []
    visible.value = false
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : '引入失败')
  } finally {
    importing.value = false
  }
}

/** 引入整个文件夹（2026-11-08）：目录建为分组、子目录建为子分组，文件按所在文件夹归入对应分组（引用模式） */
async function importWholeFolder(d: MediaEntry) {
  if (importing.value) return
  let total = 0
  try {
    const scan = await scanFolder(d.path)
    total = scan.total
    if (!total) {
      ElMessage.info(`「${d.name}」（含子目录）下没有音视频文件`)
      return
    }
    if (total > 500) {
      ElMessage.warning(`「${d.name}」（含子目录）共有 ${total} 个音视频文件，单次最多引入 500 个，请进入子文件夹分批引入`)
      return
    }
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : '扫描文件夹失败')
    return
  }
  try {
    await ElMessageBox.confirm(
      `将引入「${d.name}」及其子目录下的全部音视频文件（共 ${total} 个）：「${d.name}」建为分组` +
        `${props.groupId != null ? '（当前分组的子分组）' : ''}、其子目录建为子分组，文件按所在文件夹归入对应分组；引用原文件不复制、不占磁盘配额。`,
      '引入整个文件夹',
      { type: 'info', confirmButtonText: `引入 ${total} 个`, cancelButtonText: '取消' },
    )
  } catch {
    return // 取消确认
  }
  importing.value = true
  try {
    const tasks = await importFolder(d.path, templateId.value, props.groupId ?? null)
    emit('created')
    checked.value = []
    ElMessage.success(`已创建 ${tasks.length} 个笔记任务并按文件夹归入分组，超出同时生成数量的将自动排队`)
    visible.value = false
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : '引入失败')
  } finally {
    importing.value = false
  }
}

// ================= 公共 =================

/** 总结模板：0=默认模板，-2=内容总结，-1=灵活总结，>0=自定义模板 id（上传/引入整批共用） */
const templateId = ref(0)

/** 完成后放入同一分组：组页内默认开=本批归入当前分组（原行为）；顶层默认关，开启后成功 ≥2 个自动新建分组收纳 */
const sameGroup = ref(false)
const sameGroupHint = computed(() =>
  props.groupId != null ? '开启：本批任务放入当前分组' : '开启：完成后自动新建分组收纳本批任务',
)

// 上传中关掉对话框再打开：保留列表继续展示进度（后台循环仍在跑）；空闲时开窗重置
watch(visible, async (v) => {
  if (v) {
    // dialog 内容首次开窗才挂载：开窗后补设 webkitdirectory（非标准属性 vue-tsc 不认，程序化设置）
    await nextTick()
    if (dirInput.value) {
      dirInput.value.webkitdirectory = true
    }
  }
  if (v && !uploading.value) {
    items.value = []
    templateId.value = 0
    sameGroup.value = props.groupId != null
    mode.value = 'upload'
    media.value = null
    checked.value = []
  }
})

watch(mode, (m) => {
  // 切到媒体库页签时按需加载（开窗重置后首次进入 / 之后手动刷新）
  if (m === 'local' && !media.value && !mediaLoading.value) {
    void loadMedia()
  }
})
</script>

<template>
  <el-dialog
    :persistent="false"
    v-model="visible"
    title="上传本地视频"
    width="520px"
    :close-on-click-modal="!uploading && !importing"
  >
    <el-tabs v-model="mode">
      <el-tab-pane label="上传副本" name="upload">
        <div @drop.capture="onDropCapture">
          <el-upload
            drag
            multiple
            :auto-upload="false"
            :show-file-list="false"
            accept=".mp4,.mkv,.mov,.flv,.webm,.mp3,.m4a,.wav"
            :on-change="onChange"
          >
            <div style="padding: 20px 0">
              <div style="font-size: 28px">🎞️</div>
              <div style="margin-top: 8px">点击或拖拽文件 / 文件夹到此处（可多选）</div>
              <div class="muted">mp4 / mkv / mov / flv / webm / mp3 / m4a / wav，单个 ≤ 2GB，8MB 分片上传</div>
              <el-button
                v-if="!isNarrow && !isTouch"
                link
                type="primary"
                size="small"
                style="margin-top: 4px"
                @click.stop="pickFolder"
              >选择文件夹（含子文件夹，自动按文件夹建分组）</el-button>
            </div>
          </el-upload>
          <!-- 文件夹选择：webkitdirectory 非标准属性 vue-tsc 不认，挂载后程序化设置 -->
          <input ref="dirInput" type="file" multiple style="display: none" @change="onDirChange" />
        </div>

        <div v-if="items.length" class="upload-list">
          <div v-for="(it, idx) in items" :key="idx" class="upload-item">
            <div class="upload-item-main">
              <div style="display: flex; justify-content: space-between; gap: 8px">
                <span class="upload-item-name" :title="(it.folder ? it.folder + '/' : '') + it.file.name">
                  <span v-if="it.folder" class="upload-item-folder">{{ it.folder }}/</span>{{ it.file.name }}
                </span>
                <span class="muted" style="white-space: nowrap">{{ humanSize(it.file.size) }}</span>
              </div>
              <template v-if="it.status === 'uploading'">
                <el-progress
                  :percentage="it.partsTotal ? Math.round((it.partsDone / it.partsTotal) * 100) : 0"
                  :stroke-width="8"
                  style="margin-top: 6px"
                />
                <div class="muted">已上传分片 {{ it.partsDone }}/{{ it.partsTotal }}</div>
              </template>
              <div v-else-if="it.status === 'done'" class="upload-ok">✓ 已完成，笔记任务已创建</div>
              <template v-else-if="it.status === 'failed'">
                <div class="upload-fail">{{ it.error }}</div>
                <el-button link type="primary" size="small" @click="retryItem(idx)">重试</el-button>
              </template>
            </div>
            <el-button
              link
              :disabled="uploading && it.status === 'uploading'"
              @click="removeItem(idx)"
            >移除</el-button>
          </div>
        </div>
        <div v-if="items.length" class="muted" style="margin-top: 6px">
          共 {{ items.length }} 个 · 待传 {{ pendingCount }} · 完成 {{ doneCount }}
          <template v-if="failedCount"> · 失败 {{ failedCount }}</template>
        </div>
      </el-tab-pane>

      <el-tab-pane label="本地媒体库" name="local">
        <div class="media-hint muted">
          直接引用原文件建任务（不复制、不占磁盘配额，任务秒建）；原文件移动 / 删除后笔记将无法播放。
        </div>
        <div class="media-bar">
          <el-button size="small" :disabled="!media?.parent" @click="loadMedia(media?.parent ?? undefined)">
            ⬅ 上一级
          </el-button>
          <span class="media-path" :title="media?.current">{{ media?.current || '—' }}</span>
          <el-select
            v-if="(media?.roots.length ?? 0) > 1"
            :model-value="media?.current"
            size="small"
            style="width: 130px"
            @change="(d: string) => loadMedia(d)"
          >
            <el-option v-for="r in media!.roots" :key="r" :label="r" :value="r" />
          </el-select>
          <el-button size="small" circle :loading="mediaLoading" title="刷新" @click="loadMedia(media?.current)">⟳</el-button>
        </div>

        <div v-if="mediaError" class="upload-fail" style="padding: 8px 2px">{{ mediaError }}</div>

        <div v-else class="media-list" v-loading="mediaLoading">
          <template v-if="media">
            <div
              v-for="d in media.dirs"
              :key="d.path"
              class="media-row"
              @click="loadMedia(d.path)"
            >
              <span class="media-name">📁 {{ d.name }}</span>
              <el-button
                link
                type="primary"
                size="small"
                class="media-dir-import"
                :disabled="importing"
                title="引入整个文件夹（含子目录），目录建为分组、子目录建为子分组"
                @click.stop="importWholeFolder(d)"
              >引入</el-button>
            </div>
            <div
              v-for="f in media.files"
              :key="f.path"
              class="media-row"
              :class="{ checked: checked.includes(f.path) }"
              @click="toggleCheck(f.path)"
            >
              <el-checkbox
                :model-value="checked.includes(f.path)"
                @click.stop
                @change="toggleCheck(f.path)"
              />
              <span class="media-name" :title="f.name">{{ f.name }}</span>
              <span class="muted" style="white-space: nowrap; font-size: 12px">
                {{ f.size == null ? '' : humanSize(f.size) }}
              </span>
            </div>
            <div v-if="!media.dirs.length && !media.files.length" class="muted" style="padding: 14px 2px">
              此目录下没有音视频文件
            </div>
          </template>
        </div>
        <div v-if="media && media.files.length" class="media-foot muted">
          已选 {{ checked.length }}/{{ media.files.length }} 个
          <el-button link type="primary" size="small" @click="checkAll">
            {{ checked.length === media.files.length ? '全不选' : '全选' }}
          </el-button>
        </div>
      </el-tab-pane>
    </el-tabs>

    <div style="display: flex; align-items: center; gap: 10px; margin-top: 14px">
      <span class="muted">总结模板</span>
      <TemplateSelect v-model="templateId" />
    </div>

    <div style="display: flex; align-items: center; gap: 10px; margin-top: 10px">
      <span class="muted">完成后放入同一分组</span>
      <el-switch v-model="sameGroup" :disabled="uploading || importing" />
      <span class="muted" style="font-size: 12px">{{ sameGroupHint }}</span>
    </div>

    <template #footer>
      <el-button @click="visible = false">{{ uploading ? '后台继续' : '取消' }}</el-button>
      <el-button
        v-if="mode === 'upload'"
        type="primary"
        :disabled="!pendingCount"
        :loading="uploading"
        @click="start"
      >
        {{ uploading ? `上传中 ${doneCount + failedCount}/${items.length}` : `开始上传${pendingCount > 1 ? `（${pendingCount} 个）` : ''}` }}
      </el-button>
      <el-button
        v-else
        type="primary"
        :disabled="!checked.length"
        :loading="importing"
        @click="doImport"
      >
        引入{{ checked.length > 1 ? `（${checked.length} 个）` : '' }}
      </el-button>
    </template>
  </el-dialog>
</template>

<style scoped>
.upload-list {
  margin-top: 12px;
  max-height: 260px;
  overflow-y: auto;
  border: 1px solid var(--el-border-color-lighter);
  border-radius: 6px;
}
.upload-item {
  display: flex;
  align-items: flex-start;
  gap: 8px;
  padding: 8px 10px;
}
.upload-item + .upload-item {
  border-top: 1px solid var(--el-border-color-lighter);
}
.upload-item-main {
  flex: 1;
  min-width: 0;
}
.upload-item-name {
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.upload-item-folder {
  color: var(--el-text-color-secondary);
}
.media-dir-import {
  flex-shrink: 0;
}
.upload-ok {
  margin-top: 4px;
  color: var(--el-color-success);
  font-size: 12px;
}
.upload-fail {
  margin-top: 4px;
  color: var(--el-color-danger);
  font-size: 12px;
  line-height: 1.5;
}

.media-hint {
  font-size: 12px;
  line-height: 1.6;
  margin-bottom: 8px;
}
.media-bar {
  display: flex;
  align-items: center;
  gap: 8px;
  margin-bottom: 8px;
}
.media-path {
  flex: 1;
  min-width: 0;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  font-size: 13px;
  direction: rtl; /* 长路径从右往左截断，保住最深层目录名可见 */
  text-align: left;
}
.media-list {
  max-height: 300px;
  overflow-y: auto;
  border: 1px solid var(--el-border-color-lighter);
  border-radius: 6px;
  min-height: 120px;
}
.media-row {
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 7px 10px;
  cursor: pointer;
}
.media-row:hover {
  background: var(--el-fill-color-light);
}
.media-row.checked {
  background: var(--el-color-primary-light-9);
}
.media-name {
  flex: 1;
  min-width: 0;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  font-size: 13px;
}
.media-foot {
  margin-top: 6px;
  font-size: 12px;
  display: flex;
  align-items: center;
  gap: 4px;
}

/* ---------- 手机端：本地媒体库工具行（上一级+路径+多盘选择+刷新）窄屏允许换行 ---------- */
@media (max-width: 768px) {
  .media-bar {
    flex-wrap: wrap;
    row-gap: 6px;
  }
}
</style>
