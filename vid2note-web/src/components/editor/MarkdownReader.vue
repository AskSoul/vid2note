<script setup lang="ts">
import { nextTick, onMounted, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { isInternalPath, withBack } from '@/utils/nav'
import { decorateReader, revealReaderHeading, toggleFoldSection } from '@/utils/markdownReaderDom'

/**
 * 阅读模式容器：渲染 renderReaderMd 产出的带标记 HTML，并在 DOM 上做标题折叠与任务勾选交互。
 * 折叠状态按标题序号保存在组件内；内容重新渲染后按序号恢复。
 */
const props = withDefaults(defineProps<{ html: string; interactiveTasks?: boolean }>(), {
  interactiveTasks: false,
})
const emit = defineEmits<{ (e: 'toggle-task', index: number): void }>()
const rootEl = ref<HTMLElement | null>(null)
const collapsed = new Set<number>()
const router = useRouter()
const route = useRoute()

async function rebuild(): Promise<void> {
  await nextTick()
  if (rootEl.value) decorateReader(rootEl.value, collapsed)
}

function isTouchLike(): boolean {
  return window.matchMedia('(hover: none), (pointer: coarse)').matches || window.innerWidth <= 768
}

function clearTapHeading(): void {
  rootEl.value?.querySelectorAll('.heading-tap-open').forEach((el) => el.classList.remove('heading-tap-open'))
}

function showTapHeading(heading: HTMLElement): void {
  clearTapHeading()
  heading.classList.add('heading-tap-open')
}

function onInternalLink(e: MouseEvent, anchor: HTMLAnchorElement): boolean {
  if (e.defaultPrevented || e.button !== 0 || e.metaKey || e.ctrlKey || e.shiftKey || e.altKey) return false
  const href = anchor.getAttribute('href') || ''
  if (!href || href.startsWith('#') || !isInternalPath(href)) return false
  e.preventDefault()
  const current = route.fullPath
  void router.push(href === current ? href : withBack(href, current))
  return true
}

function onClick(e: MouseEvent): void {
  const target = e.target as HTMLElement | null
  const anchor = target?.closest?.('a') as HTMLAnchorElement | null
  if (anchor && onInternalLink(e, anchor)) return
  const btn = target?.closest?.('.md-fold-toggle')
  if (btn) {
    e.stopPropagation()
    const section = btn.closest('.md-fold-section') as HTMLElement | null
    if (section) toggleFoldSection(section, collapsed)
    return
  }
  if (!isTouchLike()) return
  const heading = target?.closest?.('h1[data-md-heading], h2[data-md-heading], h3[data-md-heading], h4[data-md-heading], h5[data-md-heading], h6[data-md-heading]') as HTMLElement | null
  if (heading) {
    e.stopPropagation()
    showTapHeading(heading)
  } else {
    clearTapHeading()
  }
}

function onChange(e: Event): void {
  if (!props.interactiveTasks) return
  const input = e.target as HTMLInputElement | null
  if (!input || input.type !== 'checkbox') return
  const idx = Number(input.dataset.taskIndex)
  if (Number.isFinite(idx)) emit('toggle-task', idx)
}

function revealHeading(index: number): boolean {
  return !!rootEl.value && revealReaderHeading(rootEl.value, index, collapsed)
}

onMounted(() => void rebuild())
watch(() => props.html, () => void rebuild())
defineExpose({ revealHeading })
</script>

<template>
  <div ref="rootEl" class="summary-prose md-reader" v-html="html" @click="onClick" @change="onChange" />
</template>

<style scoped>
.md-reader {
  min-height: 0;
  padding-left: 22px;
}
</style>
