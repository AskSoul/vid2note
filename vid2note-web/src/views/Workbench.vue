<script lang="ts">
import { defineComponent, nextTick as vueNextTick } from 'vue'
import { createWorkbenchRuntime } from './WorkbenchRuntime'
import { blFmtDur } from '@/components/workbench/workbenchHelpers'
import WorkbenchTopbar from '@/components/WorkbenchTopbar.vue'
import TaskCard from '@/components/workbench/TaskCard.vue'
import { List, Grid, Postcard, Upload, Link, Delete, RefreshRight, FolderOpened, FolderRemove, Box, Collection, CollectionTag, FolderAdd, ArrowDown, Folder, Back, Search, Notebook, EditPen, Position, PriceTag, Operation, Check, Download, VideoPlay } from '@element-plus/icons-vue'
import { uiPrefs } from '@/stores/uiPrefs'
import { isTouch } from '@/composables/useDevice'
import { PLATFORM_LABELS } from '@/api/types'
import { withBack } from '@/utils/nav'
import LevelFilterPop from '@/components/LevelFilterPop.vue'
import UploadDialog from '@/components/UploadDialog.vue'
import BatchDownloadDialog from '@/components/BatchDownloadDialog.vue'
import TemplateSelect from '@/components/TemplateSelect.vue'
import FollowTemplatePickDialog from '@/components/FollowTemplatePickDialog.vue'
import FirstRunGuide from '@/components/FirstRunGuide.vue'
import DialogMaxBtn from '@/components/player/DialogMaxBtn.vue'
import DialogResizeHandles from '@/components/player/DialogResizeHandles.vue'
import ContextQuickBar from '@/components/ContextQuickBar.vue'
import RegenOptionsDialog from '@/components/RegenOptionsDialog.vue'
import { coverDirect, onCoverError as onFollowCoverError } from '@/api/follow'

export default defineComponent({
  components: { ArrowDown, BatchDownloadDialog, Box, Check, Collection, CollectionTag, ContextQuickBar, Delete, DialogMaxBtn, DialogResizeHandles, Download, EditPen, FirstRunGuide, Folder, FolderAdd, FolderOpened, FolderRemove, FollowTemplatePickDialog, Grid, LevelFilterPop, Link, List, Notebook, Operation, Position, Postcard, PriceTag, RefreshRight, RegenOptionsDialog, TaskCard, TemplateSelect, UploadDialog, VideoPlay, WorkbenchTopbar },
  setup() {
    const runtime = createWorkbenchRuntime()
    const wbNextTick = (cb: () => void) => { vueNextTick(cb) }
    return { ...runtime, ArrowDown, Back, BatchDownloadDialog, Box, Check, Collection, CollectionTag, ContextQuickBar, Delete, DialogMaxBtn, DialogResizeHandles, Download, EditPen, FirstRunGuide, Folder, FolderAdd, FolderOpened, FolderRemove, FollowTemplatePickDialog, Grid, LevelFilterPop, Link, List, Notebook, Operation, PLATFORM_LABELS, Position, Postcard, PriceTag, RefreshRight, RegenOptionsDialog, Search, TaskCard, TemplateSelect, Upload, UploadDialog, VideoPlay, WorkbenchTopbar, blFmtDur, coverDirect, isTouch, nextTick: wbNextTick, onFollowCoverError, uiPrefs, withBack }
  },
})
</script>

<template src="./Workbench.template.html"></template>

<style scoped src="./workbench.css"></style>
