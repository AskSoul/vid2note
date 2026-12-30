<script setup lang="ts">
import { t as tr } from '@/i18n'
import { computed, watch } from 'vue'
import { AlarmClock, CircleCheck, Filter } from '@element-plus/icons-vue'
import { PLATFORM_LABELS } from '@/api/types'
import { DUR_FILTER_OPTIONS, LEVELS, levelStar, levelTier, starsOf, STAR_LABELS, type CeLevel, type LevelFull } from '@/utils/level'
import { uiPrefs } from '@/stores/uiPrefs'
import LevelStars from '@/components/LevelStars.vue'

/**
 * 语言+难度+时长+平台（+可商用）筛选弹层（2026-11-16 共享组件，2026-11-20 #26 改版）：
 * 工作台首页 / 上架候选 / admin 已上架清单三处复用。
 * **难度形态跟随设置→常规「难度等级」四态**（用户拍板 #26c）：star=纯星级行 / plain=白话行（默认，「高考~四级」这种）/
 * cefr=CEFR 原档行；**off=整个筛选入口隐藏**（旧口径「恒星+白话同显」废除）。
 * **难度档总开关**（2026-11-30 用户需求）：设置→常规「卡片显示难度」关（默认）=难度列隐藏（只留时长档+可商用），
 * 入口仍出（时长档恒可用）；开=难度列按「难度等级」四态展示；切回关时清掉在选难度，防隐身过滤。
 * **时长筛选**（#26b，2026-11-20）：等级只算纯语言难度（时长修正拆出），选时长需求由时长档承接——
 * ≤10 / 10~30 / 30~60 / ≥60 分钟四档单选+计数；与难度 AND 组合。
 * 「可商用」行可选（showCc）：与难度 AND 组合；commercialOk=true 才命中
 * （2026-12-14 工作台已去掉该行，仍保留开关供 admin 上架候选使用）。
 * **平台多选列**（2026-12-14 用户需求「把平台筛选弄到筛选器里 + 全选/取消全选」）：showPlatform 开启时
 * 在弹层最右列出全平台（勾选态），并提供全选 / 取消全选；全选与全不选都=不限平台（与工作台原口径一致）。
 * 计数由调用方按各自基数计算传入（计数基数与过滤结果一致）。
 */
const level = defineModel<string>('level', { default: '' }) // ''=不限 / star1~star5（'none' 仅为存量 URL/会话快照兼容，UI 已无该行）
const dur = defineModel<string>('dur', { default: '' }) // ''=不限 / d1~d4
const cc = defineModel<boolean>('cc', { default: false })
/** 平台多选：[] 与全选均=不限平台，部分勾选才过滤（进 URL ?platforms= 同工作台口径） */
const platforms = defineModel<string[]>('platforms', { default: () => [] })
/** 语言筛选（2026-12-06 用户需求「筛选器里能不能加一个语言筛选」）：
 *  ''=不限 / zh / en / ja / ko / none（未检测——无文稿或老任务）。
 *  与难度、时长、可商用全部 AND 组合；数据源是 video_task.lang（LevelService detectLang 落库）。 */
const lang = defineModel<string>('lang', { default: '' })

const ui = uiPrefs
/** 设置四态：off 隐藏入口，其余原样作为弹层行徽标模式 */
const mode = computed(() => ui.levelDisplay)
const popMode = computed<LevelFull>(() => (mode.value === 'off' ? 'full' : (mode.value as LevelFull)))

// 「卡片显示难度」切回关时清掉在选难度（弹层难度列隐藏后不留隐身过滤态）
watch(
  () => ui.showLevel,
  (v) => {
    if (!v) level.value = ''
  },
)

const props = withDefaults(
  defineProps<{
    /** 是否显示「可商用」行（admin 已上架清单不显示：上架内容默认已核） */
    showCc?: boolean
    /** 是否显示「语言」列（2026-12-06）：工作台开启；admin 两处未接数据源，默认关避免出空列 */
    showLang?: boolean
    /** 是否显示「平台」列（2026-12-14）：工作台开启（频道模式仍关闭）；admin 不显示 */
    showPlatform?: boolean
    /** 各档命中数：star1~star5/dur1~dur4/plat_<key>（必传档），counts['cc'] 有值才在可商用行显示数字 */
    counts?: Record<string, number>
  }>(),
  { showCc: false, showLang: false, showPlatform: false, counts: () => ({}) },
)

/** 平台清单（顺序与 PLATFORM_LABELS 一致）；全选/全不选都=不限平台 */
const PLATFORM_KEYS = Object.keys(PLATFORM_LABELS)
const platformFiltered = computed(() => platforms.value.length > 0 && platforms.value.length < PLATFORM_KEYS.length)
/** 平台摘要：单平台=平台名，多平台=「多平台」，全选/全不选返回空 */
const platformSummary = computed(() => {
  const sel = platforms.value
  if (!platformFiltered.value) return ''
  return sel.length === 1 ? (PLATFORM_LABELS[sel[0]] ?? sel[0]) : tr('ui.f3d66478')
})
function togglePlatform(key: string) {
  const i = platforms.value.indexOf(key)
  if (i >= 0) platforms.value.splice(i, 1)
  else platforms.value.push(key)
}
function selectAllPlatforms() {
  platforms.value = [...PLATFORM_KEYS]
}
function clearPlatforms() {
  platforms.value = []
}

/** 五档星选项（sample=该星代表级，按设置形态渲染行徽标） */
interface LevelOption {
  key: string
  sample: CeLevel | null
}
const options = computed<LevelOption[]>(() =>
  [1, 2, 3, 4, 5].map((n) => ({
    key: `star${n}`,
    sample: (LEVELS.find((l) => levelStar(l) === n) ?? null) as CeLevel | null,
  })),
)

/** 时长档共用定义（utils/level.DUR_FILTER_OPTIONS） */

/** 选中难度行的按钮文本（跟随设置形态：star=五星 / plain=白话 / cefr=原档字母） */
function levelOptionText(key: string): string {
  if (key === 'none') return tr('ui.1466dfa1') // 存量 URL/快照兼容（2026-11-20 起 UI 无该行，仅保证旧筛选态可读可清）
  const n = Number((key.match(/^star(\d)$/) || [])[1])
  if (!n) return ''
  if (mode.value === 'star') return starsOf(n)
  if (mode.value === 'cefr') return (LEVELS.find((l) => levelStar(l) === n) ?? '') as string
  return STAR_LABELS[n]
}

/** 语言档选项（2026-12-06）：值与 video_task.lang 严格一致 + none=未检测 */
const LANG_OPTIONS = [
  { key: 'zh', get label() { return tr('ui.4825102b') } },
  { key: 'en', get label() { return tr('ui.945099c9') } },
  { key: 'ja', get label() { return tr('ui.e0aded8e') } },
  { key: 'ko', get label() { return tr('ui.da3130bf') } },
  { key: 'none', get label() { return tr('ui.f180883d') } },
]

/** 按钮选中态文本：筛选 · 平台+语言+难度+时长+可商用（在选的才拼 +） */
const label = computed(() => {
  const parts: string[] = []
  if (platformSummary.value) parts.push(platformSummary.value)
  const lg = LANG_OPTIONS.find((o) => o.key === lang.value)
  if (lg) parts.push(lg.label)
  const lv = levelOptionText(level.value)
  if (lv) parts.push(lv)
  const d = DUR_FILTER_OPTIONS.find((o) => o.key === dur.value)
  if (d) parts.push(d.label)
  if (cc.value) parts.push(tr('ui.0323ef17'))
  return parts.length ? tr('ui.a884e7bc', [parts.join('+')]) : tr('ui.6bbea999')
})
const active = computed(() => !!lang.value || !!level.value || !!dur.value || cc.value || platformFiltered.value)

function pickLevel(key: string) {
  level.value = level.value === key ? '' : key
}
function pickDur(key: string) {
  dur.value = dur.value === key ? '' : key
}
function pickLang(key: string) {
  lang.value = lang.value === key ? '' : key
}
function clearAll() {
  level.value = ''
  dur.value = ''
  cc.value = false
  lang.value = ''
  platforms.value = [...PLATFORM_KEYS]
}
</script>

<template>
  <!-- 入口：显示难度关=恒出（时长/平台等仍可筛）；开=「难度等级」off 时整个入口隐藏（#26c 原口径） -->
  <!-- 手机横屏矮视口（844×390）：弹层放不进下方 → 样式层把整层限高+内滚（.lv-pop 的 max-height 媒体查询），
       同时把 Popper 的边界从「滚动容器祖先」改为真实视口——工作台筛选栏在长滚动容器里，默认
       clippingParents 边界比视口高得多，Popper 会误判下方有空间而不翻转（实测 844×390 底缘 530 出屏） -->
  <!-- 宽度 2026-12-14：fit-content 在手机端曾偶发按桌面内容（4 列 ~861px）撑开、触发移动端 shrink-to-fit
       把布局视口拉到 895（页面横溢 505）；改为 `min(580px, 100vw - 24px)` 固定上限——桌面 580 刚好放下
       语言/难度/时长/平台四列，手机按视口收窄、配合 ≤430 换行；宽度不再由内容反向撑大视口 -->
  <el-popover
    v-if="!ui.showLevel || mode !== 'off'"
    placement="bottom-end"
    :width="'min(580px, calc(100vw - 24px))'"
    trigger="click"
    :popper-options="{ modifiers: [
      { name: 'preventOverflow', options: { boundary: 'viewport', rootBoundary: 'viewport', padding: 8 } },
      { name: 'flip', options: { boundary: 'viewport', rootBoundary: 'viewport', padding: 8 } },
    ] }"
  >
    <template #reference>
      <button class="filter-btn" :class="{ active }" type="button">
        <el-icon :size="14"><Filter /></el-icon>
        <span class="filter-label">{{ label }}</span>
        <span v-if="active" class="filter-x" :title="$t('ui.579420c3')" @click.stop="clearAll">×</span>
      </button>
    </template>
    <div class="lv-pop">
      <!-- 2026-11-20 用户反馈：难度列在左、时长列在右，两列并排（单列太长）。
           2026-12-06 加语言筛选：语言列排最左（它是「这是什么内容」的最基础维度，先筛语言再筛难度）。
           2026-12-14 加平台筛选：平台列排最右，内部两列排布（15 个平台单列太高），列顶「全选 / 取消全选」。
           四列并排后弹层变宽，手机端靠换行降级（语言独占一行、难度/时长一行、平台独占一行）与 min-width 兜底。 -->
      <div class="lv-cols">
        <!-- 语言列（2026-12-06）：仅工作台启用（showLang），与「卡片显示难度」开关无关
             （语言不是难度体系的一部分，难度列被隐藏时语言列照出） -->
        <div v-if="showLang" class="lv-col lang-col">
          <button
            v-for="lg in LANG_OPTIONS"
            :key="lg.key"
            type="button"
            class="lv-opt lang-opt"
            :class="{ active: lang === lg.key }"
            @click="pickLang(lg.key)"
          >
            <span class="lv-opt-badge">
              <span class="lang-label">{{ lg.label }}</span>
            </span>
            <span class="lv-opt-count">{{ props.counts['lang_' + lg.key] || 0 }}</span>
          </button>
        </div>
        <!-- 难度列：设置→常规「卡片显示难度」关（默认）=整列隐藏，只留时长/平台列（showCc 时还有可商用行） -->
        <div v-if="ui.showLevel" class="lv-col">
          <button
            v-for="o in options"
            :key="o.key"
            type="button"
            class="lv-opt"
            :class="{ active: level === o.key, [`tier-${levelTier(o.sample)}`]: true }"
            @click="pickLevel(o.key)"
          >
            <span class="lv-opt-badge">
              <LevelStars v-if="o.sample" :level="o.sample" :mode="popMode" />
            </span>
            <span class="lv-opt-count">{{ props.counts[o.key] || 0 }}</span>
          </button>
        </div>
        <div class="lv-col">
          <!-- #26b 时长档：等级只算纯语言难度后，选时长由筛选承接 -->
          <button
            v-for="d in DUR_FILTER_OPTIONS"
            :key="d.key"
            type="button"
            class="lv-opt dur-opt"
            :class="{ active: dur === d.key }"
            @click="pickDur(d.key)"
          >
            <span class="lv-opt-badge">
              <span class="dur-label"><el-icon :size="12"><AlarmClock /></el-icon>{{ d.label }}</span>
            </span>
            <span class="lv-opt-count">{{ props.counts[d.key] || 0 }}</span>
          </button>
          <button v-if="showCc" type="button" class="lv-opt cc-opt" :class="{ active: cc }" @click="cc = !cc">
            <span class="lv-opt-badge">
              <span class="cc-label"><el-icon :size="13"><CircleCheck /></el-icon>{{ $t('ui.c40e56df') }}</span>
            </span>
            <span v-if="typeof props.counts['cc'] === 'number'" class="lv-opt-count">{{ props.counts['cc'] }}</span>
          </button>
        </div>
        <!-- 平台列（2026-12-14）：多选勾选 + 全选/取消全选；全选与全不选都=不限平台（与工作台原口径一致）。
             15 个平台单列太高 → 列内两列网格；列顶工具行恒显（列表本身不滚动，矮屏交给弹层整体） -->
        <div v-if="showPlatform" class="lv-col plat-col">
          <div class="plat-tools">
            <button type="button" :title="$t('ui.cc84f35c')" @click="selectAllPlatforms">{{ $t('ui.98d94301') }}</button>
            <span class="plat-tools-sep">/</span>
            <button type="button" :title="$t('ui.69a08581')" @click="clearPlatforms">{{ $t('ui.69ab37ab') }}</button>
          </div>
          <div class="plat-list">
            <button
              v-for="(name, key) in PLATFORM_LABELS"
              :key="key"
              type="button"
              class="lv-opt plat-opt"
              :class="{ on: platforms.includes(String(key)) }"
              @click="togglePlatform(String(key))"
            >
              <span class="plat-check" :class="{ on: platforms.includes(String(key)) }" />
              <span class="plat-name">{{ name }}</span>
              <span class="lv-opt-count">{{ props.counts['plat_' + key] || 0 }}</span>
            </button>
          </div>
        </div>
      </div>
      <button type="button" class="lv-clear" :disabled="!active" @click="clearAll">{{ $t('ui.579420c3') }}</button>
      <!-- #16 C 组展示层（2026-12-08）：难度不只一个星——卡片难度徽标悬停可看「词汇/语速/听力」三维拆解，
           这里给一句说明，让用户知道「词简单但听着难」是被单独量化的。 -->
      <div class="lv-hint">{{ $t('ui.71c45fcc') }} <b>{{ $t('ui.9c5afc26') }}</b> {{ $t('ui.19b945b6') }}</div>
    </div>
  </el-popover>
</template>

<style scoped>
/* 筛选按钮（弹层触发器）：与 C 端素材库筛选按钮同风格 */
.filter-btn {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  border: 1px solid var(--v2n-border);
  background: var(--v2n-panel);
  color: var(--v2n-text);
  border-radius: 16px;
  padding: 5px 12px;
  font-size: 13px;
  cursor: pointer;
  white-space: nowrap;
  transition: all 0.15s;
}
.filter-btn.active {
  background: var(--el-color-primary);
  border-color: var(--el-color-primary);
  color: #fff;
  font-weight: 600;
}
.filter-label {
  min-width: 0; /* 手机端触发器等分 1/3 行宽时允许收缩出省略号（#20②） */
  max-width: 170px;
  overflow: hidden;
  text-overflow: ellipsis;
}
.filter-x {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 14px;
  height: 14px;
  border-radius: 50%;
  font-size: 12px;
  line-height: 1;
  background: rgba(255, 255, 255, 0.35);
}
/* 弹层：难度选项（形态随设置）+ 时长档 + 可商用 + 清除；两列并排（难度左/时长右，2026-11-20） */
.lv-pop {
  display: flex;
  flex-direction: column;
  gap: 4px;
}
/* 极矮视口（手机横屏/分屏）兜底：整层限高可滚（44vh 在 390 高≈172px，落在触发按钮下方的可用空间内），
   避免内容本身比视口还高时 Popper 无处摆放（实测 844×390 弹层底缘 530 出屏） */
@media (max-height: 520px) {
  .lv-pop {
    max-height: 44vh;
    overflow-y: auto;
    overscroll-behavior: contain;
  }
}
.lv-cols {
  display: flex;
  align-items: flex-start;
  gap: 6px;
}
.lv-col {
  display: flex;
  flex-direction: column;
  gap: 4px;
  flex: 1 1 auto;
  /* 下限从 128→104（2026-11-21 用户要求手机端同两列）：两列内容实际 ~299px，
     320 CSS 窄机也放得下；fit-content 弹层按内容撑，min 只兜空列 */
  min-width: 104px;
}
/* 语言列（2026-12-06）：内容最窄（2~3 字 + 计数），不需要和难度/时长列一样宽 */
.lv-col.lang-col {
  flex: 0 0 auto;
  min-width: 86px;
}
/* 平台列（2026-12-14）：15 个平台单列太高 → 列内两列网格（8 行）；
   列顶工具行（全选 / 取消全选）不随网格滚动（网格本身不设滚动，矮屏交给 EP 弹层整体翻位） */
.lv-col.plat-col {
  flex: 0 0 auto;
  min-width: 218px;
}
.plat-tools {
  display: flex;
  align-items: center;
  justify-content: flex-end;
  gap: 4px;
  padding: 0 2px 2px;
}
.plat-tools button {
  border: none;
  background: none;
  color: var(--el-color-primary);
  font-size: 12px;
  line-height: 1.2;
  padding: 0 2px;
  cursor: pointer;
}
.plat-tools button:hover {
  text-decoration: underline;
}
.plat-tools-sep {
  color: var(--v2n-text-dim);
  font-size: 11px;
}
.plat-list {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 4px;
}
.plat-opt {
  gap: 6px;
  padding: 4px 7px;
}
.plat-opt .lv-opt-count {
  margin-left: auto;
}
/* 多选勾选框（与工作台原平台面板 check 同形；不套 lv-opt.active 的单选高亮边框） */
.plat-check {
  position: relative;
  flex-shrink: 0;
  width: 14px;
  height: 14px;
  border: 1px solid var(--v2n-border);
  border-radius: 3px;
  background: var(--v2n-panel);
}
.plat-check.on {
  border-color: var(--el-color-primary);
  background: var(--el-color-primary);
}
.plat-check.on::after {
  content: '';
  position: absolute;
  left: 4px;
  top: 1px;
  width: 4px;
  height: 8px;
  border-right: 2px solid #fff;
  border-bottom: 2px solid #fff;
  transform: rotate(45deg);
}
.plat-name {
  min-width: 0;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  font-size: 12px;
  color: var(--v2n-text);
}
.plat-opt.on .plat-name {
  color: var(--el-color-primary);
  font-weight: 600;
}
/* 手机窄屏（≤430px）降级：语言+难度+时长+平台四列在 390px 宽度下放不下。
   改为「语言列独占一行 + 难度/时长两列一行 + 平台列独占一行（内部仍两列网格）」：
   语言行横排成小胶囊、平台列 8 行，既不放宽弹层也不压缩字号。 */
@media (max-width: 430px) {
  .lv-cols {
    flex-wrap: wrap;
  }
  .lv-col.plat-col {
    flex: 1 1 100%;
    width: 100%;
    min-width: 0;
  }
  /* 手机端弹层高度有限：平台列表加内滚（约 5 行），否则 15 行 8 行网格会把弹层撑出视口下缘
     （实测 390×844 底缘 913）；列顶「全选 / 取消全选」不在滚动容器内，恒显 */
  .plat-list {
    max-height: 176px;
    overflow-y: auto;
    overscroll-behavior: contain;
  }
  .lv-col.lang-col {
    flex: 1 1 100%;
    width: 100%;
    /* 语言行横排成 5 个小胶囊，不占竖向高度 */
    flex-direction: row;
    flex-wrap: wrap;
    gap: 4px;
  }
  .lv-col.lang-col .lv-opt {
    flex: 1 1 auto;
    justify-content: center;
    padding: 5px 8px;
  }
  /* 横排时计数跟在文字后（语言列内容短，不靠 auto margin 推到最右） */
  .lv-col.lang-col .lv-opt-badge {
    margin-right: 4px;
  }
  .lv-col.lang-col .lang-label {
    font-size: 12px;
  }
}
.lang-label {
  color: var(--v2n-text);
  font-weight: 600;
  font-size: 12px;
  white-space: nowrap;
}
.lang-opt.active .lang-label {
  color: var(--el-color-primary);
}
/* 原「≤480px 退回单列」降级已删（2026-11-21 用户要求手机端与桌面同两列：难度左/时长+可商用右） */
.lv-opt {
  display: flex;
  align-items: center;
  gap: 8px;
  border: 1px solid var(--v2n-border);
  background: var(--v2n-panel);
  border-radius: 8px;
  padding: 5px 9px;
  font-size: 13px;
  cursor: pointer;
  transition: all 0.15s;
}
.lv-opt.active {
  border-color: var(--el-color-primary);
  box-shadow: 0 0 0 1px var(--el-color-primary) inset;
  font-weight: 600;
}
/* 行徽标只占内容宽（与卡片徽标口径一致），计数靠右由 auto margin 推 */
.lv-opt-badge {
  min-width: 0;
  display: inline-flex;
  margin-right: auto;
}
.lv-opt-count {
  color: var(--v2n-text-dim);
  font-size: 12px;
}
.dur-label {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  color: var(--v2n-text);
  font-weight: 600;
  font-size: 12px;
}
.dur-opt.active .dur-label {
  color: var(--el-color-primary);
}
.cc-label {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  color: var(--el-color-success);
  font-weight: 600;
  font-size: 12px;
  white-space: nowrap; /* 两列布局：右列按内容撑宽，禁止「可商用（CC 署名）」折行 */
}
.cc-opt.active {
  border-color: var(--el-color-success);
  box-shadow: 0 0 0 1px var(--el-color-success) inset;
}
/* #16 C 组：筛选弹层底部的一句子维度说明（2026-12-08） */
.lv-hint {
  margin-top: 6px;
  font-size: 11px;
  line-height: 1.5;
  color: var(--v2n-text-dim, #889);
}
.lv-hint b {
  color: var(--v2n-text, #333);
  font-weight: 600;
}
.lv-clear {
  margin-top: 4px;
  border: none;
  background: transparent;
  color: var(--v2n-text-dim);
  font-size: 12px;
  cursor: pointer;
  padding: 4px 0;
  text-align: center;
}
.lv-clear:disabled {
  opacity: 0.4;
  cursor: not-allowed;
}
</style>
