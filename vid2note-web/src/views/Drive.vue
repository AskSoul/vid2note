<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, reactive, ref } from 'vue'; import { t as tr } from '@/i18n'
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
    ElMessage.error(e instanceof Error ? e.message : tr('drive.96494749'))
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
    const msg = e instanceof Error ? e.message : tr('drive.0c02ccb7')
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
  if (!f.taskId) return tr('drive.752ed6aa')
  if (f.taskStatus === 'DONE') return tr('drive.f0c06fab')
  if (f.taskStatus === 'FAILED') return tr('drive.8cba8cdf')
  return tr('drive.9bc74b7c')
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
    await ElMessageBox.confirm(tr('drive.b119c141', [f.name]), tr('drive.0909e541'), {
      type: 'warning',
    })
  } catch {
    return
  }
  try {
    await deleteTask(f.taskId)
    ElMessage.success(tr('drive.c96c1001'))
    await silentRefresh()
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : tr('drive.71b1790d'))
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
    ElMessage.info(skipped ? tr('drive.ab3f9599', [skipped]) : tr('drive.4cada3a3'))
    return
  }
  const total = targets.reduce((s, f) => s + (f.size || 0), 0)
  if (targets.length > 10 || total > 2 * 1024 * 1024 * 1024) {
    try {
      await ElMessageBox.confirm(
        tr('drive.e445b534', [targets.length, fmtSize(total)]),
        tr('drive.25225155'),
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
      batchText.value = tr('drive.315631b0', [Math.min(idx + 1, targets.length), targets.length])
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
    if (fail === 0) ElMessage.success(tr('drive.1b651d1e', [ok, skipped ? tr('drive.d24d2720', [skipped]) : '']))
    else ElMessage.warning(tr('drive.ffe000d3', [ok, fail, skipped ? tr('drive.37fbebad', [skipped]) : '']))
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
    ElMessage.info(tr('drive.31967a90'))
    return
  }
  try {
    await ElMessageBox.confirm(tr('drive.55834ba8', [targets.length]), tr('drive.f0aeecce'), {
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
    if (fail === 0) ElMessage.success(tr('drive.f8e1c11d', [ok]))
    else ElMessage.warning(tr('drive.0260e612', [ok, fail]))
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
      items.push({ key: 'processing', label: tr('drive.09a0ed5e', [f.taskProgress ?? 0]), disabled: true, action: () => {} })
    } else if (f.taskStatus === 'DONE') {
      items.push({ key: 'open', label: tr('drive.607a3046'), action: () => openTask(f) })
    } else {
      items.push({
        key: 'gen',
        label: f.taskStatus === 'FAILED' ? tr('drive.ef3f4652') : tr('drive.ad62399a'),
        action: () => createNote(f),
      })
    }
    if (f.taskId) items.push({ key: 'del', label: tr('drive.0909e541'), danger: true, action: () => deleteNote(f) })
    items.push({ key: 'batch', label: tr('drive.cc2f5aab'), divider: true, action: () => enterBatch() })
    items.push({
      key: 'web',
      label: tr('drive.c511adb4'),
      action: () => {
        window.open(baiduPanWebUrl(f.path, true), '_blank', 'noopener')
      },
    })
  } else if (f.isDir) {
    items.push({ key: 'openDir', label: tr('drive.c18467c0'), action: () => openDir(f.path) })
  }
  return items
})

const blankMenuItems = computed<ContextMenuItem[]>(() => {
  const items: ContextMenuItem[] = [
    {
      key: 'summary',
      label: summary.on ? tr('drive.539b0813') : tr('drive.9a9f9bd7'),
      checked: summary.on,
      disabled: summary.loading,
      action: () => toggleSummary(),
    },
  ]
  if (st.value?.connected && st.value.valid !== false) {
    items.push({ key: 'refresh', label: tr('drive.a0b08493'), divider: true, action: () => reload() })
    items.push({
      key: 'batch',
      label: batchMode.value ? tr('drive.d5409566') : tr('drive.cc2f5aab'),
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
  qrMsg.value = tr('drive.4a065dc6')
  try {
    qr.value = await driveStartQr()
    qrStatus.value = 'waiting'
    qrMsg.value = tr('drive.1617fab1')
    startPolling()
    schedulePoll(0)
  } catch (e) {
    qrStatus.value = 'error'
    qrMsg.value = e instanceof Error ? e.message : tr('drive.79881dc6')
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
      qrMsg.value = tr('drive.dd014645')
      st.value = { connected: true, valid: true, message: null }
      await loadStatus()
      return
    }
    if (r.status === 'expired' || r.status === 'error') {
      stopPoll()
      qrStatus.value = r.status
      qrMsg.value = r.message || (r.status === 'expired' ? tr('drive.a61cb790') : tr('drive.1508df10'))
      return
    }
    qrStatus.value = r.status === 'scanned' ? 'scanned' : 'waiting'
    qrMsg.value = r.message || (r.status === 'scanned' ? tr('drive.35601217') : tr('drive.b781381e'))
    schedulePoll(400)
  } catch (e) {
    qrStatus.value = 'error'
    qrMsg.value = e instanceof Error ? e.message : tr('drive.925f951e')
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
    ElMessage.warning(tr('drive.810c7750'))
    return
  }
  savingCookie.value = true
  try {
    st.value = await driveImportCookie(text)
    cookieText.value = ''
    ElMessage.success(tr('drive.809c955b'))
    await loadStatus()
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : tr('drive.1533325d'))
  } finally {
    savingCookie.value = false
  }
}

async function doLogout() {
  try {
    await ElMessageBox.confirm(tr('drive.16bb9054'), tr('drive.b4df8473'), {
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
    ElMessage.success(tr('drive.9578f20d'))
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : tr('drive.9ea3559d'))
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
    ElMessage.success(tr('drive.8b6ea988', [id]))
    await silentRefresh()
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : tr('drive.520495fc'))
  } finally {
    creatingNotes.delete(f.path)
  }
}

function onVideoError() {
  if (!playing.value) return
  playError.value = tr('drive.377fcf7a')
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
      <el-button text :icon="ArrowLeft" @click="router.push('/workbench')">{{ $t('drive.97b0f96c') }}</el-button>
      <span class="drive-title">{{ $t('drive.b8dd9d49') }}</span>
      <div class="drive-actions">
        <template v-if="st?.connected">
          <el-button :icon="Refresh" :loading="listLoading" @click="reload">{{ $t('drive.a0b08493') }}</el-button>
          <el-button text type="danger" @click="doLogout">{{ $t('drive.598d4b5a') }}</el-button>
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
            :title="st.message || $t('drive.c7e78be2')"
          />
          <div class="login-tabs">
            <button :class="{ on: loginMode === 'qr' }" @click="switchMode('qr')">{{ $t('drive.18fa35a4') }}</button>
            <button :class="{ on: loginMode === 'cookie' }" @click="switchMode('cookie')">{{ $t('drive.db8d15b2') }}</button>
          </div>

          <template v-if="loginMode === 'qr'">
            <div class="qr-box">
              <img v-if="qr?.imageDataUrl" :src="qr.imageDataUrl" class="qr-img" :alt="$t('drive.c9bb61f4')" />
              <div v-else class="qr-empty">{{ $t('drive.4a065dc6') }}</div>
              <div class="qr-status" :class="qrTone">{{ qrMsg || $t('drive.1617fab1') }}</div>
              <el-button
                v-if="!qr || qrStatus === 'expired' || qrStatus === 'error'"
                type="primary"
                @click="startQr"
              >{{ $t('drive.869aceb2') }}</el-button>
            </div>
            <p class="login-tip">
              {{ $t('drive.b514d987') }} <b>{{ $t('drive.49344037') }}</b> {{ $t('drive.1faa559d') }}<br />
              {{ $t('drive.7b10b716') }}
            </p>
          </template>

          <template v-else>
            <p class="login-tip">
              {{ $t('drive.3755e9e5') }} <a href="https://pan.baidu.com/" target="_blank" rel="noopener">pan.baidu.com</a> {{ $t('drive.7ed7aa45') }} <code>Cookie</code> {{ $t('drive.f1265d4d') }}
              <code>BDUSS</code>{{ $t('common.punct.rparenPeriod') }}
            </p>
            <el-input
              v-model="cookieText"
              type="textarea"
              :rows="5"
              placeholder="BDUSS=…; STOKEN=…; PTOKEN=…"
            />
            <div class="login-submit">
              <el-button type="primary" :loading="savingCookie" @click="saveCookie">{{ $t('drive.593166c1') }}</el-button>
            </div>
          </template>
        </div>

        <template v-else>
          <div class="drive-toolbar panel">
            <div class="breadcrumb">
              <button class="crumb" @click="openDir('/')">{{ $t('drive.aa99b955') }}</button>
              <template v-for="(seg, i) in crumbs" :key="i">
                <span class="crumb-sep">/</span>
                <button class="crumb" @click="openDir(pathAt(i))">{{ seg }}</button>
              </template>
            </div>
            <label class="only-video">
              <el-switch v-model="onlyVideo" size="small" @change="onOnlyVideoChange" />
              {{ $t('drive.ce5eab38') }}
            </label>
          </div>

          <div v-if="error" class="drive-error">
            <el-alert :title="error" type="error" :closable="false" />
          </div>
          <div v-else class="drive-list panel" v-loading="listLoading">
            <div v-if="!entries.length" class="drive-empty">
              {{ onlyVideo ? $t('drive.b08dc7ca') : $t('drive.b890a792') }}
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
                  <span v-if="f.isDir">{{ $t('drive.b7519af2') }}</span>
                  <span v-else-if="f.isVideo">{{ $t('drive.5fbce600') }} {{ fmtSize(f.size) }}<template v-if="f.mtime"> · {{ fmtTime(f.mtime) }}</template></span>
                  <span v-else>{{ $t('drive.ce6a0b5f') }} {{ fmtSize(f.size) }}<template v-if="f.mtime"> · {{ fmtTime(f.mtime) }}</template></span>
                </div>
              </div>
              <div class="file-actions" @click.stop>
                <a
                  v-if="f.isVideo"
                  class="row-link"
                  :href="baiduPanWebUrl(f.path, f.isVideo)"
                  target="_blank"
                  rel="noopener"
                  :title="$t('drive.c511adb4')"
                ><el-icon><Link /></el-icon></a>
                <el-button v-if="f.isVideo" size="small" type="primary" plain @click="playFile(f)">{{ $t('drive.76e8fe2b') }}</el-button>
                <el-button
                  v-if="f.isVideo"
                  size="small"
                  :type="taskButtonType(f)"
                  plain
                  :loading="isTaskActive(f) || creatingNotes.has(f.path)"
                  :disabled="isTaskActive(f)"
                  :title="f.taskStatus === 'DONE' ? $t('drive.01092ec7') : $t('drive.815cfb6d')"
                  @click="onTaskButton(f)"
                >{{ taskLabel(f) }}</el-button>
                <el-button
                  v-if="f.isVideo"
                  size="small"
                  text
                  class="row-more"
                  :title="$t('drive.98730c56')"
                  @click="openRowMenuByButton($event, f)"
                ><el-icon><MoreFilled /></el-icon></el-button>
              </div>
            </div>
          </div>
        </template>
      </div>
    </div>

    <div v-if="batchMode" class="drive-batchbar">
      <el-checkbox :model-value="allVideosSelected" @change="toggleAll">{{ $t('drive.53c70be7') }}</el-checkbox>
      <span class="batch-count">{{ $t('drive.d8073f4d') }} {{ selected.size }} {{ $t('drive.7a3abbd4') }} {{ videoEntries.length }}</span>
      <span v-if="batchText" class="batch-text">{{ batchText }}</span>
      <span class="batch-spacer" />
      <el-button size="small" type="success" plain :loading="batchRunning" @click="batchGenerate">{{ $t('drive.fc16810b') }}</el-button>
      <el-button size="small" type="danger" plain :loading="batchRunning" @click="batchDelete">{{ $t('drive.f0aeecce') }}</el-button>
      <el-button size="small" @click="exitBatch">{{ $t('drive.58fbca6e') }}</el-button>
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
      :title="playing?.name || $t('drive.76e8fe2b')"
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
          <el-button size="small" @click="retryPlay">{{ $t('drive.8cba8cdf') }}</el-button>
        </div>
      </div>
      <template #footer>
        <a v-if="playing" class="web-link" :href="baiduPanWebUrl(playing.path, true)" target="_blank" rel="noopener">
          {{ $t('drive.c511adb4') }}
        </a>
        <el-button @click="playerVisible = false">{{ $t('drive.f46646e4') }}</el-button>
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
  background: var(--v2n-panel);
  border-bottom: 1px solid var(--v2n-border, #e5e7eb);
}
.drive-title {
  font-weight: 600;
  font-size: 16px;
  color: var(--v2n-heading);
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
  background: var(--v2n-panel);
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
  background: var(--v2n-panel);
  border-radius: 8px;
  padding: 8px 16px;
  cursor: pointer;
  color: var(--v2n-text, #222);
}
.login-tabs button.on {
  background: var(--v2n-accent);
  border-color: var(--v2n-accent);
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
  border: 1px solid var(--v2n-border, #e5e7eb);
  border-radius: 10px;
  background: #fff; /* 二维码必须白底（深色主题下也不能变暗） */
}
.qr-empty {
  width: 220px;
  height: 220px;
  display: flex;
  align-items: center;
  justify-content: center;
  color: var(--v2n-text-dim);
  border: 1px dashed var(--v2n-border, #e5e7eb);
  border-radius: 10px;
}
.qr-status {
  font-size: 14px;
  color: var(--v2n-text-dim);
  min-height: 20px;
}
.qr-status.ok {
  color: var(--el-color-success, #157a35);
}
.qr-status.warn {
  color: var(--el-color-danger, #c0392b);
}
.login-tip {
  font-size: 13px;
  line-height: 1.8;
  color: var(--v2n-text-dim);
  margin: 14px 0 0;
}
.login-tip code {
  background: var(--v2n-panel-2);
  color: var(--v2n-text);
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
  color: var(--v2n-accent);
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
  color: var(--v2n-text-dim);
  opacity: 0.6;
}
.only-video {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  font-size: 13px;
  color: var(--v2n-text-dim);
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
  color: var(--v2n-text-dim);
}
.file-row {
  display: flex;
  align-items: center;
  gap: 12px;
  padding: 10px 14px;
  border-bottom: 1px solid color-mix(in srgb, var(--v2n-border, #e5e7eb) 65%, transparent);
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
  background: var(--v2n-panel-2);
}
.file-row.batch-mode {
  cursor: pointer;
}
.file-row.picked,
.file-row.dir.picked,
.file-row.video.picked {
  background: color-mix(in srgb, var(--v2n-accent) 14%, transparent);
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
  background: var(--v2n-panel);
  border-top: 1px solid var(--v2n-border, #e5e7eb);
}
.batch-count {
  font-size: 13px;
  color: var(--v2n-text-dim);
  white-space: nowrap;
}
.batch-text {
  font-size: 12px;
  color: var(--v2n-accent);
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}
.batch-spacer {
  flex: 1;
}
.file-ico {
  flex: none;
  color: var(--v2n-accent);
  display: flex;
  align-items: center;
}
.file-row.dir .file-ico {
  color: var(--el-color-warning, #e6a23c);
}
.file-main {
  flex: 1;
  min-width: 0;
}
.file-name {
  font-size: 14px;
  color: var(--v2n-text);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.file-meta {
  font-size: 12px;
  color: var(--v2n-text-dim);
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
  color: var(--v2n-text-dim);
  display: inline-flex;
  padding: 4px;
}
.row-link:hover {
  color: var(--v2n-accent);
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
  background: var(--v2n-panel);
}
.web-link {
  color: var(--v2n-accent);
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
