<script setup lang="ts">
import { t as tr } from '@/i18n'
import { Delete } from '@element-plus/icons-vue'
import type { CollectionSubscription } from '@/api/followCollections'
import { coverDirect, onCoverError } from '@/api/follow'
import { PLATFORM_LABEL, fmtTime } from '@/utils/follow'

/** 合集订阅卡片（列表展示 + 操作入口） */
const props = defineProps<{
  sub: CollectionSubscription
  busy?: boolean
  retrying?: boolean
}>()

const emit = defineEmits<{
  (e: 'view'): void
  (e: 'check'): void
  (e: 'retry'): void
  (e: 'backfill'): void
  (e: 'toggle-enabled'): void
  (e: 'remove'): void
  (e: 'skip-all'): void
}>()

function typeLabel(s: CollectionSubscription): string {
  if (s.collectionType === 'series') return tr('follow.980bda4f')
  if (s.platform === 'youtube') return tr('follow.5d3ef88e')
  return tr('follow.c1e3f205')
}

function onImgError(e: Event) {
  if (!onCoverError(e, props.sub)) {
    ;(e.target as HTMLImageElement).style.display = 'none'
  }
}
</script>

<template>
  <div class="col-card" :data-collection-id="sub.id">
    <div class="col-cover" :title="$t('follow.40d1981a')" @click="emit('view')">
      <img v-if="sub.cover" :src="coverDirect(sub)" referrerpolicy="no-referrer" alt="" @error="onImgError" />
      <span v-else>{{ (sub.collectionName || $t('follow.fde8164f')).slice(0, 1) }}</span>
      <span v-if="sub.newCount > 0" class="col-new-badge">{{ sub.newCount }}</span>
    </div>
    <div class="col-main">
      <div class="col-title-row">
        <a
          v-if="sub.sourceUrl"
          class="col-name col-name-link"
          :href="sub.sourceUrl"
          target="_blank"
          rel="noopener"
          :title="$t('follow.8cf0068e', [typeLabel(sub), sub.collectionName || ''])"
        >{{ sub.collectionName || $t('follow.f476c9eb', [sub.collectionId]) }}</a>
        <span v-else class="col-name">{{ sub.collectionName || $t('follow.f476c9eb', [sub.collectionId]) }}</span>
      </div>
      <div class="col-meta">
        <span>{{ PLATFORM_LABEL[sub.platform] || sub.platform }} · {{ typeLabel(sub) }}</span>
        <span v-if="sub.ownerName || sub.ownerUid"> · {{ sub.ownerName || sub.ownerUid }}</span>
      </div>
      <div class="col-meta">
        <span>{{ sub.entryCount }} {{ $t('follow.c614a378') }}</span>
        <span v-if="sub.newCount > 0" class="col-new-text"> · {{ sub.newCount }} {{ $t('follow.fd1d2bea') }}</span>
        <span> {{ $t('follow.e8ee5ba5') }} {{ fmtTime(sub.lastCheckedAt) }}</span>
      </div>
      <div v-if="sub.lastResult?.startsWith('error')" class="col-err" :title="sub.lastResult">
        <span class="col-err-text">{{ sub.lastResult.slice(6) }}</span>
        <button type="button" class="col-err-retry" :disabled="retrying || busy" @click.stop="emit('retry')">
          {{ retrying ? $t('follow.b174dc4a') : $t('follow.2d186d1c') }}
        </button>
      </div>
      <div class="col-actions">
        <el-button size="small" text :loading="busy" :disabled="busy" @click="emit('check')">{{ $t('follow.cd5387f6') }}</el-button>
        <el-button size="small" text @click="emit('backfill')">{{ $t('follow.b15cf729') }}</el-button>
        <el-dropdown trigger="click">
          <el-button size="small" text>···</el-button>
          <template #dropdown>
            <el-dropdown-menu>
              <el-dropdown-item @click="emit('toggle-enabled')">{{ sub.enabled ? $t('follow.4c6f282c') : $t('follow.3c751759') }}</el-dropdown-item>
              <el-dropdown-item v-if="sub.newCount > 0" @click="emit('skip-all')">{{ $t('follow.352c6374') }}{{ sub.newCount }}{{ $t('common.punct.rparen') }}</el-dropdown-item>
              <el-dropdown-item divided @click="emit('remove')">
                <el-icon><Delete /></el-icon>{{ $t('follow.640d3095') }}
              </el-dropdown-item>
            </el-dropdown-menu>
          </template>
        </el-dropdown>
      </div>
    </div>
  </div>
</template>

<style scoped>
.col-card {
  display: flex;
  gap: 12px;
  padding: 10px;
  background: var(--v2n-panel, #fff);
  border: 1px solid var(--v2n-border, #e6e8ee);
  border-radius: 12px;
  min-width: 0;
}
.col-card:hover {
  box-shadow: 0 3px 10px rgba(0, 0, 0, 0.07);
}
.col-cover {
  position: relative;
  width: 128px;
  height: 80px;
  flex: none;
  border-radius: 8px;
  overflow: hidden;
  background: #1f2430;
  color: #9aa3b2;
  font-size: 20px;
  font-weight: 700;
  display: flex;
  align-items: center;
  justify-content: center;
  cursor: pointer;
  transition: transform 0.12s;
}
.col-cover:hover {
  transform: scale(1.05);
}
.col-cover img {
  width: 100%;
  height: 100%;
  object-fit: cover;
  display: block;
}
.col-new-badge {
  position: absolute;
  top: 4px;
  right: 4px;
  min-width: 18px;
  height: 18px;
  padding: 0 5px;
  border-radius: 9px;
  background: #f56c6c;
  color: #fff;
  font-size: 11px;
  font-weight: 600;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  box-sizing: border-box;
}
.col-main {
  flex: 1;
  min-width: 0;
}
.col-title-row {
  min-width: 0;
}
.col-name {
  display: block;
  font-size: 14px;
  font-weight: 700;
  color: var(--v2n-text);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.col-name-link {
  text-decoration: none;
  cursor: pointer;
}
.col-name-link:link,
.col-name-link:visited {
  color: var(--v2n-text);
}
.col-name-link:hover {
  color: var(--v2n-accent, #3b82f6);
  text-decoration: underline;
}
.col-meta {
  margin-top: 3px;
  font-size: 12px;
  color: var(--v2n-text-dim, #889);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.col-new-text {
  color: #f56c6c;
  font-weight: 600;
}
.col-err {
  margin-top: 4px;
  font-size: 11px;
  color: #f56c6c;
  display: flex;
  align-items: center;
  gap: 6px;
  min-width: 0;
}
.col-err-text {
  flex: 1;
  min-width: 0;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.col-err-retry {
  flex: 0 0 auto;
  border: 1px solid currentColor;
  background: transparent;
  color: #f56c6c;
  border-radius: 999px;
  padding: 0 8px;
  font-size: 11px;
  line-height: 1.6;
  cursor: pointer;
}
.col-err-retry:hover:not(:disabled) {
  background: #f56c6c;
  color: #fff;
}
.col-actions {
  margin-top: 6px;
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 0;
}
@media (max-width: 768px) {
  .col-card {
    padding: 8px;
    gap: 8px;
  }
  .col-cover {
    width: 96px;
    height: 62px;
  }
  .col-actions {
    gap: 2px;
  }
}
</style>
