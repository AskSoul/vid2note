<script setup lang="ts">
import { t as tr } from '@/i18n'
import { ref, watch } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { createCategory, deleteCategory, listCategories, renameCategory } from '@/api/tasks'
import type { CategoryVO } from '@/api/types'

/** 合集详情「分类管理」弹窗（对应工作台分类管理：新建/重命名/删除，分类本身账号级共用） */
const visible = defineModel<boolean>('visible', { default: false })
const emit = defineEmits<{ (e: 'changed'): void }>()

const categories = ref<CategoryVO[]>([])
const loading = ref(false)
const newName = ref('')

async function load() {
  loading.value = true
  try {
    categories.value = await listCategories()
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : tr('follow.fb13401e'))
  } finally {
    loading.value = false
  }
}

watch(visible, (v) => {
  if (v) {
    newName.value = ''
    void load()
  }
})

async function create() {
  const name = newName.value.trim()
  if (!name) return
  try {
    await createCategory(name)
    newName.value = ''
    ElMessage.success(tr('follow.8e7045d5'))
    await load()
    emit('changed')
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : tr('follow.d2a5ce19'))
  }
}

async function rename(c: CategoryVO) {
  let value = ''
  try {
    const res = await ElMessageBox.prompt(tr('follow.0f0897b8'), tr('follow.7a66a648'), {
      inputValue: c.name,
      inputValidator: (v) => !!(v || '').trim() || tr('follow.7a2d13f1'),
      confirmButtonText: tr('follow.0d228337'),
      cancelButtonText: tr('follow.be329399'),
    })
    value = String(res.value || '').trim()
  } catch (e) {
    if (e === 'cancel' || e === 'close') return
    ElMessage.error(e instanceof Error ? e.message : tr('follow.f658d294'))
    return
  }
  if (!value || value === c.name) return
  try {
    await renameCategory(c.id, value)
    ElMessage.success(tr('follow.418b690a'))
    await load()
    emit('changed')
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : tr('follow.f658d294'))
  }
}

async function remove(c: CategoryVO) {
  try {
    await ElMessageBox.confirm(tr('follow.5344c027', [c.name]), tr('follow.b6acdfe2'), {
      type: 'warning',
      confirmButtonText: tr('follow.45ade9eb'),
      cancelButtonText: tr('follow.be329399'),
    })
  } catch {
    return
  }
  try {
    await deleteCategory(c.id)
    ElMessage.success(tr('follow.d17071ec'))
    await load()
    emit('changed')
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : tr('follow.ae803e9f'))
  }
}
</script>

<template>
  <el-dialog v-model="visible" :title="$t('follow.e6137250')" width="460px" :close-on-click-modal="false" :persistent="false">
    <div class="cc-create">
      <el-input v-model="newName" :placeholder="$t('follow.46325bf6')" maxlength="32" @keyup.enter="create" />
      <el-button type="primary" :disabled="!newName.trim()" @click="create">{{ $t('follow.ff860440') }}</el-button>
    </div>
    <div v-if="loading" class="cc-loading">{{ $t('follow.be48d679') }}</div>
    <el-empty v-else-if="!categories.length" :description="$t('follow.db312e5a')" :image-size="60" />
    <div v-else class="cc-list">
      <div v-for="c in categories" :key="c.id" class="cc-row">
        <span class="cc-name">{{ c.name }}</span>
        <span class="cc-count">{{ c.taskCount }} {{ $t('follow.fc4b0d86') }}</span>
        <div class="cc-spacer" />
        <el-button size="small" text @click="rename(c)">{{ $t('follow.5df21f3d') }}</el-button>
        <el-button size="small" type="danger" text @click="remove(c)">{{ $t('follow.45ade9eb') }}</el-button>
      </div>
    </div>
  </el-dialog>
</template>

<style scoped>
.cc-create {
  display: flex;
  gap: 8px;
  margin-bottom: 14px;
}
.cc-loading {
  padding: 20px 0;
  text-align: center;
  font-size: 13px;
  color: var(--v2n-text-dim, #889);
}
.cc-list {
  display: flex;
  flex-direction: column;
  gap: 4px;
  max-height: 56vh;
  overflow-y: auto;
}
.cc-row {
  display: flex;
  align-items: center;
  gap: 10px;
  padding: 7px 8px;
  border-radius: 8px;
  min-width: 0;
}
.cc-row:hover {
  background: rgba(0, 0, 0, 0.03);
}
.cc-name {
  font-size: 13px;
  font-weight: 600;
  color: var(--v2n-text);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.cc-count {
  font-size: 12px;
  color: var(--v2n-text-dim, #889);
  white-space: nowrap;
}
.cc-spacer {
  flex: 1;
}
</style>
