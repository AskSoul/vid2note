package com.vid2note.learn;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.vid2note.auth.LoginUser;
import com.vid2note.common.api.Result;
import com.vid2note.common.api.ResultCode;
import com.vid2note.learn.dto.AbVO;
import com.vid2note.learn.dto.DictVO;
import com.vid2note.learn.dto.ExplainReq;
import com.vid2note.learn.dto.SubtitleI18nSaveReq;
import com.vid2note.learn.dto.LookupReq;
import com.vid2note.learn.dto.SaveAbReq;
import com.vid2note.learn.dto.SaveSentNoteReq;
import com.vid2note.learn.dto.SentFavVO;
import com.vid2note.learn.dto.SentNoteVO;
import com.vid2note.learn.dto.SubtitleTranslateReq;
import com.vid2note.learn.dto.ToggleFavReq;
import com.vid2note.learn.dto.WordSaveReq;
import com.vid2note.learn.dto.WordVO;
import com.vid2note.learn.dto.WordbookOrderReq;
import com.vid2note.learn.dto.WordbookSaveReq;
import com.vid2note.learn.dto.WordbookVO;
import com.vid2note.task.TaskService;
import com.vid2note.task.dto.NoteSummaryVO;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.format.DateTimeFormatter;
import java.util.List;

/** 语言学习模式：查词 + AB 复读历史 + 句子收藏/笔记 + AI 讲解 + 生词本 + 视频词汇表 */
@RestController
@RequestMapping("/api/learn")
public class LearnController {

    private static final DateTimeFormatter TS = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    /** 每任务 AB 历史保留条数 */
    private static final int MAX_AB_PER_TASK = 50;

    private final DictService dictService;
    private final LearnAbHistoryMapper abMapper;
    private final TaskService taskService;
    private final LearnSentService sentService;
    private final VocabService vocabService;
    private final WordbookService wordbookService;
    private final SubtitleI18nService subtitleI18nService;
    private final SentIpaService sentIpaService;

    public LearnController(DictService dictService, LearnAbHistoryMapper abMapper, TaskService taskService,
                           LearnSentService sentService, VocabService vocabService, WordbookService wordbookService,
                           SubtitleI18nService subtitleI18nService, SentIpaService sentIpaService) {
        this.dictService = dictService;
        this.abMapper = abMapper;
        this.taskService = taskService;
        this.sentService = sentService;
        this.vocabService = vocabService;
        this.wordbookService = wordbookService;
        this.subtitleI18nService = subtitleI18nService;
        this.sentIpaService = sentIpaService;
    }

    @PostMapping("/lookup")
    public Result<DictVO> lookup(@AuthenticationPrincipal LoginUser user, @RequestBody LookupReq req) {
        Long taskId = req == null ? null : req.taskId();
        if (taskId != null) {
            taskService.readableTask(user, taskId); // 归属或平台内容可读（C 端素材库）
        }
        return Result.ok(dictService.lookup(user.id(), req == null ? null : req.word(),
                req == null ? null : req.context(), taskId, req == null ? null : req.lang()));
    }

    /** 视频预生成词汇表（未生成返回空对象数据；试看模式屏蔽全文=后端闸门） */
    @GetMapping("/vocab")
    public Result<VocabService.VocabVO> vocab(@AuthenticationPrincipal LoginUser user, @RequestParam long taskId) {
        TaskService.ReadAccess ra = taskService.readAccess(user, taskId);
        if (ra.platform() && !ra.full()) {
            return Result.ok(null);
        }
        return Result.ok(vocabService.vocabOf(taskId));
    }

    /** 整句 IPA（按句拼接词级音标，缺词省略；首访同步生成并缓存；试看模式屏蔽同 vocab 口径） */
    @GetMapping("/ipa")
    public Result<SentIpaService.IpaVO> ipa(@AuthenticationPrincipal LoginUser user, @RequestParam long taskId) {
        TaskService.ReadAccess ra = taskService.readAccess(user, taskId);
        if (ra.platform() && !ra.full()) {
            return Result.ok(null);
        }
        return Result.ok(sentIpaService.ipaOf(taskId));
    }

    // ================= 双语字幕译文 =================

    /** 字幕译文状态：视频语言 + 已缓存译文（zh/en）+ 翻译中标志；试看模式只回语言状态、屏蔽译文全文 */
    @GetMapping("/subtitle-i18n")
    public Result<SubtitleI18nService.SubtitleI18nVO> subtitleI18n(@AuthenticationPrincipal LoginUser user,
                                                                   @RequestParam long taskId) {
        TaskService.ReadAccess ra = taskService.readAccess(user, taskId);
        SubtitleI18nService.SubtitleI18nVO vo = subtitleI18nService.state(taskId);
        if (ra.platform() && !ra.full()) {
            return Result.ok(new SubtitleI18nService.SubtitleI18nVO(vo.videoLang(), null, null,
                    vo.translatingZh(), vo.translatingEn(), vo.error()));
        }
        return Result.ok(vo);
    }

    /** 发起字幕译文翻译（异步，幂等；前端轮询 GET /subtitle-i18n 取进度与结果）。
     *  权限（2026-11-16 修复买家开双语报「无权访问该任务」）：原 getOwned=仅属主，但译文是
     *  **任务级共享缓存产物**（cues-i18n.json，译一次全平台复用）——买家对平台已上架内容在
     *  full 权限（未过期）内也可触发；过期试看态拒绝（看不到正文，译了无用且费额度）；
     *  人工编辑译文（PUT）仍属主/员工专属（共享内容写操作）。 */
    @PostMapping("/subtitle-i18n")
    public Result<Void> translateSubtitle(@AuthenticationPrincipal LoginUser user,
                                          @RequestBody SubtitleTranslateReq req) {
        TaskService.ReadAccess ra = taskService.readAccess(user, req.taskId());
        // platform=true 表示「他人名下的平台已上架任务」；full=false=过期仅试看 → 拒绝
        if (ra.platform() && !ra.full()) {
            throw com.vid2note.common.exception.BizException.forbidden("会员已过期，仅可试看，双语译文不可用");
        }
        subtitleI18nService.startTranslate(user.id(), req.taskId(), req.lang());
        return Result.ok(null);
    }

    /** 保存人工编辑后的字幕译文（该语言整表覆盖写回 cues-i18n.json；翻译进行中会被拒绝） */
    @PutMapping("/subtitle-i18n")
    public Result<Void> saveSubtitleI18n(@AuthenticationPrincipal LoginUser user,
                                         @RequestBody SubtitleI18nSaveReq req) {
        taskService.getOwned(user, req.taskId());
        subtitleI18nService.saveLang(req.taskId(), req.lang(), req.cues());
        return Result.ok(null);
    }

    // ================= 句子收藏 =================

    @PostMapping("/sent/fav")
    public Result<Boolean> toggleFav(@AuthenticationPrincipal LoginUser user, @RequestBody ToggleFavReq req) {
        return Result.ok(sentService.toggleFav(user.id(), req.taskId(), req.sentIdx()));
    }

    @GetMapping("/sent/favs")
    public Result<List<SentFavVO>> favs(@AuthenticationPrincipal LoginUser user, @RequestParam long taskId) {
        taskService.readableTask(user, taskId); // 个人数据按 userId 隔离：平台可学任务（含买家）即可读写
        
        return Result.ok(sentService.listFavs(user.id(), taskId));
    }

    // ================= 句子笔记 =================

    @GetMapping("/sent/notes")
    public Result<List<SentNoteVO>> notes(@AuthenticationPrincipal LoginUser user, @RequestParam long taskId) {
        taskService.readableTask(user, taskId);
        
        return Result.ok(sentService.listNotes(user.id(), taskId));
    }

    @PutMapping("/sent/note")
    public Result<SentNoteVO> saveNote(@AuthenticationPrincipal LoginUser user, @RequestBody SaveSentNoteReq req) {
        return Result.ok(sentService.saveNote(user.id(), req.taskId(), req.sentIdx(), req.content()));
    }

    // ================= AI 讲解 =================

    @PostMapping("/sent/explain")
    public Result<String> explain(@AuthenticationPrincipal LoginUser user, @RequestBody ExplainReq req) {
        return Result.ok(sentService.explain(user.id(), req));
    }

    // ================= 首页「笔记」聚合（以视频为单位） =================

    @GetMapping("/notes/summary")
    public Result<List<NoteSummaryVO>> noteSummaries(@AuthenticationPrincipal LoginUser user) {
        return Result.ok(sentService.noteSummaries(user.id()));
    }

    // ================= 生词本（多本管理） =================

    /** 生词本列表（含词数+封面预览词），首次访问自动建「默认生词本」并选中 */
    @GetMapping("/wordbooks")
    public Result<List<WordbookVO>> wordbooks(@AuthenticationPrincipal LoginUser user) {
        return Result.ok(wordbookService.list(user.id()));
    }

    @PostMapping("/wordbooks")
    public Result<WordbookVO> createWordbook(@AuthenticationPrincipal LoginUser user,
                                             @RequestBody WordbookSaveReq req) {
        return Result.ok(wordbookService.create(user.id(), req == null ? null : req.name()));
    }

    @PutMapping("/wordbooks/{id}")
    public Result<WordbookVO> renameWordbook(@AuthenticationPrincipal LoginUser user, @PathVariable long id,
                                             @RequestBody WordbookSaveReq req) {
        return Result.ok(wordbookService.rename(user.id(), id, req == null ? null : req.name()));
    }

    @DeleteMapping("/wordbooks/{id}")
    public Result<Void> deleteWordbook(@AuthenticationPrincipal LoginUser user, @PathVariable long id) {
        wordbookService.delete(user.id(), id);
        return Result.ok();
    }

    /** 选为当前收词本（查词收藏的生词进这本） */
    @PostMapping("/wordbooks/{id}/select")
    public Result<Void> selectWordbook(@AuthenticationPrincipal LoginUser user, @PathVariable long id) {
        wordbookService.select(user.id(), id);
        return Result.ok();
    }

    /** 封面拖拽排序：items=按新顺序排列的生词本 id */
    @PutMapping("/wordbooks/order")
    public Result<Void> orderWordbooks(@AuthenticationPrincipal LoginUser user,
                                       @RequestBody WordbookOrderReq req) {
        wordbookService.saveOrder(user.id(), req == null ? null : req.items());
        return Result.ok();
    }

    // ================= 生词 =================

    @PostMapping("/words")
    public Result<WordVO> saveWord(@AuthenticationPrincipal LoginUser user, @RequestBody WordSaveReq req) {
        return Result.ok(sentService.saveWord(user.id(), req));
    }

    /** 生词列表：bookId=只看该本；current=true=只看当前收词本（查词收藏去重用）；都缺省=跨全部生词本 */
    @GetMapping("/words")
    public Result<List<WordVO>> words(@AuthenticationPrincipal LoginUser user,
                                      @RequestParam(required = false) String query,
                                      @RequestParam(required = false) Long bookId,
                                      @RequestParam(required = false) Boolean current) {
        Long scope = bookId;
        if (current != null && current) {
            scope = wordbookService.currentBookId(user.id());
        }
        return Result.ok(sentService.listWords(user.id(), query, scope));
    }

    @DeleteMapping("/words/{id}")
    public Result<Void> deleteWord(@AuthenticationPrincipal LoginUser user, @PathVariable long id) {
        sentService.deleteWord(user.id(), id);
        return Result.ok();
    }

    // ================= AB 复读历史 =================

    @GetMapping("/ab")
    public Result<List<AbVO>> abHistory(@AuthenticationPrincipal LoginUser user,
                                        @RequestParam long taskId) {
        taskService.getOwned(user, taskId);
        return Result.ok(abMapper.selectList(new LambdaQueryWrapper<LearnAbHistory>()
                        .eq(LearnAbHistory::getUserId, user.id())
                        .eq(LearnAbHistory::getTaskId, taskId)
                        .orderByDesc(LearnAbHistory::getId)
                        .last("LIMIT " + MAX_AB_PER_TASK))
                .stream()
                .map(r -> new AbVO(r.getId(), r.getTaskId(), r.gettStart(), r.gettEnd(),
                        r.getCreatedAt() == null ? "" : r.getCreatedAt().format(TS)))
                .toList());
    }

    @PostMapping("/ab")
    public Result<AbVO> saveAb(@AuthenticationPrincipal LoginUser user, @RequestBody SaveAbReq req) {
        taskService.getOwned(user, req.taskId());
        if (req.start() < 0 || req.end() <= req.start()) {
            return Result.fail(ResultCode.BAD_REQUEST, "AB 区间无效（需 A < B）");
        }
        LearnAbHistory row = new LearnAbHistory();
        row.setUserId(user.id());
        row.setTaskId(req.taskId());
        row.settStart(req.start());
        row.settEnd(req.end());
        abMapper.insert(row);
        abMapper.trimOld(user.id(), req.taskId(), MAX_AB_PER_TASK);
        return Result.ok(new AbVO(row.getId(), row.getTaskId(), row.gettStart(), row.gettEnd(), ""));
    }

    @DeleteMapping("/ab/{id}")
    public Result<Void> deleteAb(@AuthenticationPrincipal LoginUser user, @PathVariable long id) {
        LearnAbHistory row = abMapper.selectById(id);
        if (row == null || !row.getUserId().equals(user.id())) {
            return Result.fail(ResultCode.NOT_FOUND, "记录不存在");
        }
        abMapper.deleteById(id);
        return Result.ok();
    }
}
