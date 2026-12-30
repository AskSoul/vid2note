<script setup lang="ts">
import { t as tr } from '@/i18n'
import { ref, watch } from 'vue'
import { httpsSafeUrl } from '@/utils/mediaUrl'
import type { ResolvedCollection } from '@/api/followCollections'
import { PLATFORM_LABEL } from '@/utils/follow'

/** 合集订阅确认弹窗：展示已解析元信息 + 选择回填条数（不直接写库，由父组件提交） */
const visible = defineModel<boolean>('visible', { default: false })

const props = defineProps<{
  resolved: ResolvedCollection | null
  defaultBackfill?: number
  loading?: boolean
}>()

const emit = defineEmits<{
  (e: 'confirm', payload: { backfill: number }): void
  (e: 'cancel'): void
}>()

const backfill = ref(0)

watch(visible, (v) => {
  if (!v) return
  const d = props.defaultBackfill && props.defaultBackfill > 0 ? props.defaultBackfill : 10
  backfill.value = [0, 10, 20, 30, 50].includes(d) ? d : 10
})

function cancel() {
  visible.value = false
  emit('cancel')
}

function confirm() {
  emit('confirm', { backfill: backfill.value })
}

function typeLabel(r: ResolvedCollection): string {
  if (r.collectionType === 'series') return tr('follow.980bda4f')
  if (r.platform === 'youtube') return tr('follow.5d3ef88e')
  return tr('follow.c1e3f205')
}
</script>

<template>
  <el-dialog v-model="visible" :title="$t('follow.52357885')" width="520px" :close-on-click-modal="false" :persistent="false" @close="emit('cancel')">
    <div v-if="resolved" class="add-col-body">
      <div class="add-col-preview">
        <div class="add-col-cover">
          <img v-if="resolved.cover" :src="httpsSafeUrl(resolved.cover)" referrerpolicy="no-referrer" alt="" />
          <span v-else>{{ $t('follow.c1e3f205') }}</span>
        </div>
        <div class="add-col-info">
          <div class="add-col-name">{{ resolved.collectionName || $t('follow.f476c9eb', [resolved.collectionId]) }}</div>
          <div class="add-col-meta">
            {{ PLATFORM_LABEL[resolved.platform] || resolved.platform }} · {{ typeLabel(resolved) }}
            <template v-if="resolved.total > 0"> {{ $t('follow.c05239ce') }} {{ resolved.total }} {{ $t('follow.6198af1b') }}</template>
          </div>
          <div v-if="resolved.ownerName || resolved.ownerUid" class="add-col-meta">
            {{ $t('follow.c9d59218') }}{{ resolved.ownerName || resolved.ownerUid }}
          </div>
        </div>
      </div>
      <div class="add-col-row">
        <span class="add-col-label">{{ $t('follow.b15cf729') }}</span>
        <el-select v-model="backfill" style="width: 200px">
          <el-option :value="0" :label="$t('follow.4580708d')" />
          <el-option :value="10" :label="$t('follow.32fe424a')" />
          <el-option :value="20" :label="$t('follow.0fcbde1d')" />
          <el-option :value="30" :label="$t('follow.b22358c6')" />
          <el-option :value="50" :label="$t('follow.16f2ccaf')" />
        </el-select>
      </div>
      <div class="add-col-tip">
        {{ $t('follow.3357adfe') }}
      </div>
    </div>
    <template #footer>
      <el-button :disabled="loading" @click="cancel">{{ $t('follow.be329399') }}</el-button>
      <el-button type="primary" :loading="loading" :disabled="!resolved" @click="confirm">{{ $t('follow.2e08f7e3') }}</el-button>
    </template>
  </el-dialog>
</template>

<style scoped>
.add-col-body {
  display: flex;
  flex-direction: column;
  gap: 14px;
}
.add-col-preview {
  display: flex;
  gap: 12px;
  align-items: center;
  padding: 10px;
  background: rgba(0, 0, 0, 0.03);
  border-radius: 10px;
  min-width: 0;
}
.add-col-cover {
  width: 112px;
  height: 64px;
  flex: none;
  border-radius: 8px;
  overflow: hidden;
  background: #1f2430;
  color: #9aa3b2;
  font-size: 12px;
  display: flex;
  align-items: center;
  justify-content: center;
}
.add-col-cover img {
  width: 100%;
  height: 100%;
  object-fit: cover;
}
.add-col-info {
  min-width: 0;
  flex: 1;
}
.add-col-name {
  font-size: 14px;
  font-weight: 700;
  color: var(--v2n-text);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.add-col-meta {
  margin-top: 3px;
  font-size: 12px;
  color: var(--v2n-text-dim, #889);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.add-col-row {
  display: flex;
  align-items: center;
  gap: 12px;
}
.add-col-label {
  width: 56px;
  flex: none;
  font-size: 13px;
  color: var(--v2n-text-dim, #667);
}
.add-col-tip {
  font-size: 12px;
  line-height: 1.6;
  color: var(--v2n-text-dim, #889);
}
</style>
