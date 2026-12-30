import * as fn1 from './WorkbenchFns1'
import * as fn2 from './WorkbenchFns2'
import * as fn3 from './WorkbenchFns3'
import { init0, init1, init2, init3, init4, init5, init6, init7, init8, init9 } from './WorkbenchInit1'
import { init10, init11, init12, init13 } from './WorkbenchInit2'
import { canRegenTask } from '@/utils/taskQuickActions'
import type { WorkbenchCtx } from './WorkbenchCtx'

function bindFns0(ctx: WorkbenchCtx) {
  ctx.autoCheckFollowInBackground = fn1.autoCheckFollowInBackground.bind(null, ctx);
  ctx.goChanBack = fn1.goChanBack.bind(null, ctx);
  ctx.loadChannelBacklog = fn1.loadChannelBacklog.bind(null, ctx);
  ctx.onBlTplPickConfirm = fn1.onBlTplPickConfirm.bind(null, ctx);
  ctx.genFromBacklog = fn1.genFromBacklog.bind(null, ctx);
  ctx.skipBacklog = fn1.skipBacklog.bind(null, ctx);
  ctx.blFmtTime = fn1.blFmtTime.bind(null, ctx);
  ctx.enterBlBatch = fn1.enterBlBatch.bind(null, ctx);
  ctx.exitBlBatch = fn1.exitBlBatch.bind(null, ctx);
  ctx.toggleBlItem = fn1.toggleBlItem.bind(null, ctx);
  ctx.toggleBlBatchAll = fn1.toggleBlBatchAll.bind(null, ctx);
  ctx.blBatchGenerate = fn1.blBatchGenerate.bind(null, ctx);
  ctx.blBatchGenerateWith = fn1.blBatchGenerateWith.bind(null, ctx);
  ctx.blBatchSkip = fn1.blBatchSkip.bind(null, ctx);
  ctx.onBlRowClick = fn1.onBlRowClick.bind(null, ctx);
  ctx.closeBlCtxMenu = fn1.closeBlCtxMenu.bind(null, ctx);
  ctx.onBlRowContextMenu = fn1.onBlRowContextMenu.bind(null, ctx);
  ctx.onBlCtxCmd = fn1.onBlCtxCmd.bind(null, ctx);
  ctx.normalizePlatformFilter = fn1.normalizePlatformFilter.bind(null, ctx);
  ctx.refocusTrigger = fn1.refocusTrigger.bind(null, ctx);
  ctx.initWbKbd = fn1.initWbKbd.bind(null, ctx);
  ctx.onWbFilterKeyCapture = fn1.onWbFilterKeyCapture.bind(null, ctx);
  ctx.onWbTriggerKeydown = fn1.onWbTriggerKeydown.bind(null, ctx);
  ctx.closeStatusDd = fn1.closeStatusDd.bind(null, ctx);
  ctx.pickStatus = fn1.pickStatus.bind(null, ctx);
  ctx.onCoverError = fn1.onCoverError.bind(null, ctx);
  ctx.loadCategories = fn1.loadCategories.bind(null, ctx);
  ctx.onArchive = fn1.onArchive.bind(null, ctx);
  ctx.onMoveCategory = fn1.onMoveCategory.bind(null, ctx);
  ctx.onCatCommand = fn1.onCatCommand.bind(null, ctx);
  ctx.onCreateCategoryInline = fn1.onCreateCategoryInline.bind(null, ctx);
  ctx.onRenameCategory = fn1.onRenameCategory.bind(null, ctx);
  ctx.onDeleteCategory = fn1.onDeleteCategory.bind(null, ctx);
  ctx.loadCategoryCounts = fn1.loadCategoryCounts.bind(null, ctx);
  ctx.queryStateOf = fn1.queryStateOf.bind(null, ctx);
  ctx.syncQuery = fn1.syncQuery.bind(null, ctx);
  ctx.saveWbState = fn1.saveWbState.bind(null, ctx);
  ctx.applyQueryFiltersFromUrl = fn1.applyQueryFiltersFromUrl.bind(null, ctx);
  ctx.restoreWbScroll = fn2.restoreWbScroll.bind(null, ctx);
  ctx.onWbScroll = fn2.onWbScroll.bind(null, ctx);
  ctx.openGroup = fn2.openGroup.bind(null, ctx);
  ctx.closeGroup = fn2.closeGroup.bind(null, ctx);
  ctx.loadGroups = fn2.loadGroups.bind(null, ctx);
  ctx.onSelectManageRow = fn2.onSelectManageRow.bind(null, ctx);
  ctx.cardsOfLayer = fn2.cardsOfLayer.bind(null, ctx);
  ctx.onCreateGroupInline = fn2.onCreateGroupInline.bind(null, ctx);
  ctx.confirmManageCreate = fn2.confirmManageCreate.bind(null, ctx);
  ctx.onRenameGroup = fn2.onRenameGroup.bind(null, ctx);
  ctx.doomedGroupIds = fn2.doomedGroupIds.bind(null, ctx);
  ctx.noteCountWithin = fn2.noteCountWithin.bind(null, ctx);
  ctx.execGroupRemoval = fn2.execGroupRemoval.bind(null, ctx);
  ctx.onDisbandGroup = fn2.onDisbandGroup.bind(null, ctx);
  ctx.onDeleteGroup = fn2.onDeleteGroup.bind(null, ctx);
  ctx.autoGroupName = fn2.autoGroupName.bind(null, ctx);
  ctx.toggleExpand = fn2.toggleExpand.bind(null, ctx);
}

function bindFns1(ctx: WorkbenchCtx) {
  ctx.groupCountLabel = fn2.groupCountLabel.bind(null, ctx);
  ctx.visibleCountOf = fn2.visibleCountOf.bind(null, ctx);
  ctx.subGroupCountOf = fn2.subGroupCountOf.bind(null, ctx);
  ctx.cmpCard = fn2.cmpCard.bind(null, ctx);
  ctx.groupWithDescendantIds = fn2.groupWithDescendantIds.bind(null, ctx);
  ctx.openCardMenuFromDrag = fn2.openCardMenuFromDrag.bind(null, ctx);
  ctx.onKeydown = fn2.onKeydown.bind(null, ctx);
  ctx.subscribe = fn2.subscribe.bind(null, ctx);
  ctx.openAgg = fn2.openAgg.bind(null, ctx);
  ctx.onAggProgress = fn2.onAggProgress.bind(null, ctx);
  ctx.closeAgg = fn2.closeAgg.bind(null, ctx);
  ctx.closeStream = fn2.closeStream.bind(null, ctx);
  ctx.fetchTasksPage = fn2.fetchTasksPage.bind(null, ctx);
  ctx.fetchAllTasks = fn2.fetchAllTasks.bind(null, ctx);
  ctx.refresh = fn2.refresh.bind(null, ctx);
  ctx.onUrlInputClick = fn2.onUrlInputClick.bind(null, ctx);
  ctx.onUrlInputPaste = fn2.onUrlInputPaste.bind(null, ctx);
  ctx.onCreate = fn2.onCreate.bind(null, ctx);
  ctx.confirmFollow = fn2.confirmFollow.bind(null, ctx);
  ctx.createMany = fn2.createMany.bind(null, ctx);
  ctx.onRowActivate = fn2.onRowActivate.bind(null, ctx);
  ctx.onCardActivate = fn3.onCardActivate.bind(null, ctx);
  ctx.closeCardMenuForSelection = fn3.closeCardMenuForSelection.bind(null, ctx);
  ctx.closeBlankMenuForSelection = fn3.closeBlankMenuForSelection.bind(null, ctx);
  ctx.refreshAfterMenuToggle = fn3.refreshAfterMenuToggle.bind(null, ctx);
  ctx.closeBacklogMenuOnGlobal = fn3.closeBacklogMenuOnGlobal.bind(null, ctx);
  ctx.onRetry = fn3.onRetry.bind(null, ctx);
  ctx.onDelete = fn3.onDelete.bind(null, ctx);
  ctx.copySummary = fn3.copySummary.bind(null, ctx);
  ctx.onContinueTask = fn3.onContinueTask.bind(null, ctx);
  ctx.ctxQuickActions = fn3.ctxQuickActions.bind(null, ctx);
  ctx.open = fn3.open.bind(null, ctx);
  ctx.onAccountCmd = fn3.onAccountCmd.bind(null, ctx);
  ctx.onAiDataChanged = fn3.onAiDataChanged.bind(null, ctx);
  ctx.applyWbFilters = fn3.applyWbFilters.bind(null, ctx);
}

export function createWorkbenchRuntime(): WorkbenchCtx {
  const ctx = {} as unknown as WorkbenchCtx;
  ctx.canRegenTask = canRegenTask;
  bindFns0(ctx);
  bindFns1(ctx);
  init0(ctx);
  init1(ctx);
  init2(ctx);
  init3(ctx);
  init4(ctx);
  init5(ctx);
  init6(ctx);
  init7(ctx);
  init8(ctx);
  init9(ctx);
  init10(ctx);
  init11(ctx);
  init12(ctx);
  init13(ctx);
  return ctx;
}
