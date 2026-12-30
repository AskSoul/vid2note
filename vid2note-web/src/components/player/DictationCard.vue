<script setup lang="ts">
import { ref, watch } from 'vue'
import { ArrowLeft, ArrowRight, CaretRight, Check, CircleClose } from '@element-plus/icons-vue'
import { checkDictation, type DictResult } from '@/utils/dictation'
import type { Sentence } from '@/utils/transcript'

/**
 * 听写卡（P1 商品力，对标竞品高频学习功能）：播放整句音频 → 用户打字 → 与 cue 文本校验
 * （忽略大小写/标点），错误词整词标红并对照显示正确答案；提交/跳过后推进下一句。
 * 播放经父级链路（Player seekTo 句首 + 句尾自动暂停），组件只管输入与校验。
 */
const props = defineProps<{
  /** 当前听写句（null=无句） */
  sent: Sentence | null
  /** 显示序号（1 起） */
  index: number
  total: number
}>()

const emit = defineEmits<{
  /** 播放本句（父级 seek 句首+登记句尾暂停） */
  (e: 'play'): void
  /** 推进下一句（提交后/跳过；不自动播放） */
  (e: 'done'): void
  /** 上一句（#18②，父级切句后自动播放） */
  (e: 'prev'): void
  /** 下一句（#18②，父级切句后自动播放） */
  (e: 'next'): void
  /** 选句听写（#18③）：跳指定句（1 基序号，父级转 0 基并自动播放） */
  (e: 'jump', n: number): void
}>()

const typed = ref('')
const result = ref<DictResult | null>(null)

watch(
  () => props.sent?.startIdx,
  () => {
    typed.value = ''
    result.value = null
  },
)

function submit() {
  if (!props.sent || !typed.value.trim() || result.value) return
  result.value = checkDictation(props.sent.text, typed.value)
}
</script>

<template>
  <div class="dict-card">
    <template v-if="sent">
      <div class="dict-head">
        <el-select
          class="dict-jump"
          :model-value="index"
          filterable
          size="small"
          :title="$t('player.f8985783')"
          @change="(n: number) => emit('jump', n)"
        >
          <el-option v-for="n in total" :key="n" :label="$t('player.876b34ec', [n])" :value="n" />
        </el-select>
        <span class="dict-no">{{ $t('player.65b0d5bb') }} {{ index }} / {{ total }}</span>
        <span class="dict-hint">{{ $t('player.e2b79a22') }}</span>
      </div>
      <div class="dict-ops">
        <button class="dict-nav" :disabled="index <= 1" :title="$t('player.754dfc8f')" @click="emit('prev')">
          <el-icon :size="14"><ArrowLeft /></el-icon>{{ $t('player.2b28785a') }}
        </button>
        <button class="dict-play" :title="$t('player.50bcacea')" @click="emit('play')">
          <el-icon :size="14"><CaretRight /></el-icon>{{ $t('player.3821888c') }}
        </button>
        <button class="dict-nav" :disabled="index >= total" :title="$t('player.8ac76c52')" @click="emit('next')">
          <el-icon :size="14"><ArrowRight /></el-icon>{{ $t('player.999f2644') }}
        </button>
      </div>
      <el-input
        v-model="typed"
        type="textarea"
        :rows="2"
        :disabled="!!result"
        :placeholder="$t('player.d6b123da')"
        @keydown.enter.exact.prevent="submit"
      />
      <template v-if="result">
        <div class="dict-result" :class="{ all: result.allOk }">
          <template v-if="result.allOk">
            <el-icon :size="16" style="color: var(--el-color-success)"><Check /></el-icon>
            <span class="all-txt">{{ $t('player.3c857174') }}</span>
          </template>
          <template v-else>
            <div class="res-row">
              <template v-for="w in result.words" :key="JSON.stringify(w)">
                <span :class="w.ok ? 'w-ok' : 'w-bad'">{{ w.got || '␣' }}</span>
              </template>
            </div>
            <div v-if="!result.allOk" class="res-exp">
              <el-icon :size="13" style="color: var(--el-color-danger)"><CircleClose /></el-icon>
              {{ $t('player.dc2408fa') }}<span class="exp-text">{{ sent.text }}</span>
            </div>
          </template>
        </div>
        <div class="dict-ops">
          <button class="dict-next" @click="emit('done')">{{ $t('player.94faa86b') }}</button>
        </div>
      </template>
      <div v-else class="dict-ops">
        <button class="dict-submit" :disabled="!typed.trim()" @click="submit">{{ $t('player.a2e86f4a') }}</button>
        <button class="dict-skip" @click="emit('done')">{{ $t('player.22897f4a') }}</button>
      </div>
    </template>
    <div v-else class="dict-empty">{{ $t('player.7c5520ac') }}</div>
  </div>
</template>

<style scoped>
.dict-card {
  max-width: 560px;
  margin: 24px auto;
  padding: 18px;
  background: var(--v2n-panel, #fff);
  border: 1px solid var(--v2n-border, #e4e7ed);
  border-radius: 12px;
}
.dict-head {
  display: flex;
  align-items: baseline;
  gap: 10px;
  flex-wrap: wrap;
  margin-bottom: 12px;
}
.dict-no {
  font-weight: 700;
  color: var(--v2n-heading, #303133);
}
.dict-hint {
  font-size: 12px;
  color: var(--v2n-text-dim, #909399);
}
.dict-ops {
  display: flex;
  gap: 8px;
  margin: 10px 0;
}
.dict-play,
.dict-submit,
.dict-skip,
.dict-next,
.dict-nav {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  border: 1px solid var(--v2n-border, #dcdfe6);
  background: var(--v2n-panel-2, #f5f7fa);
  color: var(--v2n-text, #606266);
  font-size: 13px;
  padding: 6px 14px;
  border-radius: 8px;
  cursor: pointer;
  font-family: inherit;
}
.dict-nav:disabled {
  opacity: 0.4;
  cursor: not-allowed;
}
/* #18③ 选句下拉：手机端热区抬高到 32px（EP small 默认 24px 偏小） */
.dict-jump {
  width: 104px;
}
.dict-jump :deep(.el-select__wrapper) {
  min-height: 32px;
}
.dict-play:hover {
  color: var(--v2n-accent, #3b82f6);
  border-color: var(--v2n-accent, #3b82f6);
}
.dict-submit {
  background: var(--v2n-accent, #3b82f6);
  border-color: var(--v2n-accent, #3b82f6);
  color: #fff;
}
.dict-submit:disabled {
  opacity: 0.45;
  cursor: not-allowed;
}
.dict-next {
  background: var(--v2n-accent, #3b82f6);
  border-color: var(--v2n-accent, #3b82f6);
  color: #fff;
}
.dict-result {
  margin: 10px 0;
  padding: 10px 12px;
  border-radius: 8px;
  background: var(--v2n-panel-2, #f5f7fa);
  font-size: 14px;
  line-height: 1.9;
}
.dict-result.all {
  display: flex;
  align-items: center;
  gap: 6px;
}
.all-txt {
  font-weight: 700;
  color: var(--el-color-success, #67c23a);
}
.res-row {
  word-break: break-word;
}
.w-ok {
  color: var(--el-color-success, #67c23a);
  margin-right: 6px;
}
.w-bad {
  color: var(--el-color-danger, #f56c6c);
  font-weight: 600;
  text-decoration: line-through;
  margin-right: 6px;
}
.res-exp {
  margin-top: 6px;
  display: flex;
  gap: 6px;
  align-items: baseline;
  flex-wrap: wrap;
  font-size: 13px;
  color: var(--v2n-text-dim, #909399);
}
.exp-text {
  color: var(--v2n-text, #303133);
  user-select: text;
}
.dict-empty {
  text-align: center;
  color: var(--v2n-text-dim, #909399);
  padding: 20px 0;
}
</style>
