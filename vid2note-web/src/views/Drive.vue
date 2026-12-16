<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, reactive, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import { ArrowLeft, Document, Folder, Link, MoreFilled, Refresh, VideoPlay } from '@element-plus/icons-vue'
import { deleteTask } from '@/api/tasks'
import { workbenchTemplateId } from '@/utils/template'
import { withBack } from '@/utils/nav'
import { useSummaryToggle } from '@/composables/useSummaryToggle'
import ContextMenu from '@/components/ContextMenu.vue'
import type { ContextMenuItem } from '@/components/contextMenuTypes'
import {
  baiduPanWebUrl,
  createDriveTask,
  driveImportCookie,
  driveList,
  driveLogout,
  drivePollQr,
  driveStartQr,
  driveStatus,
  driveStreamUrl,
  type DriveFile,
  type DriveQrStart,
  type DriveStatus,
} from '@/api/drive'

/**
 * #87 网盘（2026-12-15，M1）：百度网盘单独入口。
 * - 登录：扫码（协议级，实验性）默认 + 粘贴 Cookie 兜底；Cookie 存服务端加密。
 * - 浏览：目录树 + 文件列表（默认只看视频）。
 * - 播放：后端流式代理（Range），不暴露百度 dlink/Cookie。
 * - 网页版跳转：每行/播放弹窗提供「在百度网盘网页版打开」（F 兜底入口）。
 */
const router = useRouter()
const route = useRoute()

const loading = ref(true)
const st = ref<DriveStatus | null>(null)
const listLoading = ref(false)
const error = ref('')
const initialDir = typeof route.query.dir === 'string' && route.query.dir.startsWith('/') ? route.query.dir : '/'
const dir = ref(initialDir)
const onlyVideo = ref(route.query.onlyVideo !== '0')
const list = ref<Awaited<ReturnType<typeof driveList>> | null>(null)
const entries = computed(() => list.value?.entries ?? [])
const videoEntries = computed(() => entries.value.filter((f) => f.isVideo))
const crumbs = computed(() => dir.value.split('/').filter(Boolean))

const { summary, refreshSummary, toggleSummary } = useSummaryToggle()
const rowMenu = reactive({ visible: false, x: 0, y: 0, file: null as DriveFile | null })
const blankMenu = reactive({ visible: false, x: 0, y: 0 })
const batchMode = ref(false)
const selected = reactive(new Set<string>())
const batchRunning = ref(false)
const batchText = ref('')
let taskPollTimer = 0

const loginMode = ref<'qr' | 'cookie'>('qr')
const qr = ref<DriveQrStart | null>(null)
const qrStatus = ref<'idle' | 'waiting' | 'scanned' | 'confirmed' | 'expired' | 'error'>('idle')
const qrMsg = ref('')
const savingCookie = ref(false)
const cookieText = ref('')
let pollTimer = 0
let pollStopped = true

/* #87 M2：每行「生成笔记」的并发 loading（按文件 path 记，多个可同时创建） */
const creatingNotes = reactive(new Set<string>())

const playerVisible = ref(false)
const playing = ref<DriveFile | null>(null)
const streamSrc = ref('')
const videoEl = ref<HTMLVideoElement | null>(null)
const playError = ref('')

const qrTone = computed(() => ({
  ok: qrStatus.value === 'confirmed',
  warn: qrStatus.value === 'expired' || qrStatus.value === 'error',
}))

onMounted(loadStatus)
onBeforeUnmount(() => {
  stopPoll()
  stopTaskPoll()
  pauseVideo()
})

async function loadStatus() {
  loading.value = true
  try {
    st.value = await driveStatus()
    if (st.value.connected && st.value.valid !== false) {
      await openDir(dir.value)
    } else {
      list.value = null
      // 未连接/登录失效：直接出二维码，少一次点击
      if (loginMode.value === 'qr' && !qr.value) void startQr()
    }
  } catch (e) {
    st.value = null
    ElMessage.error(e instanceof Error ? e.message : '读取网盘状态失败')
  } finally {
    loading.value = false
  }
}

async function openDir(d: string) {
  listLoading.value = true
  error.value = ''
  try {
    const r = await driveList(d, onlyVideo.value)
    list.value = r
    dir.value = r.dir
    syncDriveQuery()
    ensureTaskPoll()
  } catch (e) {
    const msg = e instanceof Error ? e.message : '读取目录失败'
    error.value = msg
    if (/登录|Cookie|失效/i.test(msg)) {
      st.value = { connected: true, valid: false, message: msg }
    }
  } finally {
    listLoading.value = false
  }
}

/** 目录/只看视频进 URL：从播放器返回时能恢复同一目录（back 参数是进入前的 fullPath） */
function syncDriveQuery() {
  const q: Record<string, string> = {}
  for (const [k, v] of Object.entries(route.query)) {
    if (k !== 'dir' && k !== 'onlyVideo' && typeof v === 'string') q[k] = v
  }
  if (dir.value !== '/') q.dir = dir.value
  if (!onlyVideo.value) q.onlyVideo = '0'
  void router.replace({ path: '/drive', query: q }).catch(() => {})
}

function onOnlyVideoChange() {
  syncDriveQuery()
  reload()
}

function reload() {
  if (!st.value?.connected || st.value.valid === false) return
  void openDir(dir.value)
}

function onRow(f: DriveFile) {
  if (batchMode.value) {
    if (f.isVideo) toggleSel(f)
    return
  }
  if (f.isDir) void openDir(f.path)
  else if (f.isVideo) playFile(f)
}

function pathAt(i: number) {
  return '/' + crumbs.value.slice(0, i + 1).join('/')
}

// ==================== 任务状态 / 轮询 ====================

function isTaskActive(f: DriveFile) {
  return !!f.taskId && ['PENDING', 'DOWNLOADING', 'TRANSCRIBING', 'SUMMARIZING', 'MINDMAPPING'].includes(f.taskStatus || '')
}

function taskLabel(f: DriveFile) {
  if (!f.taskId) return '生成'
  if (f.taskStatus === 'DONE') return '打开'
  if (f.taskStatus === 'FAILED') return '重试'
  return '生成中'
}

function taskButtonType(f: DriveFile) {
  if (f.taskStatus === 'DONE') return 'primary'
  if (f.taskStatus === 'FAILED') return 'warning'
  return 'success'
}

function ensureTaskPoll() {
  const active = entries.value.some(isTaskActive)
  if (active && !taskPollTimer) {
    taskPollTimer = window.setInterval(() => void silentRefresh(), 5000)
  } else if (!active) {
    stopTaskPoll()
  }
}

function stopTaskPoll() {
  if (taskPollTimer) {
    window.clearInterval(taskPollTimer)
    taskPollTimer = 0
  }
}

async function silentRefresh() {
  try {
    const r = await driveList(dir.value, onlyVideo.value)
    list.value = r
    dir.value = r.dir
    ensureTaskPoll()
  } catch {
    /* 静默轮询失败不打扰 */
  }
}

async function onTaskButton(f: DriveFile) {
  if (isTaskActive(f)) return
  if (f.taskStatus === 'DONE' && f.taskId) {
    openTask(f)
    return
  }
  await createNote(f)
}

function openTask(f: DriveFile) {
  if (!f.taskId) return
  router.push(withBack('/player/' + f.taskId, route.fullPath))
}

async function deleteNote(f: DriveFile) {
  if (!f.taskId) return
  try {
    await ElMessageBox.confirm(`删除笔记「${f.name}」？只删除笔记/任务，不会删除网盘文件。`, '删除笔记', {
      type: 'warning',
    })
  } catch {
    return
  }
  try {
    await deleteTask(f.taskId)
    ElMessage.success('已删除笔记')
    await silentRefresh()
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : '删除失败')
  }
}

// ==================== 批量管理 ====================

function enterBatch() {
  closeRowMenu()
  closeBlankMenu()
  batchMode.value = true
  selected.clear()
}

function exitBatch() {
  batchMode.value = false
  selected.clear()
}

function toggleSel(f: DriveFile) {
  if (!f.isVideo) return
  if (selected.has(f.path)) selected.delete(f.path)
  else selected.add(f.path)
}

const allVideosSelected = computed(
  () => videoEntries.value.length > 0 && videoEntries.value.every((f) => selected.has(f.path)),
)

function toggleAll(v: boolean | string | number) {
  if (v) videoEntries.value.forEach((f) => selected.add(f.path))
  else selected.clear()
}

async function batchGenerate() {
  if (batchRunning.value) return
  const picked = entries.value.filter((f) => f.isVideo && selected.has(f.path))
  const targets = picked.filter((f) => !isTaskActive(f) && f.taskStatus !== 'DONE')
  const skipped = picked.length - targets.length
  if (!targets.length) {
    ElMessage.info(skipped ? `选中的 ${skipped} 条都已有笔记或正在生成` : '请先选择视频')
    return
  }
  const total = targets.reduce((s, f) => s + (f.size || 0), 0)
  if (targets.length > 10 || total > 2 * 1024 * 1024 * 1024) {
    try {
      await ElMessageBox.confirm(
        `共 ${targets.length} 条视频、合计 ${fmtSize(total)}，将排队在后台生成；百度网盘非会员限速时耗时较长。继续？`,
        '批量生成笔记',
        { type: 'warning' },
      )
    } catch {
      return
    }
  }
  batchRunning.value = true
  let idx = 0
  let ok = 0
  let fail = 0
  const queue = [...targets]
  const worker = async () => {
    while (queue.length) {
      const f = queue.shift()
      if (!f) break
      batchText.value = `正在生成 ${Math.min(idx + 1, targets.length)}/${targets.length}…`
      idx++
      try {
        await createDriveTask(f.path, f.name, workbenchTemplateId())
        ok++
      } catch {
        fail++
      }
    }
  }
  try {
    await Promise.all(Array.from({ length: Math.min(3, targets.length) }, () => worker()))
    if (fail === 0) ElMessage.success(`已批量生成 ${ok} 条${skipped ? `（跳过 ${skipped} 条已有笔记）` : ''}`)
    else ElMessage.warning(`批量生成完成：成功 ${ok} 条，失败 ${fail} 条${skipped ? `，跳过 ${skipped} 条` : ''}`)
    await silentRefresh()
    exitBatch()
  } finally {
    batchRunning.value = false
    batchText.value = ''
  }
}

async function batchDelete() {
  if (batchRunning.value) return
  const targets = entries.value.filter((f) => selected.has(f.path) && f.taskId)
  if (!targets.length) {
    ElMessage.info('选中的视频没有可删除的笔记')
    return
  }
  try {
    await ElMessageBox.confirm(`删除选中的 ${targets.length} 条笔记？只删除笔记/任务，不会删除网盘文件。`, '批量删除笔记', {
      type: 'warning',
    })
  } catch {
    return
  }
  batchRunning.value = true
  let ok = 0
  let fail = 0
  const queue = [...targets]
  const worker = async () => {
    while (queue.length) {
      const f = queue.shift()
      if (!f?.taskId) break
      try {
        await deleteTask(f.taskId)
        ok++
      } catch {
        fail++
      }
    }
  }
  try {
    await Promise.all(Array.from({ length: Math.min(3, targets.length) }, () => worker()))
    if (fail === 0) ElMessage.success(`已删除 ${ok} 条笔记`)
    else ElMessage.warning(`批量删除完成：成功 ${ok} 条，失败 ${fail} 条`)
    await silentRefresh()
    exitBatch()
  } finally {
    batchRunning.value = false
  }
}

// ==================== 右键菜单 ====================

const rowMenuItems = computed<ContextMenuItem[]>(() => {
  const f = rowMenu.file
  if (!f) return []
  const items: ContextMenuItem[] = []
  if (f.isVideo) {
    if (isTaskActive(f)) {
      items.push({ key: 'processing', label: `生成中 ${f.taskProgress ?? 0}%`, disabled: true, action: () => {} })
    } else if (f.taskStatus === 'DONE') {
      items.push({ key: 'open', label: '打开笔记', action: () => openTask(f) })
    } else {
      items.push({
        key: 'gen',
        label: f.taskStatus === 'FAILED' ? '重试生成' : '生成笔记',
        action: () => createNote(f),
      })
    }
    if (f.taskId) items.push({ key: 'del', label: '删除笔记', danger: true, action: () => deleteNote(f) })
    items.push({ key: 'batch', label: '批量管理', divider: true, action: () => enterBatch() })
    items.push({
      key: 'web',
      label: '在百度网盘网页版打开',
      action: () => {
        window.open(baiduPanWebUrl(f.path, true), '_blank', 'noopener')
      },
    })
  } else if (f.isDir) {
    items.push({ key: 'openDir', label: '打开文件夹', action: () => openDir(f.path) })
  }
  return items
})

const blankMenuItems = computed<ContextMenuItem[]>(() => {
  const items: ContextMenuItem[] = [
    {
      key: 'summary',
      label: summary.on ? '总结开启' : '总结关闭',
      checked: summary.on,
      disabled: summary.loading,
      action: () => toggleSummary(),
    },
  ]
  if (st.value?.connected && st.value.valid !== false) {
    items.push({ key: 'refresh', label: '刷新', divider: true, action: () => reload() })
    items.push({
      key: 'batch',
      label: batchMode.value ? '退出批量管理' : '批量管理',
      action: () => (batchMode.value ? exitBatch() : enterBatch()),
    })
  }
  return items
})

function openRowMenu(e: MouseEvent, f: DriveFile) {
  if (batchMode.value) return
  e.preventDefault()
  e.stopPropagation()
  rowMenu.file = f
  rowMenu.x = e.clientX
  rowMenu.y = e.clientY
  rowMenu.visible = true
  void refreshSummary()
}

function openRowMenuByButton(e: MouseEvent, f: DriveFile) {
  if (batchMode.value) return
  e.preventDefault()
  e.stopPropagation()
  const r = (e.currentTarget as HTMLElement).getBoundingClientRect()
  rowMenu.file = f
  rowMenu.x = Math.max(8, r.right - 160)
  rowMenu.y = r.bottom + 4
  rowMenu.visible = true
  void refreshSummary()
}

function closeRowMenu() {
  rowMenu.visible = false
}

function onPageContextMenu(e: MouseEvent) {
  const t = e.target as Element | null
  if (t?.closest('.file-row, .drive-topbar, .el-dialog, .el-message-box, .el-popper')) return
  e.preventDefault()
  blankMenu.x = e.clientX
  blankMenu.y = e.clientY
  blankMenu.visible = true
  void refreshSummary()
}

function closeBlankMenu() {
  blankMenu.visible = false
}

// ==================== 登录 ====================

function switchMode(m: 'qr' | 'cookie') {
  loginMode.value = m
  if (m !== 'qr') {
    stopPoll()
  } else if (!qr.value || qrStatus.value === 'expired' || qrStatus.value === 'error') {
    void startQr()
  } else if (qrStatus.value === 'waiting' || qrStatus.value === 'scanned') {
    // 从「粘贴 Cookie」切回来：二维码还在有效期内，恢复轮询
    startPolling()
    schedulePoll(0)
  }
}

async function startQr() {
  stopPoll()
  qr.value = null
  qrStatus.value = 'waiting'
  qrMsg.value = '正在获取二维码…'
  try {
    qr.value = await driveStartQr()
    qrStatus.value = 'waiting'
    qrMsg.value = '用百度 App 扫码登录'
    startPolling()
    schedulePoll(0)
  } catch (e) {
    qrStatus.value = 'error'
    qrMsg.value = e instanceof Error ? e.message : '获取二维码失败'
  }
}

function schedulePoll(delay = 400) {
  if (pollStopped) return
  window.clearTimeout(pollTimer)
  pollTimer = window.setTimeout(() => void pollOnce(), delay)
}

async function pollOnce() {
  if (pollStopped || !qr.value) return
  try {
    const r = await drivePollQr(qr.value.sessionId)
    if (r.status === 'confirmed') {
      stopPoll()
      qrStatus.value = 'confirmed'
      qrMsg.value = '登录成功，正在读取网盘…'
      st.value = { connected: true, valid: true, message: null }
      await loadStatus()
      return
    }
    if (r.status === 'expired' || r.status === 'error') {
      stopPoll()
      qrStatus.value = r.status
      qrMsg.value = r.message || (r.status === 'expired' ? '二维码已过期' : '登录失败')
      return
    }
    qrStatus.value = r.status === 'scanned' ? 'scanned' : 'waiting'
    qrMsg.value = r.message || (r.status === 'scanned' ? '已扫码，请在手机上确认' : '等待扫码…')
    schedulePoll(400)
  } catch (e) {
    qrStatus.value = 'error'
    qrMsg.value = e instanceof Error ? e.message : '轮询失败'
    stopPoll()
  }
}

function stopPoll() {
  pollStopped = true
  window.clearTimeout(pollTimer)
}

function startPolling() {
  pollStopped = false
}

async function saveCookie() {
  const text = cookieText.value.trim()
  if (!text) {
    ElMessage.warning('请先粘贴 Cookie')
    return
  }
  savingCookie.value = true
  try {
    st.value = await driveImportCookie(text)
    cookieText.value = ''
    ElMessage.success('已连接百度网盘')
    await loadStatus()
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : 'Cookie 校验失败')
  } finally {
    savingCookie.value = false
  }
}

async function doLogout() {
  try {
    await ElMessageBox.confirm('断开后需要重新扫码或粘贴 Cookie 才能使用网盘。确定断开？', '断开百度网盘', {
      type: 'warning',
    })
  } catch {
    return
  }
  try {
    await driveLogout()
    st.value = { connected: false, valid: null, message: null }
    list.value = null
    qr.value = null
    qrStatus.value = 'idle'
    loginMode.value = 'qr'
    void startQr()
    ElMessage.success('已断开')
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : '断开失败')
  }
}

// ==================== 播放 ====================

function playFile(f: DriveFile) {
  if (!f.isVideo) return
  playing.value = f
  playError.value = ''
  streamSrc.value = driveStreamUrl(f.path)
  playerVisible.value = true
}

/** #87 M2：网盘视频 → 生成笔记任务（沿用工作台左侧已选模板；任务进工作台后走现有管线） */
async function createNote(f: DriveFile) {
  if (!f.isVideo || creatingNotes.has(f.path)) return
  creatingNotes.add(f.path)
  try {
    const id = await createDriveTask(f.path, f.name, workbenchTemplateId())
    f.taskId = id
    f.taskStatus = 'PENDING'
    f.taskProgress = 0
    ensureTaskPoll()
    ElMessage.success(`已创建笔记任务 #${id}，可在工作台查看`)
    await silentRefresh()
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : '创建任务失败')
  } finally {
    creatingNotes.delete(f.path)
  }
}

function onVideoError() {
  if (!playing.value) return
  playError.value = '播放失败：可能是网盘直链失效、文件过大/会员专属，或浏览器不支持该格式'
}

function retryPlay() {
  if (!playing.value) return
  playError.value = ''
  streamSrc.value = driveStreamUrl(playing.value.path)
}

function onPlayerClosed() {
  pauseVideo()
  streamSrc.value = ''
  playing.value = null
  playError.value = ''
}

function pauseVideo() {
  try {
    videoEl.value?.pause()
  } catch {
    /* ignore */
  }
}

// ==================== 格式化 ====================

function fmtSize(n: number) {
  if (!n || n < 0) return '—'
  const u = ['B', 'KB', 'MB', 'GB', 'TB']
  let i = 0
  let v = n
  while (v >= 1024 && i < u.length - 1) {
    v /= 1024
    i++
  }
  return (i === 0 ? v : v.toFixed(v >= 100 ? 0 : 1)) + ' ' + u[i]
}

function fmtTime(epoch: number) {
  const d = new Date(epoch * 1000)
  const p = (x: number) => String(x).padStart(2, '0')
  return `${d.getFullYear()}-${p(d.getMonth() + 1)}-${p(d.getDate())} ${p(d.getHours())}:${p(d.getMinutes())}`
}
</script>

<template>
  <div class="drive-page" @contextmenu="onPageContextMenu">
    <div class="drive-topbar">
      <el-button text :icon="ArrowLeft" @click="router.push('/workbench')">工作台</el-button>
      <span class="drive-title">网盘</span>
      <div class="drive-actions">
        <template v-if="st?.connected">
          <el-button :icon="Refresh" :loading="listLoading" @click="reload">刷新</el-button>
          <el-button text type="danger" @click="doLogout">断开</el-button>
        </template>
      </div>
    </div>

    <div class="drive-scroll">
      <div class="drive-body">
        <div v-if="loading" class="drive-loading" v-loading="true" />

        <div v-else-if="!st?.connected || st.valid === false" class="drive-login panel">
          <el-alert
            v-if="st?.valid === false"
            class="login-warn"
            type="warning"
            :closable="false"
            :title="st.message || '百度网盘登录已失效，请重新登录'"
          />
          <div class="login-tabs">
            <button :class="{ on: loginMode === 'qr' }" @click="switchMode('qr')">扫码登录</button>
            <button :class="{ on: loginMode === 'cookie' }" @click="switchMode('cookie')">粘贴 Cookie</button>
          </div>

          <template v-if="loginMode === 'qr'">
            <div class="qr-box">
              <img v-if="qr?.imageDataUrl" :src="qr.imageDataUrl" class="qr-img" alt="百度网盘登录二维码" />
              <div v-else class="qr-empty">正在获取二维码…</div>
              <div class="qr-status" :class="qrTone">{{ qrMsg || '用百度 App 扫码登录' }}</div>
              <el-button
                v-if="!qr || qrStatus === 'expired' || qrStatus === 'error'"
                type="primary"
                @click="startQr"
              >获取二维码</el-button>
            </div>
            <p class="login-tip">
              用 <b>百度 App / 手机百度</b> 扫码；手机上确认后自动完成登录。扫码失败可切「粘贴 Cookie」。<br />
              扫码走百度 Passport 协议（非官方公开接口），若百度更新可能导致失效。
            </p>
          </template>

          <template v-else>
            <p class="login-tip">
              浏览器打开 <a href="https://pan.baidu.com/" target="_blank" rel="noopener">pan.baidu.com</a> 并登录 →
              F12 → Network → 任意请求 → 复制请求头里的 <code>Cookie</code> 整段粘贴到下面（至少包含
              <code>BDUSS</code>）。
            </p>
            <el-input
              v-model="cookieText"
              type="textarea"
              :rows="5"
              placeholder="BDUSS=…; STOKEN=…; PTOKEN=…"
            />
            <div class="login-submit">
              <el-button type="primary" :loading="savingCookie" @click="saveCookie">保存并校验</el-button>
            </div>
          </template>
        </div>

        <template v-else>
          <div class="drive-toolbar panel">
            <div class="breadcrumb">
              <button class="crumb" @click="openDir('/')">根目录</button>
              <template v-for="(seg, i) in crumbs" :key="i">
                <span class="crumb-sep">/</span>
                <button class="crumb" @click="openDir(pathAt(i))">{{ seg }}</button>
              </template>
            </div>
            <label class="only-video">
              <el-switch v-model="onlyVideo" size="small" @change="onOnlyVideoChange" />
              只看视频
            </label>
          </div>

          <div v-if="error" class="drive-error">
            <el-alert :title="error" type="error" :closable="false" />
          </div>
          <div v-else class="drive-list panel" v-loading="listLoading">
            <div v-if="!entries.length" class="drive-empty">
              {{ onlyVideo ? '这个目录没有视频（可关掉「只看视频」查看全部文件）' : '空目录' }}
            </div>
            <div
              v-for="f in entries"
              :key="f.path"
              class="file-row"
              :class="{ dir: f.isDir, video: f.isVideo, 'batch-mode': batchMode, picked: selected.has(f.path) }"
              @click="onRow(f)"
              @contextmenu.prevent.stop="openRowMenu($event, f)"
            >
              <el-checkbox
                v-if="batchMode && f.isVideo"
                class="row-check"
                :model-value="selected.has(f.path)"
                @click.stop
                @change="toggleSel(f)"
              />
              <div class="file-ico">
                <el-icon :size="20">
                  <Folder v-if="f.isDir" />
                  <VideoPlay v-else-if="f.isVideo" />
                  <Document v-else />
                </el-icon>
              </div>
              <div class="file-main">
                <div class="file-name" :title="f.name">{{ f.name }}</div>
                <div class="file-meta">
                  <span v-if="f.isDir">文件夹</span>
                  <span v-else-if="f.isVideo">视频 · {{ fmtSize(f.size) }}<template v-if="f.mtime"> · {{ fmtTime(f.mtime) }}</template></span>
                  <span v-else>文件 · {{ fmtSize(f.size) }}<template v-if="f.mtime"> · {{ fmtTime(f.mtime) }}</template></span>
                </div>
              </div>
              <div class="file-actions" @click.stop>
                <a
                  v-if="f.isVideo"
                  class="row-link"
                  :href="baiduPanWebUrl(f.path, f.isVideo)"
                  target="_blank"
                  rel="noopener"
                  title="在百度网盘网页版打开"
                ><el-icon><Link /></el-icon></a>
                <el-button v-if="f.isVideo" size="small" type="primary" plain @click="playFile(f)">播放</el-button>
                <el-button
                  v-if="f.isVideo"
                  size="small"
                  :type="taskButtonType(f)"
                  plain
                  :loading="isTaskActive(f) || creatingNotes.has(f.path)"
                  :disabled="isTaskActive(f)"
                  :title="f.taskStatus === 'DONE' ? '打开已生成的笔记' : '下载完整视频后生成笔记（转写/总结/词汇/导图）'"
                  @click="onTaskButton(f)"
                >{{ taskLabel(f) }}</el-button>
                <el-button
                  v-if="f.isVideo"
                  size="small"
                  text
                  class="row-more"
                  title="更多操作"
                  @click="openRowMenuByButton($event, f)"
                ><el-icon><MoreFilled /></el-icon></el-button>
              </div>
            </div>
          </div>
        </template>
      </div>
    </div>

    <div v-if="batchMode" class="drive-batchbar">
      <el-checkbox :model-value="allVideosSelected" @change="toggleAll">全选</el-checkbox>
      <span class="batch-count">已选 {{ selected.size }} / 共 {{ videoEntries.length }}</span>
      <span v-if="batchText" class="batch-text">{{ batchText }}</span>
      <span class="batch-spacer" />
      <el-button size="small" type="success" plain :loading="batchRunning" @click="batchGenerate">批量生成</el-button>
      <el-button size="small" type="danger" plain :loading="batchRunning" @click="batchDelete">批量删除笔记</el-button>
      <el-button size="small" @click="exitBatch">完成</el-button>
    </div>

    <ContextMenu
      :visible="rowMenu.visible"
      :x="rowMenu.x"
      :y="rowMenu.y"
      :items="rowMenuItems"
      @close="closeRowMenu"
    />
    <ContextMenu
      :visible="blankMenu.visible"
      :x="blankMenu.x"
      :y="blankMenu.y"
      :items="blankMenuItems"
      @close="closeBlankMenu"
    />

    <el-dialog
      v-model="playerVisible"
      :title="playing?.name || '播放'"
      width="min(920px, 94vw)"
      destroy-on-close
      class="drive-player-dialog"
      @closed="onPlayerClosed"
    >
      <div class="player-wrap">
        <video
          v-if="streamSrc"
          ref="videoEl"
          :src="streamSrc"
          controls
          autoplay
          playsinline
          class="drive-video"
          @error="onVideoError"
        />
        <div v-if="playError" class="play-error">
          <el-alert :title="playError" type="error" :closable="false" />
          <el-button size="small" @click="retryPlay">重试</el-button>
        </div>
      </div>
      <template #footer>
        <a v-if="playing" class="web-link" :href="baiduPanWebUrl(playing.path, true)" target="_blank" rel="noopener">
          在百度网盘网页版打开
        </a>
        <el-button @click="playerVisible = false">关闭</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<style scoped>
.drive-page {
  height: 100dvh;
  display: flex;
  flex-direction: column;
  background: var(--v2n-bg, #f5f6f7);
}
.drive-topbar {
  height: 56px;
  flex: none;
  display: flex;
  align-items: center;
  gap: 10px;
  padding: 0 16px;
  background: #fff;
  border-bottom: 1px solid var(--v2n-border, #e5e7eb);
}
.drive-title {
  font-weight: 600;
  font-size: 16px;
}
.drive-actions {
  margin-left: auto;
  display: flex;
  gap: 8px;
  align-items: center;
}
.drive-scroll {
  flex: 1;
  min-height: 0;
  overflow: auto;
}
.drive-body {
  max-width: 1100px;
  margin: 0 auto;
  padding: 18px 16px 32px;
}
.drive-loading {
  height: 240px;
}
.panel {
  background: #fff;
  border: 1px solid var(--v2n-border, #e5e7eb);
  border-radius: 12px;
}
.drive-login {
  max-width: 720px;
  margin: 40px auto;
  padding: 22px;
}
.login-warn {
  margin-bottom: 14px;
}
.login-tabs {
  display: flex;
  gap: 8px;
  margin-bottom: 18px;
}
.login-tabs button {
  border: 1px solid var(--v2n-border, #e5e7eb);
  background: #fff;
  border-radius: 8px;
  padding: 8px 16px;
  cursor: pointer;
  color: var(--v2n-text, #222);
}
.login-tabs button.on {
  background: #2a6df4;
  border-color: #2a6df4;
  color: #fff;
}
.qr-box {
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 10px;
  padding: 8px 0 4px;
}
.qr-img {
  width: 220px;
  height: 220px;
  border: 1px solid #eee;
  border-radius: 10px;
  background: #fff;
}
.qr-empty {
  width: 220px;
  height: 220px;
  display: flex;
  align-items: center;
  justify-content: center;
  color: #999;
  border: 1px dashed #ddd;
  border-radius: 10px;
}
.qr-status {
  font-size: 14px;
  color: #666;
  min-height: 20px;
}
.qr-status.ok {
  color: #157a35;
}
.qr-status.warn {
  color: #c0392b;
}
.login-tip {
  font-size: 13px;
  line-height: 1.8;
  color: #777;
  margin: 14px 0 0;
}
.login-tip code {
  background: #f2f3f5;
  padding: 1px 4px;
  border-radius: 4px;
}
.login-submit {
  margin-top: 12px;
  text-align: right;
}
.drive-toolbar {
  display: flex;
  align-items: center;
  gap: 12px;
  padding: 10px 14px;
  margin-bottom: 12px;
  flex-wrap: wrap;
}
.breadcrumb {
  display: flex;
  align-items: center;
  gap: 2px;
  flex: 1;
  min-width: 0;
  flex-wrap: wrap;
}
.crumb {
  border: none;
  background: none;
  color: #2a6df4;
  cursor: pointer;
  padding: 2px 4px;
  font-size: 14px;
  max-width: 220px;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.crumb:hover {
  text-decoration: underline;
}
.crumb-sep {
  color: #bbb;
}
.only-video {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  font-size: 13px;
  color: #666;
  flex: none;
}
.drive-error {
  margin-bottom: 12px;
}
.drive-list {
  overflow: hidden;
}
.drive-empty {
  padding: 60px 16px;
  text-align: center;
  color: #999;
}
.file-row {
  display: flex;
  align-items: center;
  gap: 12px;
  padding: 10px 14px;
  border-bottom: 1px solid #f1f2f4;
  cursor: default;
}
.file-row:last-child {
  border-bottom: none;
}
.file-row.dir,
.file-row.video {
  cursor: pointer;
}
.file-row.dir:hover,
.file-row.video:hover {
  background: #f7f9ff;
}
.file-row.batch-mode {
  cursor: pointer;
}
.file-row.picked {
  background: #eef4ff;
}
.row-check {
  flex: none;
  margin-right: -4px;
}
.row-more {
  padding: 4px 2px;
}
.drive-batchbar {
  flex: none;
  display: flex;
  align-items: center;
  gap: 10px;
  padding: 10px 16px;
  background: #fff;
  border-top: 1px solid var(--v2n-border, #e5e7eb);
}
.batch-count {
  font-size: 13px;
  color: #666;
  white-space: nowrap;
}
.batch-text {
  font-size: 12px;
  color: #2a6df4;
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}
.batch-spacer {
  flex: 1;
}
.file-ico {
  flex: none;
  color: #2a6df4;
  display: flex;
  align-items: center;
}
.file-row.dir .file-ico {
  color: #e6a23c;
}
.file-main {
  flex: 1;
  min-width: 0;
}
.file-name {
  font-size: 14px;
  color: #222;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.file-meta {
  font-size: 12px;
  color: #999;
  margin-top: 2px;
}
.file-actions {
  flex: none;
  display: flex;
  align-items: center;
  gap: 8px;
}
.file-actions .el-button + .el-button {
  margin-left: 0;
}
.row-link {
  color: #999;
  display: inline-flex;
  padding: 4px;
}
.row-link:hover {
  color: #2a6df4;
}
.player-wrap {
  background: #000;
  border-radius: 8px;
  overflow: hidden;
}
.drive-video {
  width: 100%;
  max-height: 70vh;
  display: block;
  background: #000;
}
.play-error {
  padding: 12px;
  display: flex;
  gap: 10px;
  align-items: center;
  background: #fff;
}
.web-link {
  color: #2a6df4;
  font-size: 13px;
  margin-right: 12px;
}
@media (max-width: 768px) {
  .drive-body {
    padding: 10px 8px 24px;
  }
  .drive-login {
    margin: 12px 4px;
    padding: 16px 12px;
  }
  .drive-topbar {
    padding: 0 8px;
  }
  .file-row {
    padding: 10px 8px;
    gap: 8px;
  }
  .file-actions .el-button {
    padding-left: 6px;
    padding-right: 6px;
    font-size: 12px;
  }
  .drive-batchbar {
    flex-wrap: wrap;
    gap: 6px;
    padding: 8px;
  }
  .batch-spacer {
    display: none;
  }
  .batch-text {
    width: 100%;
    order: 9;
  }
  .batch-count {
    font-size: 12px;
  }
  .crumb {
    max-width: 130px;
  }
}
</style>
