<script setup lang="ts">
import {
  LEARN_LANG_OPTIONS,
  assignFirstLanguage,
  assignSecondLanguage,
  type LearnLang,
} from '@/utils/learnLanguage'

/** 学习模式语言面板（#105）：第一语言 / 第二语言（碰撞自动互换）/ 总结导图默认视频语言 / 翻译同步开关 */
const props = defineProps<{
  nativeLang: LearnLang
  secondLang: LearnLang
  videoLanguageDefault: boolean
  translationAutoSync: boolean
}>()

const emit = defineEmits<{
  (
    e: 'save',
    patch: {
      nativeLang?: LearnLang
      secondLang?: LearnLang
      summaryVideoLanguageDefault?: boolean
      translationAutoSync?: boolean
    },
  ): void
}>()

function onFirstChange(value: LearnLang) {
  const next = assignFirstLanguage({ first: props.nativeLang, second: props.secondLang }, value)
  emit('save', { nativeLang: next.first, secondLang: next.second })
}

function onSecondChange(value: LearnLang) {
  const next = assignSecondLanguage({ first: props.nativeLang, second: props.secondLang }, value)
  emit('save', { nativeLang: next.first, secondLang: next.second })
}

function onVideoDefaultChange(value: boolean | string | number) {
  emit('save', { summaryVideoLanguageDefault: !!value })
}

function onTranslationAutoSyncChange(value: boolean | string | number) {
  emit('save', { translationAutoSync: !!value })
}
</script>

<template>
  <div class="panel lang-panel">
    <h3 class="lang-title">{{ $t('settings.9167ebce') }}</h3>
    <el-select :model-value="nativeLang" style="width: 200px" @change="onFirstChange">
      <el-option v-for="o in LEARN_LANG_OPTIONS" :key="o.value" :label="o.label" :value="o.value" />
    </el-select>
    <p class="muted lang-hint">{{ $t('settings.dd7c8e5e') }}</p>

    <h3 class="lang-title lang-title-gap">{{ $t('settings.8e197590') }}</h3>
    <el-select :model-value="secondLang" style="width: 200px" @change="onSecondChange">
      <el-option v-for="o in LEARN_LANG_OPTIONS" :key="o.value" :label="o.label" :value="o.value" />
    </el-select>
    <p class="muted lang-hint">
      {{ $t('settings.8eb27963') }}
    </p>

    <div class="lang-switch-row">
      <span class="lang-switch-label">{{ $t('settings.adc94338') }}</span>
      <el-switch :model-value="videoLanguageDefault" @change="onVideoDefaultChange" />
    </div>
    <p class="muted lang-hint">
      {{ $t('settings.c5adadc9') }}
    </p>

    <div class="lang-switch-row">
      <span class="lang-switch-label">{{ $t('settings.f4685311') }}</span>
      <el-switch :model-value="translationAutoSync" @change="onTranslationAutoSyncChange" />
    </div>
    <p class="muted lang-hint">
      {{ $t('settings.01ef1246') }}
    </p>
  </div>
</template>

<style scoped>
.lang-title {
  margin: 0 0 12px;
  font-size: 16px;
  font-weight: 600;
  color: var(--v2n-text);
}
.lang-title-gap {
  margin-top: 18px;
}
.lang-hint {
  margin: 10px 0 0;
  font-size: 13px;
  line-height: 1.6;
}
.lang-switch-row {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 10px;
  margin-top: 16px;
}
.lang-switch-label {
  font-size: 13px;
  color: var(--v2n-text);
}
</style>