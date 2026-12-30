<script setup lang="ts">
import { t as tr } from '@/i18n'
import { computed, onMounted, ref, watch } from 'vue'
import { ElMessage } from 'element-plus'
import { Star, StarFilled } from '@element-plus/icons-vue'
import type { VocabWord } from '@/api/types'
import { deleteWord, listWords, saveWord } from '@/api/learn'
import type { Sentence } from '@/utils/transcript'
import { shortTime } from '@/utils/format'
import { learnPrefs } from '@/stores/learnPrefs'
import { playDictVoice } from '@/utils/voice'
import { hasJapanese } from '@/utils/words'

/**
 * 视频词汇视图：预生成词汇按首字母 A-Z 分组，行内显示 词头 + 出现次数 + 首条释义；
 * 点击展开完整释义（音标）与包含该词的字幕句（可点击跳转/进笔记）。搜索框按字母精确匹配词头/原形。
 * #12（2026-11-17）：行内+展开面板双位 ⭐ 收藏（toggle 语义照搬 WordPopup：当前收词本查重/实心/再点移除，
 * 进视图批量拉收词本按词头/原形预标实心；source=「词汇表」）+ 展开面板发音行（英/美+音标+发音，有道 dictvoice
 * 共享工具）+ 「词汇表展开自动发音」开关（默认关，仅展开时读一次，口音跟随查词自动发音 uk/us，off 按美音兜底）。
 */
const props = withDefaults(
  defineProps<{
    words: VocabWord[]
    /** 字幕句（提供后可展示包含该词的例句并点击跳转） */
    sentences?: Sentence[]
    /** 深色主题（全屏视频面板内） */
    dark?: boolean
    /** 来源视频任务（生词收藏记录来源） */
    taskId?: number
  }>(),
  { sentences: () => [], dark: false, taskId: undefined },
)
const emit = defineEmits<{
  (e: 'sent', sentIdx: number): void
}>()

const query = ref('')
const openWord = ref('')

/** #38 日语词汇表：按词条文字判断（后端 vocab.json 的 word 为词典形，可能纯汉字/假名） */
const jaMode = computed(() => props.words.some((w) => hasJapanese(w.word) || hasJapanese(w.uk)))

/** 搜索：英文按字母数字归一匹配；日语按汉字/假名/读音原样子串匹配 */
const filtered = computed(() => {
  if (jaMode.value) {
    const q = query.value.trim()
    if (!q) return props.words
    return props.words.filter((w) => w.word.includes(q) || (w.lemma || '').includes(q) || (w.uk || '').includes(q))
  }
  const q = query.value.trim().toLowerCase().replace(/[^a-z0-9]/g, '')
  if (!q) return props.words
  return props.words.filter(
    (w) => w.word.toLowerCase().replace(/[^a-z0-9]/g, '').includes(q) || (w.lemma || '').toLowerCase().includes(q),
  )
})

/** 五十音行（#38 日语）：按读音首字分组；无读音时回落到词形首字（汉字词进「漢字」组） */
const KANA_ROWS: { letter: string; chars: string }[] = [
  { letter: 'あ', chars: 'あいうえおぁぃぅぇぉ' },
  { letter: 'か', chars: 'かきくけこがぎぐげご' },
  { letter: 'さ', chars: 'さしすせそざじずぜぞ' },
  { letter: 'た', chars: 'たちつてとだぢづでどっ' },
  { letter: 'な', chars: 'なにぬねの' },
  { letter: 'は', chars: 'はひふへほばびぶべぼぱぴぷぺぽ' },
  { letter: 'ま', chars: 'まみむめも' },
  { letter: 'や', chars: 'やゆよゃゅょ' },
  { letter: 'ら', chars: 'らりるれろ' },
  { letter: 'わ', chars: 'わをんゎ' },
]
function jaRowOf(w: VocabWord): string {
  const kana = (w.uk || '').trim().charAt(0)
  for (const r of KANA_ROWS) if (r.chars.includes(kana)) return r.letter
  if (kana) return tr('player.1f8945c7')
  return tr('player.a4fedca1')
}

/** A-Z 分组（其余进 #），组内按出现次数降序；日语按五十音行分组 */
const groups = computed<{ letter: string; words: VocabWord[] }[]>(() => {
  const map = new Map<string, VocabWord[]>()
  for (const w of filtered.value) {
    const letter = jaMode.value ? jaRowOf(w) : (/[A-Z]/.test(w.word.charAt(0).toUpperCase()) ? w.word.charAt(0).toUpperCase() : '#')
    const arr = map.get(letter)
    if (arr) arr.push(w)
    else map.set(letter, [w])
  }
  const order = ['あ', 'か', 'さ', 'た', 'な', 'は', 'ま', 'や', 'ら', 'わ', tr('player.a4fedca1'), tr('player.1f8945c7')]
  const letters = [...map.keys()].sort((a, b) =>
    jaMode.value ? order.indexOf(a) - order.indexOf(b) : a === '#' ? 1 : b === '#' ? -1 : a.localeCompare(b),
  )
  return letters.map((letter) => ({
    letter,
    words: (map.get(letter) || []).sort((a, b) => b.count - a.count),
  }))
})

function firstDef(w: VocabWord): string {
  return w.senses[0] ? `${w.senses[0].pos ? w.senses[0].pos + ' ' : ''}${w.senses[0].def}` : ''
}

/** 包含该词的句子（最多 6 条）：英语按词边界；日语按子串（无空格，\b 不成立；活用形可能匹配不到） */
function exampleSents(w: VocabWord): Sentence[] {
  if (!props.sentences.length) return []
  const out: Sentence[] = []
  if (jaMode.value) {
    for (const s of props.sentences) {
      if (s.text.includes(w.word) || (w.uk && s.text.includes(w.uk))) {
        out.push(s)
        if (out.length >= 6) break
      }
    }
    return out
  }
  const re = new RegExp(`\\b${w.word.replace(/[.*+?^${}()|[\]\\]/g, '\\$&')}\\b`, 'i')
  for (const s of props.sentences) {
    if (re.test(s.text)) {
      out.push(s)
      if (out.length >= 6) break
    }
  }
  return out
}

function toggle(w: VocabWord) {
  openWord.value = openWord.value === w.word ? '' : w.word
}

/* ---------- 生词收藏（#12②）：toggle 语义照搬 WordPopup ---------- */
/** 词头/原形（小写）→ 当前收词本条目 id；进视图批量拉一次预标实心 */
const favMap = ref<Map<string, number>>(new Map())
const favBusyWord = ref('')

onMounted(async () => {
  try {
    const rows = await listWords(undefined, { current: true })
    const m = new Map<string, number>()
    for (const r of rows) {
      m.set(r.word.toLowerCase(), r.id)
      if (r.lemma) m.set(r.lemma.toLowerCase(), r.id)
    }
    favMap.value = m
  } catch {
    /* 收词本拉取失败不预标（点收藏时仍走查重） */
  }
})

function favIdOf(w: VocabWord): number | null {
  return favMap.value.get(w.word.toLowerCase()) ?? favMap.value.get((w.lemma || '').toLowerCase()) ?? null
}

async function toggleFav(w: VocabWord) {
  if (favBusyWord.value) return
  favBusyWord.value = w.word
  try {
    const id = favIdOf(w)
    if (id != null) {
      await deleteWord(id)
      favMap.value.delete(w.word.toLowerCase())
      if (w.lemma) favMap.value.delete(w.lemma.toLowerCase())
      ElMessage.success(tr('player.274a891e'))
    } else {
      // 词条字段现成（word/lemma/uk/us 直存、definition=拼 senses）；source 标「词汇表」
      const vo = await saveWord({
        word: w.word,
        lemma: w.lemma || undefined,
        uk: w.uk || undefined,
        us: w.us || undefined,
        definition: w.senses.map((s) => `${s.pos} ${s.def}`.trim()).join('\n') || undefined,
        taskId: props.taskId,
        source: tr('player.35b9624a'),
      })
      favMap.value.set(w.word.toLowerCase(), vo.id)
      if (w.lemma) favMap.value.set(w.lemma.toLowerCase(), vo.id)
      ElMessage.success(tr('player.d61a9d13'))
    }
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : tr('player.e63294c6'))
  } finally {
    favBusyWord.value = ''
  }
}

/* ---------- 展开自动发音（#12④，默认关）：仅展开时读一次（收起不触发），口音跟随查词自动发音（off 按美音兜底）；
 *  #38 日语：dictvoice 无日语源，展开不发音 ---------- */
watch(openWord, (w) => {
  if (!w || !learnPrefs.vocabAutoPron || jaMode.value) return
  playDictVoice(w, learnPrefs.pronVoice === 'uk' ? 1 : 2)
})
</script>

<template>
  <div class="vocab-view" :class="{ dark }">
    <div class="v-search">
      <input v-model="query" type="text" :placeholder="jaMode ? $t('player.2b8aba95') : $t('player.96054529')" spellcheck="false" />
      <span class="v-count">{{ filtered.length }} {{ $t('player.90ce72d4') }}</span>
    </div>
    <div class="v-list">
      <div v-for="g in groups" :key="g.letter" class="v-group">
        <div class="v-letter">{{ g.letter }}</div>
        <div v-for="w in g.words" :key="w.word" class="v-word" :class="{ open: openWord === w.word }">
          <div class="v-word-row" @click="toggle(w)">
            <span class="v-head">{{ w.word }}</span>
            <span v-if="w.lemma && w.lemma !== w.word" class="v-lemma">{{ w.lemma }}</span>
            <span class="v-def">{{ firstDef(w) }}</span>
            <span class="v-badge" :title="$t('player.815ebdf7')">×{{ w.count }}</span>
            <button
              class="v-fav"
              :class="{ faved: favIdOf(w) != null }"
              :disabled="favBusyWord === w.word"
              :title="favIdOf(w) != null ? $t('player.dd93173e') : $t('player.a479f392')"
              @click.stop="toggleFav(w)"
            >
              <el-icon :size="14"><StarFilled v-if="favIdOf(w) != null" /><Star v-else /></el-icon>
            </button>
          </div>
          <div v-if="openWord === w.word" class="v-detail">
            <!-- 发音行（#12③）：英/美+音标+发音，复用有道 dictvoice；⭐ 生词收藏在美音之后（同 WordPopup 排布）；
                 #38 日语只显示假名读音（无 dictvoice 音源） -->
            <div v-if="w.uk || w.us" class="v-phon">
              <template v-if="jaMode">
                <span v-if="w.uk" class="v-phon-item v-phon-read">
                  <span class="v-phon-tag">{{ $t('player.f7d1e7e8') }}</span>{{ w.uk }}
                </span>
              </template>
              <template v-else>
                <button v-if="w.uk" class="v-phon-item" :title="$t('player.f0307458')" @click.stop="playDictVoice(w.word, 1)">
                  <span class="v-phon-tag">{{ $t('player.060e4eaf') }}</span>/{{ w.uk }}/<span class="v-horn">🔊</span>
                </button>
                <button v-if="w.us" class="v-phon-item" :title="$t('player.7a7ac5d5')" @click.stop="playDictVoice(w.word, 2)">
                  <span class="v-phon-tag">{{ $t('player.12e51148') }}</span>/{{ w.us }}/<span class="v-horn">🔊</span>
                </button>
              </template>
              <button
                class="v-fav"
                :class="{ faved: favIdOf(w) != null }"
                :disabled="favBusyWord === w.word"
                :title="favIdOf(w) != null ? $t('player.dd93173e') : $t('player.a479f392')"
                @click.stop="toggleFav(w)"
              >
                <el-icon :size="14"><StarFilled v-if="favIdOf(w) != null" /><Star v-else /></el-icon>
              </button>
            </div>
            <div v-for="(s, i) in w.senses" :key="i" class="v-sense">
              <b v-if="s.pos">{{ s.pos }}</b>{{ s.def }}
            </div>
            <template v-if="exampleSents(w).length">
              <div class="v-ex-title">{{ $t('player.8a1ed5e7') }}</div>
              <div
                v-for="s in exampleSents(w)"
                :key="s.startIdx"
                class="v-ex"
                :title="$t('player.2ba701e7')"
                @click="emit('sent', s.startIdx)"
              >
                <span class="v-ex-time">{{ shortTime(s.s) }}</span>{{ s.text }}
              </div>
            </template>
          </div>
        </div>
      </div>
      <div v-if="!groups.length" class="v-empty">{{ $t('player.aa0b6df6') }}</div>
    </div>
  </div>
</template>

<style scoped>
.vocab-view {
  display: flex;
  flex-direction: column;
  height: 100%;
  min-height: 0;
}
.v-search {
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 8px 2px;
  flex-shrink: 0;
}
.v-search input {
  flex: 1;
  font: inherit;
  font-size: 13px;
  padding: 6px 10px;
  border-radius: 8px;
  border: 1px solid var(--v2n-border, #e4e7ed);
  background: var(--v2n-panel, #fff);
  color: var(--v2n-text, #303133);
  outline: none;
}
.v-search input:focus {
  border-color: var(--v2n-accent, #3b82f6);
}
.v-count {
  font-size: 12px;
  color: var(--v2n-text-dim, #909399);
  flex-shrink: 0;
}
.v-list {
  flex: 1;
  overflow-y: auto;
  min-height: 0;
}
.v-letter {
  font-size: 13px;
  font-weight: 700;
  color: var(--v2n-accent, #3b82f6);
  padding: 10px 2px 4px;
  border-bottom: 1px solid var(--v2n-border, #ebeef5);
  position: sticky;
  top: 0;
  background: inherit;
}
.v-word-row {
  display: flex;
  align-items: baseline;
  gap: 8px;
  padding: 6px 2px;
  cursor: pointer;
  border-radius: 6px;
}
.v-word-row:hover {
  background: var(--v2n-panel-2, #f5f7fa);
}
.v-head {
  font-size: 14px;
  font-weight: 600;
  color: var(--v2n-heading, #1f2329);
}
.v-lemma {
  font-size: 12px;
  color: var(--v2n-text-dim, #909399);
}
.v-def {
  flex: 1;
  font-size: 12.5px;
  color: var(--v2n-text-dim, #909399);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.v-badge {
  font-size: 11px;
  color: var(--v2n-accent, #3b82f6);
  background: rgba(91, 140, 255, 0.12);
  border-radius: 8px;
  padding: 1px 7px;
  flex-shrink: 0;
  font-variant-numeric: tabular-nums;
}
.v-detail {
  padding: 4px 10px 10px;
  border-left: 2px solid rgba(91, 140, 255, 0.3);
  margin: 0 0 6px 6px;
}
.v-phon {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 4px 14px;
  font-size: 12.5px;
  color: var(--v2n-text-dim, #909399);
  margin-bottom: 4px;
}
/* 发音项（#12③）：英/美+音标+🔊 整组可点 */
.v-phon-item {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  border: none;
  background: none;
  padding: 0;
  font-size: 12.5px;
  color: var(--v2n-text, #303133);
  cursor: pointer;
  font-family: inherit;
  white-space: nowrap;
}
.v-phon-tag {
  color: var(--v2n-text-dim, #909399);
}
.v-horn {
  font-size: 11px;
  transition: transform 0.12s;
}
.v-phon-item:hover .v-horn {
  transform: scale(1.15);
}
/* 日语读音：纯文本，不可点（无 dictvoice 音源） */
.v-phon-read {
  cursor: default;
}
/* 生词收藏 ⭐（#12②）：已收藏金色实心（WordPopup 同款） */
.v-fav {
  width: 24px;
  height: 24px;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  border: none;
  background: none;
  color: var(--v2n-text-dim, #909399);
  cursor: pointer;
  padding: 0;
  border-radius: 6px;
  flex-shrink: 0;
  transition: color 0.12s, background 0.12s;
}
.v-fav:hover {
  color: var(--v2n-text, #303133);
  background: var(--v2n-panel-2, #f5f7fa);
}
.v-fav.faved {
  color: #f59e0b;
  background: rgba(245, 158, 11, 0.12);
}
.v-sense {
  font-size: 13px;
  line-height: 1.6;
  color: var(--v2n-text, #303133);
}
.v-sense b {
  margin-right: 4px;
  color: var(--v2n-heading, #1f2329);
}
.v-ex-title {
  font-size: 11.5px;
  color: var(--v2n-text-dim, #909399);
  margin: 8px 0 4px;
}
.v-ex {
  font-size: 12.5px;
  line-height: 1.55;
  color: var(--v2n-text, #303133);
  padding: 4px 8px;
  border-radius: 6px;
  cursor: pointer;
  word-break: break-word;
}
.v-ex:hover {
  background: rgba(91, 140, 255, 0.12);
  color: var(--v2n-accent, #3b82f6);
}
.v-ex-time {
  color: var(--v2n-text-dim, #909399);
  margin-right: 6px;
  font-variant-numeric: tabular-nums;
}
.v-empty {
  text-align: center;
  color: var(--v2n-text-dim, #909399);
  font-size: 13px;
  padding: 40px 0;
}
/* ---------- 深色主题 ---------- */
.vocab-view.dark .v-search input {
  background: rgba(255, 255, 255, 0.08);
  border-color: #3a4059;
  color: #e6e9f2;
}
.vocab-view.dark .v-search input:focus {
  border-color: #7ea6ff;
}
.vocab-view.dark .v-count,
.vocab-view.dark .v-lemma,
.vocab-view.dark .v-def,
.vocab-view.dark .v-phon,
.vocab-view.dark .v-ex-title,
.vocab-view.dark .v-ex-time,
.vocab-view.dark .v-empty {
  color: #8b93a5;
}
.vocab-view.dark .v-letter {
  color: #7ea6ff;
  border-bottom-color: #3a4059;
}
.vocab-view.dark .v-word-row:hover {
  background: rgba(255, 255, 255, 0.08);
}
.vocab-view.dark .v-head,
.vocab-view.dark .v-sense,
.vocab-view.dark .v-ex {
  color: #e6e9f2;
}
.vocab-view.dark .v-sense b {
  color: #fff;
}
.vocab-view.dark .v-badge {
  color: #7ea6ff;
  background: rgba(126, 166, 255, 0.16);
}
.vocab-view.dark .v-ex:hover {
  background: rgba(126, 166, 255, 0.16);
  color: #7ea6ff;
}
.vocab-view.dark .v-phon-item {
  color: #e6e9f2;
}
.vocab-view.dark .v-fav {
  color: #8b93a5;
}
.vocab-view.dark .v-fav:hover {
  color: #e6e9f2;
  background: rgba(255, 255, 255, 0.08);
}
.vocab-view.dark .v-fav.faved {
  color: #f59e0b;
  background: rgba(245, 158, 11, 0.16);
}
</style>
