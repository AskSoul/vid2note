<script lang="ts">
let uid = 0
</script>

<script setup lang="ts">
withDefaults(defineProps<{ size?: number }>(), { size: 20 })
const gradId = `v2n-logo-g-${++uid}`
</script>

<template>
  <svg
    :width="size"
    :height="size"
    viewBox="0 0 64 64"
    aria-hidden="true"
    style="flex: none; border-radius: 22%"
  >
    <defs>
      <linearGradient :id="gradId" x1="6" y1="4" x2="58" y2="60" gradientUnits="userSpaceOnUse">
        <stop offset="0" stop-color="#6AA2FF" />
        <stop offset="1" stop-color="#3563E9" />
      </linearGradient>
    </defs>
    <rect width="64" height="64" rx="14" :fill="`url(#${gradId})`" />
    <path
      d="M15 19.5 32.5 32 15 44.5Z"
      fill="#fff"
      stroke="#fff"
      stroke-width="5.5"
      stroke-linejoin="round"
    />
    <g fill="#fff">
      <rect x="41.5" y="21.25" width="11" height="5.5" rx="2.75" />
      <rect x="41.5" y="29.25" width="11" height="5.5" rx="2.75" />
      <rect x="41.5" y="37.25" width="6.5" height="5.5" rx="2.75" />
    </g>
  </svg>
</template>
