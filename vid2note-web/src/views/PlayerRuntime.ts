import * as fn1 from './PlayerFns1'
import * as fn2 from './PlayerFns2'
import * as fn3 from './PlayerFns3'
import { init0, init1, init2, init3, init4, init5, init6, init7, init8, init9, init10 } from './PlayerInit1'
import { init11, init12, init13, init14, init15, init16 } from './PlayerInit2'
import { initTranslation } from './PlayerTranslation'
import type { PlayerCtx } from './PlayerTypes'

function bindFns0(ctx: PlayerCtx) {
  ctx.backToWorkbench = fn1.backToWorkbench.bind(null, ctx);
  ctx.loadSubtitleI18n = fn1.loadSubtitleI18n.bind(null, ctx);
  ctx.armI18nPoll = fn1.armI18nPoll.bind(null, ctx);
  ctx.stopI18nPoll = fn1.stopI18nPoll.bind(null, ctx);
  ctx.ensureSubLang = fn1.ensureSubLang.bind(null, ctx);
  ctx.ensureNeededLangs = fn1.ensureNeededLangs.bind(null, ctx);
  ctx.subTextOf = fn1.subTextOf.bind(null, ctx);
  ctx.buildPipSubs = fn1.buildPipSubs.bind(null, ctx);
  ctx.onDictPlay = fn1.onDictPlay.bind(null, ctx);
  ctx.loadIpa = fn1.loadIpa.bind(null, ctx);
  ctx.loadLearnData = fn1.loadLearnData.bind(null, ctx);
  ctx.onSentAction = fn1.onSentAction.bind(null, ctx);
  ctx.doToggleFav = fn1.doToggleFav.bind(null, ctx);
  ctx.copySentence = fn1.copySentence.bind(null, ctx);
  ctx.onNoteSaved = fn1.onNoteSaved.bind(null, ctx);
  ctx.onFavToggled = fn1.onFavToggled.bind(null, ctx);
  ctx.onEditSentence = fn1.onEditSentence.bind(null, ctx);
  ctx.onEditTranslation = fn1.onEditTranslation.bind(null, ctx);
  ctx.genVocab = fn1.genVocab.bind(null, ctx);
  ctx.onToolView = fn1.onToolView.bind(null, ctx);
  ctx.onToolExplain = fn1.onToolExplain.bind(null, ctx);
  ctx.exitTransPick = fn1.exitTransPick.bind(null, ctx);
  ctx.onTransPick = fn1.onTransPick.bind(null, ctx);
  ctx.onToolEdit = fn1.onToolEdit.bind(null, ctx);
  ctx.onOverlayAction = fn1.onOverlayAction.bind(null, ctx);
  ctx.clearRepeatPause = fn1.clearRepeatPause.bind(null, ctx);
  ctx.currentSentenceIdx = fn1.currentSentenceIdx.bind(null, ctx);
  ctx.seekSentence = fn1.seekSentence.bind(null, ctx);
  ctx.learnPrev = fn1.learnPrev.bind(null, ctx);
  ctx.learnNext = fn1.learnNext.bind(null, ctx);
  ctx.toggleSentenceRepeat = fn1.toggleSentenceRepeat.bind(null, ctx);
  ctx.onDualToggleClick = fn1.onDualToggleClick.bind(null, ctx);
  ctx.toggleMask = fn1.toggleMask.bind(null, ctx);
  ctx.toggleAb = fn1.toggleAb.bind(null, ctx);
  ctx.openAbPanel = fn1.openAbPanel.bind(null, ctx);
  ctx.clearAbRange = fn1.clearAbRange.bind(null, ctx);
  ctx.onAbApplied = fn1.onAbApplied.bind(null, ctx);
  ctx.popupPos = fn1.popupPos.bind(null, ctx);
  ctx.tokenRectOf = fn1.tokenRectOf.bind(null, ctx);
  ctx.detachLookupToken = fn1.detachLookupToken.bind(null, ctx);
  ctx.closeLookup = fn1.closeLookup.bind(null, ctx);
  ctx.onPopupZoneEnter = fn1.onPopupZoneEnter.bind(null, ctx);
  ctx.onPopupZoneLeave = fn1.onPopupZoneLeave.bind(null, ctx);
  ctx.armLookupClose = fn1.armLookupClose.bind(null, ctx);
  ctx.cancelLookupClose = fn1.cancelLookupClose.bind(null, ctx);
  ctx.onLookup = fn1.onLookup.bind(null, ctx);
  ctx.acquirePauseLease = fn1.acquirePauseLease.bind(null, ctx);
  ctx.flushPendingPauseLease = fn1.flushPendingPauseLease.bind(null, ctx);
  ctx.releasePauseLease = fn1.releasePauseLease.bind(null, ctx);
  ctx.resetPauseLeases = fn1.resetPauseLeases.bind(null, ctx);
  ctx.onMediaPause = fn2.onMediaPause.bind(null, ctx);
  ctx.loadLayout = fn2.loadLayout.bind(null, ctx);
  ctx.persistLayout = fn2.persistLayout.bind(null, ctx);
  ctx.saveLayoutAsDefault = fn2.saveLayoutAsDefault.bind(null, ctx);
  ctx.cancelLayoutEdit = fn2.cancelLayoutEdit.bind(null, ctx);
}

function bindFns1(ctx: PlayerCtx) {
  ctx.resetToDefaultInEdit = fn2.resetToDefaultInEdit.bind(null, ctx);
  ctx.resetLayout = fn2.resetLayout.bind(null, ctx);
  ctx.onDragStart = fn2.onDragStart.bind(null, ctx);
  ctx.onDragEnd = fn2.onDragEnd.bind(null, ctx);
  ctx.isDropTarget = fn2.isDropTarget.bind(null, ctx);
  ctx.onDropTo = fn2.onDropTo.bind(null, ctx);
  ctx.startV = fn2.startV.bind(null, ctx);
  ctx.startH = fn2.startH.bind(null, ctx);
  ctx.onViewportResize = fn2.onViewportResize.bind(null, ctx);
  ctx.measureSumHead = fn2.measureSumHead.bind(null, ctx);
  ctx.setSumPanelRef = fn2.setSumPanelRef.bind(null, ctx);
  ctx.onWide = fn2.onWide.bind(null, ctx);
  ctx.toggleWideMode = fn2.toggleWideMode.bind(null, ctx);
  ctx.onSumSeek = fn2.onSumSeek.bind(null, ctx);
  ctx.startSumEdit = fn2.startSumEdit.bind(null, ctx);
  ctx.onSumEditSaved = fn2.onSumEditSaved.bind(null, ctx);
  ctx.finishSumEdit = fn2.finishSumEdit.bind(null, ctx);
  ctx.onHistRestored = fn2.onHistRestored.bind(null, ctx);
  ctx.regenerating = fn2.regenerating.bind(null, ctx);
  ctx.askRegen = fn2.askRegen.bind(null, ctx);
  ctx.onRegenDialogConfirm = fn2.onRegenDialogConfirm.bind(null, ctx);
  ctx.startRegen = fn2.startRegen.bind(null, ctx);
  ctx.pollRegen = fn2.pollRegen.bind(null, ctx);
  ctx.stopRegenWatch = fn2.stopRegenWatch.bind(null, ctx);
  ctx.isEnglishCues = fn2.isEnglishCues.bind(null, ctx);
  ctx.maybeGenChunks = fn2.maybeGenChunks.bind(null, ctx);
  ctx.fillFromHistory = fn2.fillFromHistory.bind(null, ctx);
  ctx.refreshNote = fn2.refreshNote.bind(null, ctx);
  ctx.activeCueIdxAt = fn2.activeCueIdxAt.bind(null, ctx);
  ctx.reportWatchNow = fn2.reportWatchNow.bind(null, ctx);
  ctx.onHistTick = fn2.onHistTick.bind(null, ctx);
  ctx.onWatchPause = fn2.onWatchPause.bind(null, ctx);
  ctx.onWatchEnded = fn2.onWatchEnded.bind(null, ctx);
  ctx.onTimeUpdate = fn3.onTimeUpdate.bind(null, ctx);
  ctx.onPanelSeek = fn3.onPanelSeek.bind(null, ctx);
  ctx.onSelect = fn3.onSelect.bind(null, ctx);
  ctx.onPrevCue = fn3.onPrevCue.bind(null, ctx);
  ctx.onNextCue = fn3.onNextCue.bind(null, ctx);
  ctx.currentSentOrder = fn3.currentSentOrder.bind(null, ctx);
  ctx.dispatchShortcut = fn3.dispatchShortcut.bind(null, ctx);
  ctx.onKeydown = fn3.onKeydown.bind(null, ctx);
  ctx.fmtPublished = fn3.fmtPublished.bind(null, ctx);
  ctx.switchTab = fn3.switchTab.bind(null, ctx);
  ctx.clampLayoutToViewport = fn3.clampLayoutToViewport.bind(null, ctx);
  ctx.onVisChange = fn3.onVisChange.bind(null, ctx);
  ctx.onPageFsChange = fn3.onPageFsChange.bind(null, ctx);
  ctx.closePlayerMenu = fn3.closePlayerMenu.bind(null, ctx);
  ctx.loadMenuCategories = fn3.loadMenuCategories.bind(null, ctx);
  ctx.refreshTaskMeta = fn3.refreshTaskMeta.bind(null, ctx);
  ctx.onMenuArchive = fn3.onMenuArchive.bind(null, ctx);
  ctx.onMenuSetCategory = fn3.onMenuSetCategory.bind(null, ctx);
  ctx.onMenuNewCategory = fn3.onMenuNewCategory.bind(null, ctx);
  ctx.onCreateCategoryInline = fn3.onCreateCategoryInline.bind(null, ctx);
  ctx.onRenameCategory = fn3.onRenameCategory.bind(null, ctx);
}

function bindFns2(ctx: PlayerCtx) {
  ctx.onDeleteCategory = fn3.onDeleteCategory.bind(null, ctx);
  ctx.toggleMoveExpand = fn3.toggleMoveExpand.bind(null, ctx);
  ctx.openMoveDialog = fn3.openMoveDialog.bind(null, ctx);
  ctx.pickMoveTarget = fn3.pickMoveTarget.bind(null, ctx);
  ctx.confirmMove = fn3.confirmMove.bind(null, ctx);
  ctx.onPlayerPointerDown = fn3.onPlayerPointerDown.bind(null, ctx);
  ctx.onPlayerMenuScroll = fn3.onPlayerMenuScroll.bind(null, ctx);
  ctx.onPlayerCtxGlobalClose = fn3.onPlayerCtxGlobalClose.bind(null, ctx);
  ctx.onPlayerContextMenu = fn3.onPlayerContextMenu.bind(null, ctx);
}

export function createPlayerRuntime(): PlayerCtx {
  const ctx = {} as unknown as PlayerCtx;
  bindFns0(ctx);
  bindFns1(ctx);
  bindFns2(ctx);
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
  init14(ctx);
  init15(ctx);
  init16(ctx);
  initTranslation(ctx);
  return ctx;
}
