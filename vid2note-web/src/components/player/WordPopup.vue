<script setup lang="ts">
import { t as tr } from '@/i18n'
import { nextTick, onBeforeUnmount, onMounted, ref, computed, watch } from 'vue'
import { ElMessage } from 'element-plus'
import { Close, CopyDocument, Star, StarFilled } from '@element-plus/icons-vue'
import { deleteWord, listWords, lookupWord, saveWord, type DictResult } from '@/api/learn'
import { learnPrefs } from '@/stores/learnPrefs'
import { playDictVoice, stopDictVoice } from '@/utils/voice'
import { hasJapanese } from '@/utils/words'

/**
 * 查词悬浮窗（有道取词式排版）：点住当前句中的单词弹出，展示
 * 词头 / 英美音标（点击发声）/ 词性释义 / 网络释义 / 「更多释义」展开（词形变化+例句+网络短语，展开无内容时不显示按钮）。
 * 结果来自 设置 → 查词/翻译 所选来源（默认大模型 AI 词典）；taskId 传入时优先命中预生成词汇表。
 * 生词收藏：⭐ 一键加入「当前收词本」（生词本页可选哪本收词，默认初始的默认生词本；已收藏变实心，再点移除）。
 * 交互：头部（拖动/⭐收藏/📌固定/✕关闭）默认收起只显示查词结果（更聚焦）；查词结果卡为定位基准，
 * 鼠标移入悬浮窗时头部自卡片上缘向上平滑展开（卡片内容不动）；📌 固定后头部常驻不收起；
 * 拖动即自动固定：位移超过 3px 自动开启固定（拖过的位置换词不重置、点外部不关闭）；
 * 📌 可固定/取消固定——固定后点外部/移出不关闭、点其他单词在原位换词（拖动过的位置不重置）；
 * 未固定时鼠标离开弹窗（zone-leave，由 Player 统一计时，与触发词联动）自动关闭。
 * 定位：以触发词矩形（tokenRect，与 x/y 同一坐标空间）为参照智能翻转——词下方放不下（且上方更宽裕）弹到词上方，
 * 词右侧放不下（且左侧更宽裕）右缘对齐词右翻到左侧；上下左右贴边均如此；无 tokenRect 时退回点击点定位。
 * inline 模式（全屏视频面板内）：绝对定位（坐标相对最近定位父级），默认不 Teleport（全屏子树外 fixed 元素不可见）；
 * 给 teleportTo 时挂载到该元素内（如全屏 .video-pane 根节点），弹窗即可拖到面板任意位置（含视频区域上）。
 */
const props = withDefaults(
  defineProps<{
    word: string
    x: number
    y: number
    /** 当前句文本（大模型查词用于消歧与例句贴合） */
    context?: string
    /** 固定态由 Player 持有（词/弹窗两区域联动的关闭计时也归 Player） */
    pinned?: boolean
    /** 来源视频任务（生词收藏记录来源 + 命中预生成词汇表） */
    taskId?: number
    /** 面板内嵌模式：绝对定位（坐标相对最近定位父级），不 Teleport 到 body */
    inline?: boolean
    /** inline 模式的夹取边界元素（默认用 offsetParent） */
    bounds?: HTMLElement | null
    /** inline 模式的挂载目标：传入时 Teleport 进该元素（如全屏视频面板根节点），不传则禁用 Teleport */
    teleportTo?: HTMLElement | null
    /** 触发词矩形（与 x/y 同一坐标空间）：上下/左右翻转定位的参照，缺省退回点击点 */
    tokenRect?: { left: number; top: number; right: number; bottom: number } | null
    /** 任务语言（#38 日语试点）：ja 时展示「读音」并走日汉词典路由；拉丁词仍按英文处理 */
    lang?: string | null
  }>(),
  { pinned: false, inline: false, bounds: null, teleportTo: null, tokenRect: null, lang: null },
)
const emit = defineEmits<{
  (e: 'close'): void
  (e: 'update:pin', pinned: boolean): void
  (e: 'zone-enter'): void
  (e: 'zone-leave'): void
}>()

const loading = ref(false)
const error = ref('')
const result = ref<DictResult | null>(null)
const expanded = ref(false)
const popEl = ref<HTMLElement>()
const pos = ref({ left: props.x, top: props.y + 14 })

/** #38 日语：任务语言 ja 且查询词含日文（拉丁缩写仍走英文词典） */
const jaMode = computed(() => props.lang === 'ja' && hasJapanese(props.word))
/** 词典类型标签：日语展示「日汉词典/日汉互译」 */
const dictLabel = computed(() => {
  const p = result.value?.provider
  if (p === 'vocab') return tr('player.f82c71cc')
  if (jaMode.value) return p === 'llm' ? tr('player.c79fde06') : tr('player.a833d971')
  return p === 'llm' ? tr('player.a41aebc1') : tr('player.913fbbe1')
})

/* ---------- 生词收藏（加入「当前收词本」） ---------- */
const favId = ref<number | null>(null)
const favBusy = ref(false)

const PROVIDER_LABEL: Record<string, string> = {
  get dict() { return tr('player.3cd413c3') },
  get vocab() { return tr('player.27281eb8') },
  get llm() { return tr('player.b3304f4f') },
  get youdao() { return tr('player.fb77cdbc') },
  get baidu() { return tr('player.84839558') },
}

async function checkFaved() {
  favId.value = null
  if (!result.value) return
  try {
    const rows = await listWords(props.word, { current: true })
    const w = props.word.toLowerCase()
    const hit = rows.find(
      (r) => r.word.toLowerCase() === w || (r.lemma || '').toLowerCase() === w,
    )
    favId.value = hit?.id ?? null
  } catch {
    /* 收藏状态查询失败不影响查词 */
  }
}

/* ---------- 复制查词结果（头部 📋）：词头/原形/英美音标/释义/网络释义/来源 组装为纯文本 ---------- */
function buildResultText(): string {
  const r = result.value
  if (!r) return ''
  const lines: string[] = []
  lines.push(r.lemma ? tr('player.9bb5f60c', [r.word, r.lemma]) : r.word)
  const phon: string[] = []
  if (r.uk) phon.push(`${jaMode.value ? tr('player.f7d1e7e8') : tr('player.060e4eaf')} /${r.uk}/`)
  if (r.us) phon.push(tr('player.c0776496', [r.us]))
  if (phon.length) lines.push(phon.join('　'))
  for (const s of r.senses) lines.push(s.pos ? `${s.pos} ${s.def}` : s.def)
  for (const w of r.web) lines.push(tr('player.c3e1ac9a', [w.def || w.key, w.def && w.key ? `　${w.key}` : '']))
  if (r.source) lines.push(tr('player.01ae2d46', [r.source]))
  return lines.join('\n')
}

async function copyResult() {
  if (!result.value) return
  const text = buildResultText()
  try {
    if (navigator.clipboard?.writeText) {
      await navigator.clipboard.writeText(text)
    } else {
      // 非安全上下文（如局域网 HTTP 访问）回退 execCommand
      const ta = document.createElement('textarea')
      ta.value = text
      ta.style.position = 'fixed'
      ta.style.opacity = '0'
      document.body.appendChild(ta)
      ta.select()
      document.execCommand('copy')
      ta.remove()
    }
    ElMessage.success(tr('player.4c596291'))
  } catch {
    ElMessage.error(tr('player.a9aab1f9'))
  }
}

async function toggleFav() {
  if (favBusy.value) return
  favBusy.value = true
  try {
    if (favId.value != null) {
      await deleteWord(favId.value)
      favId.value = null
      ElMessage.success(tr('player.274a891e'))
    } else if (result.value) {
      const vo = await saveWord({
        word: result.value.word,
        lemma: result.value.lemma || undefined,
        uk: result.value.uk || undefined,
        us: result.value.us || undefined,
        definition: result.value.senses.map((s) => `${s.pos} ${s.def}`.trim()).join('\n') || undefined,
        taskId: props.taskId,
        source: result.value.source || PROVIDER_LABEL[result.value.provider],
      })
      favId.value = vo.id
      ElMessage.success(tr('player.d61a9d13'))
    }
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : tr('player.e63294c6'))
  } finally {
    favBusy.value = false
  }
}

let phonicRefreshTimer: number | undefined

async function fetchWord() {
  const w = props.word // 请求序号：LLM 词典查询可达数秒，慢的旧请求返回时词已换，过期结果一律丢弃
  loading.value = true
  error.value = ''
  result.value = null
  expanded.value = false
  favId.value = null
  window.clearTimeout(phonicRefreshTimer)
  try {
    const r = await lookupWord(props.word, props.context, props.taskId, props.lang)
    if (w !== props.word) return
    result.value = r
    void checkFaved()
    // 查词自动发音（学习模式设置）：uk=英音(type 1)，us=美音(type 2)，off=不发音；日语无 dictvoice 音源不发音
    if (!jaMode.value && learnPrefs.pronVoice !== 'off') {
      playVoice(learnPrefs.pronVoice === 'uk' ? 1 : 2)
    }
    // 词典命中但音标不全：后台正在 LLM 补齐写回词典库，8 秒后静默刷新一次（日语无英美音标概念，不刷新）
    if (!jaMode.value && result.value.provider === 'dict' && (!result.value.uk || !result.value.us)) {
      phonicRefreshTimer = window.setTimeout(async () => {
        if (!result.value || result.value.word !== props.word) return
        try {
          const fresh = await lookupWord(props.word, props.context, props.taskId, props.lang)
          if (fresh.provider === 'dict' && result.value && result.value.word === props.word) {
            result.value = fresh
          }
        } catch {
          /* 刷新失败保持现状 */
        }
      }, 8000)
    }
  } catch (e) {
    if (w === props.word) error.value = e instanceof Error ? e.message : tr('player.55c97b12')
  } finally {
    if (w === props.word) {
      loading.value = false
      await nextTick()
      // 固定态只夹取不重定位：换词（含内容变高）保持在用户拖动后的位置
      if (props.pinned) clamp()
      else place()
    }
  }
}

/** 弹窗与触发词 / 视口（或夹取边界）边缘的间距 */
const GAP = 10
const EDGE = 8

function boundsSize() {
  if (props.inline) {
    const b = props.bounds ?? ((popEl.value?.offsetParent as HTMLElement | null) ?? null)
    return { bw: b?.clientWidth ?? window.innerWidth, bh: b?.clientHeight ?? window.innerHeight }
  }
  return { bw: window.innerWidth, bh: window.innerHeight }
}

/**
 * 智能定位（以触发词矩形为参照，四边贴边翻转；基准 = 结果卡盒，头部向上展开不占布局）：
 * 纵向——词下方放得下（或下方空间 ≥ 上方）弹在词下方，否则翻到词上方（弹窗底缘对词顶缘留缝）；
 * 横向——词右侧放得下（或右侧空间 ≥ 左侧）左缘对齐词左，否则右缘对齐词右翻到词左侧；最后兜底夹取进边界。
 */
function place() {
  const el = popEl.value
  if (!el) return
  const w = el.offsetWidth
  const h = el.offsetHeight
  const { bw, bh } = boundsSize()
  const r = props.tokenRect ?? { left: props.x, top: props.y, right: props.x, bottom: props.y }
  const spaceBelow = bh - EDGE - r.bottom
  const spaceAbove = r.top - EDGE
  let top = spaceBelow >= h || spaceBelow >= spaceAbove ? r.bottom + GAP : r.top - GAP - h
  const spaceRight = bw - EDGE - r.left
  const spaceLeft = r.right
  let left = w <= spaceRight || spaceRight >= spaceLeft ? r.left : r.right - w
  left = Math.min(Math.max(left, EDGE), Math.max(EDGE, bw - EDGE - w))
  top = Math.min(Math.max(top, EDGE), Math.max(EDGE, bh - EDGE - h))
  pos.value = { left, top }
}

/** 纯夹取（拖动落点 / 展开更多释义后），不改变与触发词的相对锚定 */
function clamp() {
  const el = popEl.value
  if (!el) return
  const w = el.offsetWidth
  const h = el.offsetHeight
  const { bw, bh } = boundsSize()
  let left = pos.value.left
  let top = pos.value.top
  left = Math.min(Math.max(left, EDGE), Math.max(EDGE, bw - EDGE - w))
  top = Math.min(Math.max(top, EDGE), Math.max(EDGE, bh - EDGE - h))
  pos.value = { left, top }
}

/* ---------- 拖动（标题栏） ---------- */
const dragging = ref(false)

function startDrag(e: PointerEvent) {
  if (e.target instanceof Element && e.target.closest('button')) return // 按钮点击不拖动
  const el = popEl.value
  if (!el) return
  dragging.value = true
  let autoPinned = false // 拖动即固定：本次拖动已发出 update:pin（落点在外也不关闭）
  try {
    ;(e.currentTarget as HTMLElement).setPointerCapture(e.pointerId)
  } catch {
    /* 合成事件无有效 pointerId，忽略 */
  }
  const startX = e.clientX - pos.value.left
  const startY = e.clientY - pos.value.top
  const px0 = e.clientX
  const py0 = e.clientY
  const move = (ev: PointerEvent) => {
    pos.value = { left: ev.clientX - startX, top: ev.clientY - startY }
    // 拖动即固定：位移超过 3px 自动开启固定（拖过的位置换词不重置、点外部不关闭），头部点按不动不触发
    if (!autoPinned && !props.pinned && (Math.abs(ev.clientX - px0) > 3 || Math.abs(ev.clientY - py0) > 3)) {
      autoPinned = true
      emit('update:pin', true)
    }
  }
  const up = (ev: PointerEvent) => {
    window.removeEventListener('pointermove', move)
    window.removeEventListener('pointerup', up)
    window.removeEventListener('pointercancel', up)
    dragging.value = false
    // 拖完落点在弹窗外且未固定（含本次位移未达阈值的点按）：视为离开，自动关闭
    const r = el.getBoundingClientRect()
    const inside = ev.clientX >= r.left && ev.clientX <= r.right && ev.clientY >= r.top && ev.clientY <= r.bottom
    if (!props.pinned && !autoPinned && !inside) emit('close')
    else clamp()
  }
  window.addEventListener('pointermove', move)
  window.addEventListener('pointerup', up)
  window.addEventListener('pointercancel', up)
}

function togglePin() {
  emit('update:pin', !props.pinned)
}

/* ---------- 未固定：鼠标离开弹窗自动关闭（与触发词联动，计时归 Player） ---------- */

/* 音标发声：有道公开 dictvoice 音源（type=1 英 / 2 美）——#12③ 抽共享工具，与词汇表展开面板共用 */
function playVoice(type: 1 | 2) {
  playDictVoice(props.word, type)
}

function onDocMousedown(e: MouseEvent) {
  if (props.pinned) return // 固定后点外部不关闭
  const t = e.target
  if (!(t instanceof Element) || !popEl.value) return
  if (popEl.value.contains(t)) return
  // 点在词上交给 Player 的查词逻辑处理（同词=收起、异词=换词），不在这里提前关
  if (t.closest('.w-token')) return
  emit('close')
}
function onKeydown(e: KeyboardEvent) {
  if (e.key === 'Escape') emit('close')
}

onMounted(() => {
  document.addEventListener('mousedown', onDocMousedown, true)
  window.addEventListener('keydown', onKeydown)
  fetchWord()
  nextTick(place)
})
onBeforeUnmount(() => {
  document.removeEventListener('mousedown', onDocMousedown, true)
  window.removeEventListener('keydown', onKeydown)
  window.clearTimeout(phonicRefreshTimer)
  stopDictVoice()
})

/* 换词：未固定 → 跟随新触发词位置（含翻转）弹出；已固定 → 原位刷新内容 */
watch(
  () => props.word,
  () => {
    if (!props.pinned) nextTick(place)
    fetchWord()
  },
)

/* 展开/收起「更多释义」后高度变化：纯夹取防底部越界，不打断与触发词的锚定 */
watch(expanded, () => nextTick(clamp))
</script>

<template>
  <Teleport :to="inline && teleportTo ? teleportTo : 'body'" :disabled="inline && !teleportTo">
    <div
      ref="popEl"
      class="word-pop"
      :class="{ 'word-pop--inline': inline, 'word-pop--pinned': pinned }"
      :style="{ left: pos.left + 'px', top: pos.top + 'px' }"
      @mouseenter="emit('zone-enter')"
      @mouseleave="!dragging && emit('zone-leave')"
    >
      <!-- 头部默认收起，悬停（或固定）时自结果卡上缘向上平滑展开；结果卡为定位基准，内容不随头部挤动 -->
      <div class="wp-head-wrap">
        <div class="wp-head-clip">
          <div class="wp-head" @pointerdown="startDrag">
            <span class="wp-brand">{{ result ? PROVIDER_LABEL[result.provider] : $t('player.1671bf9e') }}</span>
            <span class="wp-dict">{{ dictLabel }}</span>
            <span style="flex: 1" />
            <button
              class="wp-icon"
              :title="$t('player.03fdc05e')"
              :disabled="!result"
              @pointerdown.stop
              @click.stop="copyResult"
            >
              <el-icon :size="15"><CopyDocument /></el-icon>
            </button>
            <button
              class="wp-icon"
              :class="{ pinned }"
              :title="pinned ? $t('player.246aded5') : $t('player.da19c836')"
              @pointerdown.stop
              @click.stop="togglePin"
            >
              <svg class="pin-svg" viewBox="0 0 24 24" width="15" height="15" fill="currentColor" aria-hidden="true">
                <path d="M16 9V4h1c.55 0 1-.45 1-1s-.45-1-1-1H7c-.55 0-1 .45-1 1s.45 1 1 1h1v5c0 1.66-1.34 3-3 3v2h5.97v7l1 1 1-1v-7H19v-2c-1.66 0-3-1.34-3-3z" />
              </svg>
            </button>
            <button class="wp-icon" :title="$t('player.88664e28')" @pointerdown.stop @click.stop="emit('close')">
              <el-icon :size="15"><Close /></el-icon>
            </button>
          </div>
        </div>
      </div>

      <div class="wp-card">
        <div v-if="loading" class="wp-body wp-loading">
          <div class="wp-word">{{ word }}</div>
          <div class="wp-skeleton">{{ $t('player.4fdb79a8') }}</div>
        </div>

        <div v-else-if="error" class="wp-body">
          <div class="wp-word">{{ word }}</div>
          <div class="wp-error">{{ error }}</div>
        </div>

        <div v-else-if="result" class="wp-body">
          <div class="wp-word">
            {{ result.word }}
            <span v-if="result.lemma" class="wp-lemma">{{ $t('player.406bc23b') }} {{ result.lemma }}{{ $t('common.punct.rparen') }}</span>
          </div>
          <!-- 发音行：英语按「英/美 + 音标 + 发音」整组换行；日语只显示假名读音（无 dictvoice 音源）；
               ⭐ 生词收藏在读音之后 -->
          <div class="wp-phon">
            <template v-if="jaMode">
              <span v-if="result.uk" class="wp-phon-item wp-phon-read">
                <span class="wp-phon-tag">{{ $t('player.f7d1e7e8') }}</span>{{ result.uk }}
              </span>
            </template>
            <template v-else>
              <button v-if="result.uk" class="wp-phon-item" :title="$t('player.f0307458')" @click.stop="playVoice(1)">
                <span class="wp-phon-tag">{{ $t('player.060e4eaf') }}</span>/{{ result.uk }}/<span class="wp-horn">🔊</span>
              </button>
              <button v-if="result.us" class="wp-phon-item" :title="$t('player.7a7ac5d5')" @click.stop="playVoice(2)">
                <span class="wp-phon-tag">{{ $t('player.12e51148') }}</span>/{{ result.us }}/<span class="wp-horn">🔊</span>
              </button>
            </template>
            <button
              class="wp-icon wp-fav"
              :class="{ faved: favId != null }"
              :title="favId != null ? $t('player.dd93173e') : $t('player.a479f392')"
              :disabled="favBusy"
              @pointerdown.stop
              @click.stop="toggleFav"
            >
              <el-icon :size="15"><StarFilled v-if="favId != null" /><Star v-else /></el-icon>
            </button>
          </div>

          <div v-for="(s, i) in result.senses" :key="i" class="wp-sense">
            <b v-if="s.pos" class="wp-pos">{{ s.pos }}</b>
            <span>{{ s.def }}</span>
          </div>

          <template v-if="result.web.length">
            <div v-for="(w, i) in expanded ? result.web : result.web.slice(0, 1)" :key="'w' + i" class="wp-web">
              <span class="wp-web-tag">{{ $t('player.076282d6') }}</span>{{ w.def || w.key }}<template v-if="w.def && w.key">　{{ w.key }}</template>
            </div>
          </template>

          <template v-if="expanded">
            <div v-if="result.forms?.length" class="wp-forms">
              <span v-for="(f, i) in result.forms" :key="'f' + i" class="wp-form">
                <i class="wp-form-label">{{ f.label }}</i>{{ f.word }}
              </span>
            </div>
            <div v-if="result.example?.en" class="wp-example">
              <div class="wp-ex-en">{{ result.example.en }}</div>
              <div class="wp-ex-zh">{{ result.example.zh }}</div>
            </div>
          </template>

          <!-- 仅在展开确有内容（词形变化/更多网络释义/例句）时显示，避免"更多释义"展开为空 -->
          <button
            v-if="(result.forms?.length ?? 0) > 0 || result.example?.en || result.web.length > 1"
            class="wp-more"
            @click.stop="expanded = !expanded"
          >
            {{ expanded ? $t('player.8e1526f0') : $t('player.02e9692b') }}
          </button>

          <!-- 释义来源（右下角）：词典名 / 模型名 -->
          <div v-if="result.source" class="wp-src">{{ $t('player.b391106e') }}{{ result.source }}</div>
        </div>
      </div>
    </div>
  </Teleport>
</template>

<style scoped>
/* 根元素只做定位基准：头部向上展开为绝对定位不占布局，查词结果卡（wp-card）尺寸/位置稳定不动 */
.word-pop {
  position: fixed;
  z-index: 4000;
  width: 340px;
  max-width: calc(100vw - 16px);
  color: var(--v2n-text, #303133);
}
/* 查词结果展示体（卡片）：弹窗定位/夹取/翻转均以它为基准 */
.wp-card {
  display: flex;
  flex-direction: column;
  max-height: min(60vh, 460px);
  background: var(--v2n-panel, #fff);
  border: 1px solid var(--v2n-border, #e4e7ed);
  border-radius: 10px;
  box-shadow: 0 12px 40px rgba(0, 0, 0, 0.22);
  overflow: hidden;
  transition: border-radius 0.16s ease;
}
/* 头部展开时卡片顶角同步改直角，与头部条直边下缘拼成整体圆角轮廓（避免接缝两端缺口） */
.word-pop:hover .wp-card,
.word-pop--pinned .wp-card {
  border-top-left-radius: 0;
  border-top-right-radius: 0;
}
/* 头部：默认收起，悬停（或固定）时自卡片上缘向上平滑展开（grid 0fr→1fr，卡片内容不挤动） */
.wp-head-wrap {
  position: absolute;
  bottom: 100%;
  left: 0;
  right: 0;
  display: grid;
  grid-template-rows: 0fr;
  transition: grid-template-rows 0.16s ease;
}
.word-pop:hover .wp-head-wrap,
.word-pop--pinned .wp-head-wrap {
  grid-template-rows: 1fr;
}
/* 触屏没有 hover：头部（拖动/复制/固定/关闭）常显，否则所有头部功能不可发现（点外部关闭仍在） */
@media (hover: none), (pointer: coarse) {
  .wp-head-wrap {
    grid-template-rows: 1fr;
  }
  .wp-card {
    border-top-left-radius: 0;
    border-top-right-radius: 0;
  }
}
.wp-head-clip {
  min-height: 0;
  overflow: hidden;
}
.wp-head {
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 6px 12px;
  background: var(--v2n-panel, #fff);
  border: 1px solid var(--v2n-border, #e4e7ed);
  border-bottom: none;
  border-radius: 10px 10px 0 0;
  cursor: move;
  user-select: none;
  touch-action: none;
}
.wp-brand {
  font-weight: 700;
  font-size: 13.5px;
  color: var(--v2n-accent, #3b82f6);
}
.wp-dict {
  font-size: 12px;
  color: var(--v2n-text-dim, #909399);
}
.wp-icon {
  width: 24px;
  height: 24px;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  border: none;
  background: none;
  color: var(--v2n-text-dim, #909399);
  font-size: 14px;
  cursor: pointer;
  padding: 0;
  border-radius: 6px;
  transition: background 0.12s, color 0.12s;
}
.wp-icon .el-icon,
.pin-svg {
  display: block;
  transition: transform 0.18s ease;
}
.wp-icon:hover {
  color: var(--v2n-text, #303133);
  background: var(--v2n-panel-2, #f5f7fa);
}
.wp-icon.pinned {
  color: var(--v2n-accent, #3b82f6);
  background: rgba(59, 130, 246, 0.12);
}
.wp-icon.pinned:hover {
  color: var(--v2n-accent, #3b82f6);
  background: rgba(59, 130, 246, 0.2);
}
/* 生词收藏：已收藏金色实心 */
.wp-icon.wp-fav.faved {
  color: #f59e0b;
  background: rgba(245, 158, 11, 0.12);
}
.wp-icon.wp-fav.faved:hover {
  color: #f59e0b;
  background: rgba(245, 158, 11, 0.2);
}
/* 面板内嵌模式：绝对定位（父级为定位容器），窄屏适配 */
.word-pop--inline {
  position: absolute;
  z-index: 80;
  width: 300px;
}
/* 已固定：图钉转正（默认斜置 45°，与"钉住"语义对应） */
.wp-icon.pinned .pin-svg {
  transform: rotate(45deg);
}
.wp-body {
  min-height: 0;
  padding: 10px 14px 9px;
  overflow-y: auto;
}
.wp-word {
  font-size: 22px;
  font-weight: 700;
  line-height: 1.3;
  color: var(--v2n-heading, #1f2329);
  word-break: break-word;
}
.wp-lemma {
  font-size: 12px;
  font-weight: 400;
  color: var(--v2n-text-dim, #909399);
}
.wp-phon {
  display: flex;
  flex-wrap: wrap; /* 一行放不下：按「英/美 + 音标 + 发音」整组换行 */
  align-items: center;
  gap: 4px 14px;
  margin: 6px 0 2px;
}
.wp-phon-item {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  border: none;
  background: none;
  padding: 0;
  font-size: 13px;
  color: var(--v2n-text, #303133);
  cursor: pointer;
  font-family: inherit;
  white-space: nowrap; /* 单个音标项不在 IPA 中间折断 */
}
.wp-phon-item:hover .wp-horn {
  transform: scale(1.15);
}
/* 日语读音：纯文本，不可点（无 dictvoice 音源） */
.wp-phon-read {
  cursor: default;
}
.wp-phon-tag {
  color: var(--v2n-text-dim, #909399);
}
.wp-horn {
  font-size: 12px;
  transition: transform 0.12s;
}
.wp-sense {
  margin-top: 7px;
  font-size: 13px;
  line-height: 1.6;
}
.wp-pos {
  color: var(--v2n-heading, #1f2329);
  margin-right: 4px;
}
.wp-web {
  margin-top: 7px;
  font-size: 12.5px;
  line-height: 1.6;
  color: var(--v2n-text, #303133);
}
.wp-web-tag {
  color: var(--v2n-text-dim, #909399);
  margin-right: 6px;
}
.wp-example {
  margin-top: 10px;
  padding: 8px 10px;
  background: var(--v2n-panel-2, #f5f7fa);
  border-radius: 8px;
  font-size: 12.5px;
  line-height: 1.6;
}
/* 词形变化：标签 + 词，流式排布 */
.wp-forms {
  margin-top: 8px;
  display: flex;
  flex-wrap: wrap;
  gap: 5px 12px;
}
.wp-form {
  font-size: 12.5px;
  line-height: 1.6;
  color: var(--v2n-text, #303133);
  white-space: nowrap;
}
.wp-form-label {
  font-style: normal;
  color: var(--v2n-text-dim, #909399);
  margin-right: 5px;
  font-size: 12px;
}
.wp-ex-en {
  color: var(--v2n-text, #303133);
}
.wp-ex-zh {
  color: var(--v2n-text-dim, #909399);
  margin-top: 2px;
}
.wp-more {
  margin-top: 10px;
  border: none;
  background: none;
  color: var(--v2n-text-dim, #909399);
  font-size: 12.5px;
  cursor: pointer;
  padding: 0;
  font-family: inherit;
}
.wp-more:hover {
  color: var(--v2n-accent, #3b82f6);
}
.wp-loading {
  color: var(--v2n-text-dim, #909399);
  font-size: 13px;
}
.wp-src {
  margin-top: 8px;
  text-align: right;
  font-size: 11px;
  color: var(--v2n-text-dim, #909399);
}
.wp-error {
  margin-top: 10px;
  font-size: 12.5px;
  line-height: 1.6;
  color: var(--el-color-danger, #f56c6c);
}
</style>
