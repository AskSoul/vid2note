package com.vid2note.task;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.vid2note.auth.LoginUser;
import com.vid2note.common.api.ResultCode;
import com.vid2note.common.exception.BizException;
import com.vid2note.common.util.AtomicFiles;
import com.vid2note.file.FileStorageService;
import com.vid2note.learn.SubtitleI18nService;
import com.vid2note.llm.LlmClient;
import com.vid2note.pipeline.SummaryPrompts;
import com.vid2note.task.dto.MapTranslationVO;
import com.vid2note.task.dto.SummaryTranslationVO;
import com.vid2note.task.dto.TranslationStateVO;
import com.vid2note.task.dto.TranslationSyncVO;
import com.vid2note.user.LanguageOptions;
import com.vid2note.user.ProviderService;
import com.vid2note.user.SettingsService;
import com.vid2note.user.UserProvider;
import com.vid2note.user.UserSetting;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 总结/导图翻译编排（#105 2026-12-29；#113 2026-12-29 分语言多版本）：
 * - 译文产物按目标语言分开：summary.trans.&lt;lang&gt;.md / map.trans.&lt;lang&gt;.json；translation.meta.json 按语言保存各自元数据；
 * - 有效语言对：若视频语言既非用户第一语言也非第二语言，则第二语言临时由视频语言替代；否则仍为第一/第二语言；
 *   有效版本 = 目标语言属于该语言对且不等于源内容实际语言，文件存在且源指纹有效；
 *   否则读时快照进历史（summary_trans_&lt;lang&gt;/map_trans_&lt;lang&gt;）并清理；
 * - 总结原文/译文块级增量同步（只翻译改动块，带邻近上下文；两侧都改过时冲突由前端弹窗选边或按自动同步设置），按语言版本独立计算；
 * - 导图翻译按节点文字数组翻译后回填原树，保证树结构/层级/隐藏锚点 t 不变；
 * - 旧单文件/旧单语言 meta 在读时幂等迁移为新格式，不丢译文/同步基线/时间戳。
 */
@Service
public class TaskTranslationService {

    private static final Logger log = LoggerFactory.getLogger(TaskTranslationService.class);

    private final VideoTaskMapper taskMapper;
    private final FileStorageService storage;
    private final ObjectMapper om;
    private final TaskHistoryService historyService;
    private final SettingsService settingsService;
    private final TranslationMetaStore metaStore;
    private final TranslationLlmSupport llmSupport;
    private final Set<String> guards = ConcurrentHashMap.newKeySet();
    private final Map<Long, VideoLangCache> videoLangCache = new ConcurrentHashMap<>();

    /** 视频语言检测缓存（cues.json 路径+mtime 失效，避免每次读状态重复解析文稿） */
    private record VideoLangCache(String path, long mtime, String lang) {
    }

    public TaskTranslationService(VideoTaskMapper taskMapper, FileStorageService storage, ObjectMapper om,
                                  TaskHistoryService historyService, SettingsService settingsService,
                                  ProviderService providerService, LlmClient llmClient) {
        this.taskMapper = taskMapper;
        this.storage = storage;
        this.om = om;
        this.historyService = historyService;
        this.settingsService = settingsService;
        this.metaStore = new TranslationMetaStore(om);
        this.llmSupport = new TranslationLlmSupport(om, settingsService, providerService, llmClient);
    }

    private record SummaryDiff(List<String> sourceBlocks, List<String> transBlocks,
                               boolean sourceChanged, boolean transChanged) {
    }

    private record SyncTexts(String sourceMd, String sourceRaw, String transMd) {
    }

    /** 同步目标打包（降低同步方法参数个数） */
    private record SyncTarget(VideoTask task, Path dir, MetaFile meta, String lang) {
    }

    /** 同步输入打包（降低同步方法参数个数） */
    private record SyncInput(SyncTarget target, SummaryMeta version, SummaryDiff diff, SyncTexts texts,
                             String firstLang) {
    }

    /** 当前用户第一/第二语言 */
    private record LangPair(String first, String second) {
        boolean contains(String lang) {
            return lang != null && (lang.equals(first) || lang.equals(second));
        }
    }

    private VideoTask ownTask(LoginUser user, long id) {
        VideoTask task = taskMapper.selectById(id);
        if (task == null || TaskStatus.DELETED.equals(task.getStatus())) {
            throw BizException.notFound("任务不存在");
        }
        if (!task.getUserId().equals(user.id())) {
            throw BizException.forbidden("无权访问该任务");
        }
        return task;
    }

    private static String now() {
        return LocalDateTime.now().withNano(0).toString();
    }

    /** 视频语言：优先从 cues.json 实时检测（与前端 detectVideoLang 同源），无文稿时回退 task.lang */
    private String videoLangOf(VideoTask task, Path dir) {
        Path cuesPath = dir.resolve("cues.json");
        if (Files.isRegularFile(cuesPath)) {
            try {
                long mtime = Files.getLastModifiedTime(cuesPath).toMillis();
                String path = cuesPath.toString();
                VideoLangCache cached = videoLangCache.get(task.getId());
                if (cached != null && cached.mtime() == mtime && cached.path().equals(path)) {
                    return cached.lang();
                }
                String detected = LanguageOptions.normalizeOrNull(SubtitleI18nService.detectLang(
                        TaskNoteReadSupport.readCues(om, path, task.getId())));
                String lang = detected != null ? detected : LanguageOptions.normalizeOrNull(task.getLang());
                if (videoLangCache.size() > 2000) {
                    videoLangCache.clear();
                }
                videoLangCache.put(task.getId(), new VideoLangCache(path, mtime, lang));
                return lang;
            } catch (IOException e) {
                log.debug("读取 cues 修改时间失败，回退任务语言: taskId={}", task.getId());
            }
        }
        return LanguageOptions.normalizeOrNull(task.getLang());
    }

    /** 当前任务实际语言对：视频语言既非第一也非第二时，第二语言临时由视频语言替代 */
    private LangPair languagePair(VideoTask task, Path dir) {
        UserSetting setting = settingsService.loadSetting(task.getUserId());
        String first = LanguageOptions.first(setting);
        String second = LanguageOptions.second(setting);
        String videoLang = videoLangOf(task, dir);
        if (videoLang != null && !videoLang.equals(first) && !videoLang.equals(second)) {
            second = videoLang;
        }
        return new LangPair(first, second);
    }

    private String summaryMdOf(Path dir) {
        String raw = metaStore.readText(dir.resolve("summary.md"));
        return raw == null ? null : SummaryPrompts.cleanSummaryOutput(raw);
    }

    private String summarySourceLangOf(Path dir) {
        return TranslationLanguageSupport.detect(summaryMdOf(dir));
    }

    private String mapSourceLangOf(Path dir) {
        String mapRaw = metaStore.readText(dir.resolve("map.json"));
        if (mapRaw == null || mapRaw.isBlank()) {
            return null;
        }
        try {
            JsonNode root = om.readTree(mapRaw);
            return root == null ? null : TranslationMapSupport.detectSourceLang(root);
        } catch (Exception e) {
            return null;
        }
    }

    private void archiveTranslation(long taskId, Path dir, Path file, String histType) {
        if (!Files.isRegularFile(file)) {
            return;
        }
        try {
            historyService.archiveHistory(taskId, histType, file.toString(), dir);
        } catch (Exception e) {
            log.warn("旧译文快照入历史失败（忽略）: {}", e.getMessage());
        }
    }

    /** 当前导图源指纹：优先 map.json 根 sourceCuesRev；旧导图回退 cues.json 哈希；导图缺失为 null */
    private String mapSourceRev(Path dir) {
        String mapRaw = metaStore.readText(dir.resolve("map.json"));
        if (mapRaw == null || mapRaw.isBlank()) {
            return null;
        }
        try {
            JsonNode root = om.readTree(mapRaw);
            String rev = root == null ? "" : root.path("sourceCuesRev").asText("");
            if (!rev.isBlank()) {
                return rev;
            }
        } catch (Exception e) {
            /* 非法 map 仍按 cues 指纹兜底 */
        }
        String cues = metaStore.readText(dir.resolve("cues.json"));
        return ContentRevision.of(cues == null ? "" : cues);
    }

    /* ==================== 状态与读时幂等清理 ==================== */

    /**
     * 读取并归一侧当前翻译状态（NoteVO 下发）：先幂等迁移旧格式，再按第一/第二语言、源内容实际语言与导图源指纹
     * 逐语言清理/快照历史失效版本；读侧副作用仅在检测到不匹配时触发一次。
     */
    public TranslationStateVO stateForTask(VideoTask task) {
        long taskId = task.getId();
        Path dir = storage.taskDir(task.getUserId(), taskId);
        LangPair pair = languagePair(task, dir);
        String summarySource = summarySourceLangOf(dir);
        String mapSource = mapSourceLangOf(dir);
        MetaFile meta = reconcile(taskId, dir, pair);
        Map<String, SummaryTranslationVO> summaryVersions =
                buildSummaryVersions(dir, meta.summary(), summaryMdOf(dir));
        Map<String, MapTranslationVO> mapVersions = buildMapVersions(taskId, dir, meta.map());
        SummaryTranslationVO legacySum = summaryVersions.get(pair.second());
        MapTranslationVO legacyMap = mapVersions.get(pair.second());
        return new TranslationStateVO(
                pair.second(), LanguageOptions.displayName(pair.second()), summarySource, mapSource,
                summaryVersions, mapVersions,
                legacySum == null ? null : legacySum.text(),
                legacySum == null ? null : legacySum.revision(),
                legacySum != null && legacySum.outOfSync(),
                legacySum != null && legacySum.sourceChanged(),
                legacySum != null && legacySum.transChanged(),
                legacySum != null && legacySum.bothChanged(),
                legacySum == null ? null : legacySum.sourceUpdatedAt(),
                legacySum == null ? null : legacySum.transUpdatedAt(),
                legacyMap == null ? null : legacyMap.tree(),
                legacyMap == null ? null : legacyMap.revision());
    }

    private Map<String, SummaryTranslationVO> buildSummaryVersions(Path dir, Map<String, SummaryMeta> metas,
                                                                   String summaryMd) {
        Map<String, SummaryTranslationVO> out = new LinkedHashMap<>();
        List<String> sourceHashes = TranslationSyncSupport.blockHashes(
                TranslationSyncSupport.splitBlocks(summaryMd == null ? "" : summaryMd));
        for (Map.Entry<String, SummaryMeta> e : metas.entrySet()) {
            String lang = e.getKey();
            String raw = metaStore.readText(dir.resolve(TranslationMetaStore.summaryFile(lang)));
            if (raw == null) {
                continue;
            }
            SummaryMeta sm = e.getValue();
            List<String> transHashes = TranslationSyncSupport.blockHashes(
                    TranslationSyncSupport.splitBlocks(raw));
            boolean sourceChanged = TranslationSyncSupport.changed(sourceHashes, sm.syncedSourceBlocks());
            boolean transChanged = TranslationSyncSupport.changed(transHashes, sm.syncedTransBlocks());
            out.put(lang, new SummaryTranslationVO(lang, LanguageOptions.displayName(lang), raw,
                    ContentRevision.of(raw), sourceChanged || transChanged, sourceChanged, transChanged,
                    sourceChanged && transChanged, sm.sourceUpdatedAt(), sm.transUpdatedAt()));
        }
        return out;
    }

    private Map<String, MapTranslationVO> buildMapVersions(long taskId, Path dir, Map<String, MapMeta> metas) {
        Map<String, MapTranslationVO> out = new LinkedHashMap<>();
        for (Map.Entry<String, MapMeta> e : metas.entrySet()) {
            String lang = e.getKey();
            String raw = metaStore.readText(dir.resolve(TranslationMetaStore.mapFile(lang)));
            if (raw == null) {
                continue;
            }
            try {
                Object tree = om.readTree(raw);
                out.put(lang, new MapTranslationVO(lang, LanguageOptions.displayName(lang), tree,
                        ContentRevision.of(raw), e.getValue().transUpdatedAt()));
            } catch (Exception ex) {
                log.warn("导图译文读取失败（忽略）: taskId={}, lang={}, {}", taskId, lang, ex.getMessage());
            }
        }
        return out;
    }

    /** 逐语言清理/失效：非法语言、等于源语言、文件缺失或导图指纹失效的版本先归档历史再删除 */
    private MetaFile reconcile(long taskId, Path dir, LangPair pair) {
        MetaFile meta = metaStore.readAndMigrate(dir);
        String summarySource = summarySourceLangOf(dir);
        String summaryMd = summaryMdOf(dir);
        Map<String, SummaryMeta> summaries = pruneSummaryVersions(taskId, dir, meta, pair,
                summarySource, summaryMd == null || summaryMd.isBlank());
        Map<String, MapMeta> maps = pruneMapVersions(taskId, dir, meta, pair,
                mapSourceLangOf(dir), mapSourceRev(dir));
        if (meta.summary().keySet().equals(summaries.keySet())
                && meta.map().keySet().equals(maps.keySet())) {
            return meta;
        }
        MetaFile next = new MetaFile(summaries, maps);
        metaStore.write(dir, next);
        return next;
    }

    private Map<String, SummaryMeta> pruneSummaryVersions(long taskId, Path dir, MetaFile meta, LangPair pair,
                                                          String sourceLang, boolean noSummary) {
        Map<String, SummaryMeta> kept = new LinkedHashMap<>();
        for (Map.Entry<String, SummaryMeta> e : meta.summary().entrySet()) {
            String lang = e.getKey();
            Path f = dir.resolve(TranslationMetaStore.summaryFile(lang));
            if (pair.contains(lang) && !lang.equals(sourceLang) && !noSummary && Files.isRegularFile(f)) {
                kept.put(lang, e.getValue());
            } else {
                archiveAndDelete(taskId, dir, f, "summary_trans_" + lang);
            }
        }
        return kept;
    }

    private Map<String, MapMeta> pruneMapVersions(long taskId, Path dir, MetaFile meta, LangPair pair,
                                                  String sourceLang, String curMapRev) {
        Map<String, MapMeta> kept = new LinkedHashMap<>();
        for (Map.Entry<String, MapMeta> e : meta.map().entrySet()) {
            String lang = e.getKey();
            Path f = dir.resolve(TranslationMetaStore.mapFile(lang));
            boolean valid = pair.contains(lang) && !lang.equals(sourceLang) && curMapRev != null
                    && curMapRev.equals(e.getValue().sourceCuesRev()) && Files.isRegularFile(f);
            if (valid) {
                kept.put(lang, e.getValue());
            } else {
                archiveAndDelete(taskId, dir, f, "map_trans_" + lang);
            }
        }
        return kept;
    }

    private void archiveAndDelete(long taskId, Path dir, Path f, String histType) {
        if (Files.isRegularFile(f)) {
            archiveTranslation(taskId, dir, f, histType);
            metaStore.deleteQuietly(f);
        }
    }

    /* ==================== 语言解析 ==================== */

    /** 显式 lang 必须是当前第一/第二语言；空/缺省按旧调用兼容返回第二语言 */
    private String resolveTranslateLang(String langParam, LangPair pair) {
        if (langParam == null || langParam.isBlank()) {
            return pair.second();
        }
        String lang = LanguageOptions.normalizeOrNull(langParam);
        if (lang == null || !pair.contains(lang)) {
            throw new BizException("翻译目标只能是第一语言或第二语言");
        }
        return lang;
    }

    /** 定位已有译文版本的语言：显式 lang 校验后使用；缺省按唯一有效版本，否则第二语言 */
    private String existingLang(String langParam, Set<String> languages, LangPair pair, String missingMsg) {
        String lang;
        if (langParam == null || langParam.isBlank()) {
            lang = languages.size() == 1 ? languages.iterator().next() : pair.second();
        } else {
            lang = resolveTranslateLang(langParam, pair);
        }
        if (!languages.contains(lang)) {
            throw new BizException(missingMsg);
        }
        return lang;
    }

    /* ==================== 总结翻译 ==================== */

    /** 翻译总结为第二语言（旧调用兼容：无 lang 默认第二语言） */
    public TranslationStateVO translateSummary(LoginUser user, long id) {
        return translateSummary(user, id, null);
    }

    /** 翻译总结为指定目标语言（同语言已缓存直接返回，不重复请求；目标==源语言直接返回状态不调用 LLM） */
    public TranslationStateVO translateSummary(LoginUser user, long id, String langParam) {
        VideoTask task = ownTask(user, id);
        Path dir = storage.taskDir(task.getUserId(), id);
        String raw = metaStore.readText(dir.resolve("summary.md"));
        if (raw == null || raw.isBlank()) {
            throw new BizException("缺少内容总结，无法翻译");
        }
        LangPair pair = languagePair(task, dir);
        String lang = resolveTranslateLang(langParam, pair);
        MetaFile meta = reconcile(id, dir, pair);
        String sourceMd = SummaryPrompts.cleanSummaryOutput(raw);
        if (lang.equals(TranslationLanguageSupport.detect(sourceMd))) {
            return stateForTask(task);
        }
        Path f = dir.resolve(TranslationMetaStore.summaryFile(lang));
        if (meta.summaryOf(lang) != null && Files.isRegularFile(f)) {
            return stateForTask(task);
        }
        if (!guards.add("s:" + id)) {
            throw new BizException("正在翻译中，请稍候");
        }
        try {
            llmSupport.ensureLlm(user);
            String transMd = llmSupport.translateMarkdown(user, sourceMd, new LangRule(lang, false));
            AtomicFiles.writeString(f, transMd);
            String at = now();
            SummaryMeta sm = new SummaryMeta(lang, ContentRevision.of(raw), ContentRevision.of(transMd), at, at,
                    new BlockBases(TranslationSyncSupport.blockHashes(TranslationSyncSupport.splitBlocks(sourceMd)),
                            TranslationSyncSupport.blockHashes(TranslationSyncSupport.splitBlocks(transMd))));
            metaStore.write(dir, meta.withSummaryMeta(sm));
            return stateForTask(task);
        } catch (IOException e) {
            throw new BizException("译文保存失败：" + e.getClass().getSimpleName());
        } finally {
            guards.remove("s:" + id);
        }
    }

    /** 保存总结译文编辑（旧调用兼容：无 lang 按唯一有效版本，否则第二语言） */
    public TranslationStateVO saveSummaryTranslation(LoginUser user, long id, String md, String baseRevision) {
        return saveSummaryTranslation(user, id, md, baseRevision, null);
    }

    /** 保存指定语言总结译文编辑（自动保存 + baseRevision 冲突保护）；只更新该语言版本 meta，不影响其他版本 */
    public TranslationStateVO saveSummaryTranslation(LoginUser user, long id, String md, String baseRevision,
                                                     String langParam) {
        VideoTask task = ownTask(user, id);
        if (md == null || md.isBlank()) {
            throw new BizException("译文内容不能为空");
        }
        if (md.length() > 200_000) {
            throw new BizException("译文内容超出长度上限");
        }
        Path dir = storage.taskDir(task.getUserId(), id);
        LangPair pair = languagePair(task, dir);
        MetaFile meta = reconcile(id, dir, pair);
        String lang = existingLang(langParam, meta.summary().keySet(), pair, "尚未翻译总结");
        Path f = dir.resolve(TranslationMetaStore.summaryFile(lang));
        SummaryMeta old = meta.summaryOf(lang);
        if (old == null || !Files.isRegularFile(f)) {
            throw new BizException("尚未翻译总结");
        }
        String current = metaStore.readText(f);
        if (baseRevision != null && !baseRevision.equals(ContentRevision.of(current == null ? "" : current))) {
            throw new BizException(ResultCode.CONFLICT, "译文已在其他位置修改，请刷新后重试");
        }
        try {
            AtomicFiles.writeString(f, md);
        } catch (IOException e) {
            throw new BizException("译文保存失败：" + e.getClass().getSimpleName());
        }
        SummaryMeta sm = new SummaryMeta(lang, old.sourceRevision(), ContentRevision.of(md),
                old.sourceUpdatedAt(), now(), old.synced());
        metaStore.write(dir, meta.withSummaryMeta(sm));
        return stateForTask(task);
    }

    /** 同步总结原文/译文（旧调用兼容：无 lang 按唯一有效版本，否则第二语言） */
    public TranslationSyncVO syncSummary(LoginUser user, long id, String sideParam) {
        return syncSummary(user, id, sideParam, null);
    }

    /** 同步指定语言版本的总结原文/译文：单侧改动增量翻译改动块；两侧都改需 side 或自动同步设置，否则返回 conflict */
    public TranslationSyncVO syncSummary(LoginUser user, long id, String sideParam, String langParam) {
        VideoTask task = ownTask(user, id);
        Path dir = storage.taskDir(task.getUserId(), id);
        LangPair pair = languagePair(task, dir);
        MetaFile meta = reconcile(id, dir, pair);
        String lang = existingLang(langParam, meta.summary().keySet(), pair, "尚未翻译总结");
        Path transPath = dir.resolve(TranslationMetaStore.summaryFile(lang));
        SummaryMeta version = meta.summaryOf(lang);
        if (version == null || !Files.isRegularFile(transPath)) {
            throw new BizException("尚未翻译总结");
        }
        String raw = metaStore.readText(dir.resolve("summary.md"));
        if (raw == null || raw.isBlank()) {
            throw new BizException("缺少内容总结，无法同步");
        }
        String sourceMd = SummaryPrompts.cleanSummaryOutput(raw);
        String transMd = metaStore.readText(transPath);
        SummaryDiff diff = diff(version, sourceMd, transMd == null ? "" : transMd);
        String sourceRev = ContentRevision.of(raw);
        if (!diff.sourceChanged() && !diff.transChanged()) {
            return new TranslationSyncVO(false, false, null, sourceMd, sourceRev, stateForTask(task));
        }
        String side = resolveSyncSide(user, version, diff, sideParam);
        if (side == null) {
            return new TranslationSyncVO(true, false, null, sourceMd, sourceRev, stateForTask(task));
        }
        if (!guards.add("s:" + id)) {
            throw new BizException("正在同步中，请稍候");
        }
        try {
            SyncInput in = new SyncInput(new SyncTarget(task, dir, meta, lang), version, diff,
                    new SyncTexts(sourceMd, raw, transMd), pair.first());
            if ("source".equals(side)) {
                return syncFromSource(user, in);
            }
            return syncFromTranslation(user, in);
        } finally {
            guards.remove("s:" + id);
        }
    }

    private SummaryDiff diff(SummaryMeta meta, String sourceMd, String transMd) {
        List<String> sb = TranslationSyncSupport.splitBlocks(sourceMd);
        List<String> tb = TranslationSyncSupport.splitBlocks(transMd);
        boolean sc = TranslationSyncSupport.changed(TranslationSyncSupport.blockHashes(sb), meta.syncedSourceBlocks());
        boolean tc = TranslationSyncSupport.changed(TranslationSyncSupport.blockHashes(tb), meta.syncedTransBlocks());
        return new SummaryDiff(sb, tb, sc, tc);
    }

    private String resolveSyncSide(LoginUser user, SummaryMeta meta, SummaryDiff diff, String sideParam) {
        if (sideParam != null && !sideParam.isBlank()) {
            String s = sideParam.trim().toLowerCase();
            if ("source".equals(s) || "translation".equals(s)) {
                return s;
            }
            throw new BizException("同步方向只能是 source 或 translation");
        }
        if (diff.sourceChanged() != diff.transChanged()) {
            return diff.sourceChanged() ? "source" : "translation";
        }
        UserSetting setting = settingsService.loadSetting(user.id());
        if (setting == null || setting.getTranslationAutoSync() == null || setting.getTranslationAutoSync() != 1) {
            return null;
        }
        String su = meta.sourceUpdatedAt(), tu = meta.transUpdatedAt();
        if (su == null || tu == null || su.equals(tu)) {
            return null;
        }
        return su.compareTo(tu) > 0 ? "source" : "translation";
    }

    private TranslationSyncVO syncFromSource(LoginUser user, SyncInput in) {
        Path dir = in.target().dir();
        String lang = in.target().lang();
        LangRule rule = new LangRule(lang, false);
        List<String> newTransBlocks = rebuildBlocks(user, in.version(), in.diff(), rule);
        String sourceMd = in.texts().sourceMd();
        String newTransMd = newTransBlocks == null
                ? llmSupport.translateMarkdown(user, sourceMd, rule)
                : TranslationSyncSupport.joinBlocks(newTransBlocks);
        Path transPath = dir.resolve(TranslationMetaStore.summaryFile(lang));
        String oldTransMd = in.texts().transMd();
        if (!newTransMd.equals(oldTransMd == null ? "" : oldTransMd)) {
            archiveTranslation(in.target().task().getId(), dir, transPath, "summary_trans_" + lang);
        }
        try {
            AtomicFiles.writeString(transPath, newTransMd);
        } catch (IOException e) {
            throw new BizException("译文保存失败：" + e.getClass().getSimpleName());
        }
        String at = now();
        List<String> sb = TranslationSyncSupport.splitBlocks(sourceMd);
        List<String> tb = TranslationSyncSupport.splitBlocks(newTransMd);
        SummaryMeta sm = new SummaryMeta(lang, ContentRevision.of(in.texts().sourceRaw()),
                ContentRevision.of(newTransMd), at, at,
                new BlockBases(TranslationSyncSupport.blockHashes(sb), TranslationSyncSupport.blockHashes(tb)));
        metaStore.write(dir, in.target().meta().withSummaryMeta(sm));
        return new TranslationSyncVO(false, true, "source", sourceMd,
                ContentRevision.of(in.texts().sourceRaw()), stateForTask(in.target().task()));
    }

    private TranslationSyncVO syncFromTranslation(LoginUser user, SyncInput in) {
        Path dir = in.target().dir();
        String lang = in.target().lang();
        String transMd = in.texts().transMd() == null ? "" : in.texts().transMd();
        String sourceLang = TranslationLanguageSupport.detect(in.texts().sourceMd());
        LangRule rule = new LangRule(sourceLang != null ? sourceLang : in.firstLang(), true);
        List<String> newSourceBlocks = rebuildBlocks(user, in.version(), in.diff(), rule);
        String newSourceMd = newSourceBlocks == null
                ? llmSupport.translateMarkdown(user, transMd, rule)
                : TranslationSyncSupport.joinBlocks(newSourceBlocks);
        boolean sourceChanged = !newSourceMd.equals(in.texts().sourceMd());
        if (sourceChanged) {
            writeSyncedSource(in, newSourceMd);
        }
        String at = now();
        List<String> sb = TranslationSyncSupport.splitBlocks(newSourceMd);
        List<String> tb = TranslationSyncSupport.splitBlocks(transMd);
        MetaFile next = in.target().meta().withSummaryMeta(new SummaryMeta(lang, ContentRevision.of(newSourceMd),
                ContentRevision.of(transMd), at, at,
                new BlockBases(TranslationSyncSupport.blockHashes(sb), TranslationSyncSupport.blockHashes(tb))));
        if (sourceChanged) {
            next = refreshOtherSourceTimes(next, lang, at);
        }
        metaStore.write(dir, next);
        return new TranslationSyncVO(false, true, "translation", newSourceMd,
                ContentRevision.of(newSourceMd), stateForTask(in.target().task()));
    }

    /** 译文回写原文：快照旧原文后写入并刷新总结指纹 */
    private void writeSyncedSource(SyncInput in, String newSourceMd) {
        Path dir = in.target().dir();
        try {
            historyService.archiveHistory(in.target().task().getId(), TaskArtifact.SUMMARY,
                    dir.resolve("summary.md").toString(), dir);
            AtomicFiles.writeString(dir.resolve("summary.md"), newSourceMd);
        } catch (IOException e) {
            throw new BizException("原文保存失败：" + e.getClass().getSimpleName());
        }
        ArtifactMetaSupport.writeSummaryMeta(dir, dir.resolve("cues.json").toString());
    }

    /** 原文被同步改写后，其他语言版本保留各自基线但刷新 sourceUpdatedAt，相对新原文进入待同步 */
    private MetaFile refreshOtherSourceTimes(MetaFile meta, String skipLang, String at) {
        Map<String, SummaryMeta> out = new LinkedHashMap<>();
        for (Map.Entry<String, SummaryMeta> e : meta.summary().entrySet()) {
            SummaryMeta sm = e.getValue();
            if (!e.getKey().equals(skipLang)) {
                sm = new SummaryMeta(sm.lang(), sm.sourceRevision(), sm.transRevision(),
                        at, sm.transUpdatedAt(), sm.synced());
            }
            out.put(e.getKey(), sm);
        }
        return new MetaFile(out, meta.map());
    }

    /** 按块复用未改内容、只翻译改动块；块数/基线不可对齐返回 null（调用方整篇翻译兜底） */
    private List<String> rebuildBlocks(LoginUser user, SummaryMeta sm, SummaryDiff diff, LangRule rule) {
        if (sm == null || sm.syncedSourceBlocks() == null || sm.syncedTransBlocks() == null) {
            return null;
        }
        List<String> sb = diff.sourceBlocks();
        List<String> tb = diff.transBlocks();
        List<String> baseS = sm.syncedSourceBlocks();
        List<String> baseT = sm.syncedTransBlocks();
        if (sb.size() != tb.size() || sb.size() != baseS.size() || tb.size() != baseT.size()) {
            return null;
        }
        List<String> out = new ArrayList<>(sb.size());
        for (int i = 0; i < sb.size(); i++) {
            boolean srcSame = ContentRevision.of(sb.get(i)).equals(baseS.get(i));
            boolean transSame = ContentRevision.of(tb.get(i)).equals(baseT.get(i));
            if (srcSame && transSame) {
                out.add(rule.backToSource() ? sb.get(i) : tb.get(i));
                continue;
            }
            String block = rule.backToSource() ? tb.get(i) : sb.get(i);
            String before = i > 0 ? sb.get(i - 1) : null;
            String after = i + 1 < sb.size() ? sb.get(i + 1) : null;
            out.add(llmSupport.translateBlock(user, block, before, after, rule));
        }
        return out;
    }

    /* ==================== 导图翻译 ==================== */

    /** 翻译导图为第二语言（旧调用兼容：无 lang 默认第二语言） */
    public TranslationStateVO translateMap(LoginUser user, long id) {
        return translateMap(user, id, null);
    }

    /** 翻译导图为指定目标语言（节点文字全翻、树结构/层级/t 不变；同语言已缓存直接返回，目标==源语言直接返回） */
    public TranslationStateVO translateMap(LoginUser user, long id, String langParam) {
        VideoTask task = ownTask(user, id);
        Path dir = storage.taskDir(task.getUserId(), id);
        String mapRaw = metaStore.readText(dir.resolve("map.json"));
        if (mapRaw == null || mapRaw.isBlank()) {
            throw new BizException("缺少导图，无法翻译");
        }
        JsonNode root;
        try {
            root = om.readTree(mapRaw);
        } catch (Exception e) {
            throw new BizException("导图内容无效，无法翻译");
        }
        LangPair pair = languagePair(task, dir);
        String lang = resolveTranslateLang(langParam, pair);
        MetaFile meta = reconcile(id, dir, pair);
        if (lang.equals(TranslationMapSupport.detectSourceLang(root))) {
            return stateForTask(task);
        }
        Path f = dir.resolve(TranslationMetaStore.mapFile(lang));
        if (meta.mapOf(lang) != null && Files.isRegularFile(f)) {
            return stateForTask(task);
        }
        if (!guards.add("m:" + id)) {
            throw new BizException("正在翻译中，请稍候");
        }
        try {
            llmSupport.ensureLlm(user);
            String sourceRev = mapSourceRev(dir);
            String translatedJson = llmSupport.translateMapTree(user, root, lang);
            AtomicFiles.writeString(f, translatedJson);
            MapMeta mm = new MapMeta(lang, sourceRev, ContentRevision.of(translatedJson), now());
            metaStore.write(dir, meta.withMapMeta(mm));
            return stateForTask(task);
        } catch (IOException e) {
            throw new BizException("导图译文保存失败：" + e.getClass().getSimpleName());
        } finally {
            guards.remove("m:" + id);
        }
    }

    /* ==================== 失效钩子（重生成/编辑） ==================== */

    /** 重生成提交后失效关联译文：重生成总结清全部总结译文；重生成导图/文稿清全部导图译文（旧译文先入历史） */
    public void invalidateForRegen(long taskId, Set<String> want) {
        VideoTask task = taskMapper.selectById(taskId);
        if (task == null) {
            return;
        }
        Path dir = storage.taskDir(task.getUserId(), taskId);
        MetaFile meta = metaStore.readAndMigrate(dir);
        boolean changed = false;
        if (want.contains(TaskRegenSupport.SUMMARY) && !meta.summary().isEmpty()) {
            clearAll(taskId, dir, meta.summary().keySet(), "summary_trans_", true);
            meta = meta.withoutAllSummary();
            changed = true;
        }
        if ((want.contains(TaskRegenSupport.MINDMAP) || want.contains(TaskRegenSupport.TRANSCRIPT))
                && !meta.map().isEmpty()) {
            clearAll(taskId, dir, meta.map().keySet(), "map_trans_", false);
            meta = meta.withoutAllMap();
            changed = true;
        }
        if (changed) {
            metaStore.write(dir, meta);
        }
    }

    private void clearAll(long taskId, Path dir, Set<String> langs, String prefix, boolean summary) {
        for (String lang : List.copyOf(langs)) {
            Path f = dir.resolve(summary ? TranslationMetaStore.summaryFile(lang) : TranslationMetaStore.mapFile(lang));
            archiveTranslation(taskId, dir, f, prefix + lang);
            metaStore.deleteQuietly(f);
        }
    }

    /** 总结原文编辑保存后：更新所有总结译文版本的原文最后修改时间（保留各自同步基线，使前端出现同步图标） */
    public TranslationStateVO afterSummaryEdited(VideoTask task, Path dir) {
        MetaFile meta = metaStore.readAndMigrate(dir);
        if (!meta.summary().isEmpty()) {
            String at = now();
            Map<String, SummaryMeta> out = new LinkedHashMap<>();
            for (Map.Entry<String, SummaryMeta> e : meta.summary().entrySet()) {
                SummaryMeta sm = e.getValue();
                out.put(e.getKey(), new SummaryMeta(sm.lang(), sm.sourceRevision(), sm.transRevision(),
                        at, sm.transUpdatedAt(), sm.synced()));
            }
            metaStore.write(dir, new MetaFile(out, meta.map()));
        }
        return stateForTask(task);
    }

    /** 文稿编辑保存改变 cues：全部导图译文源指纹失效 → 快照历史并清理 */
    public void onCuesEdited(long taskId, long userId) {
        Path dir = storage.taskDir(userId, taskId);
        MetaFile meta = metaStore.readAndMigrate(dir);
        if (meta.map().isEmpty()) {
            return;
        }
        clearAll(taskId, dir, meta.map().keySet(), "map_trans_", false);
        metaStore.write(dir, meta.withoutAllMap());
    }
}
