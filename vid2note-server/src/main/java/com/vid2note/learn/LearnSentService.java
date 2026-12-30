package com.vid2note.learn;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fasterxml.jackson.databind.JsonNode;
import com.vid2note.auth.LoginUser;
import com.vid2note.common.exception.BizException;
import com.vid2note.learn.dto.SentFavVO;
import com.vid2note.learn.dto.SentNoteVO;
import com.vid2note.learn.dto.WordSaveReq;
import com.vid2note.learn.dto.WordVO;
import com.vid2note.llm.LlmClient;
import com.vid2note.task.TaskNoteService;
import com.vid2note.task.TaskService;
import com.vid2note.task.dto.NoteSummaryVO;
import com.vid2note.task.VideoTask;
import com.vid2note.user.ProviderService;
import com.vid2note.user.SettingsService;
import com.vid2note.user.UserProvider;
import com.vid2note.user.UserSetting;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 语言学习模式：字幕句收藏 / 字幕句笔记（AI 讲解保存落这里）/ 默认生词本 / AI 讲解。
 * 句子标识 = 前端分句后的句子首条 cue 下标（sentIdx）。
 */
@Service
public class LearnSentService {

    private static final Logger log = LoggerFactory.getLogger(LearnSentService.class);
    private static final DateTimeFormatter TS = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    /** 单句笔记内容上限 */
    private static final int MAX_NOTE_LEN = 20000;
    /** 单次讲解历史轮数上限 */
    private static final int MAX_HISTORY = 12;

    private static final String EXPLAIN_SYSTEM = """
            你是一位耐心的中英双语语言学习老师。用户正在通过视频字幕学英语，会针对字幕句子或视频内容提问。\
            要求：用学习者的第一语言讲解（引用原文保留英文，第一语言见下方说明，未说明默认中文），条理清晰，输出 Markdown；\
            讲解句子时覆盖：整句翻译、关键词汇（词性+释义+用法）、语法结构拆解、值得积累的表达；\
            回答追问时紧扣上下文，简洁不啰嗦。""";

    private final LearnSentFavMapper favMapper;
    private final LearnSentNoteMapper noteMapper;
    private final LearnWordMapper wordMapper;
    private final WordbookService wordbookService;
    private final TaskService taskService;
    private final TaskNoteService taskNoteService;
    private final ProviderService providerService;
    private final SettingsService settingsService;
    private final LlmClient llmClient;
    private final com.vid2note.llm.LlmQuotaService llmQuotaService;

    public LearnSentService(LearnSentFavMapper favMapper, LearnSentNoteMapper noteMapper,
                            LearnWordMapper wordMapper, WordbookService wordbookService, TaskService taskService, TaskNoteService taskNoteService,
                            ProviderService providerService, SettingsService settingsService,
                            LlmClient llmClient, com.vid2note.llm.LlmQuotaService llmQuotaService) {
        this.favMapper = favMapper;
        this.noteMapper = noteMapper;
        this.wordMapper = wordMapper;
        this.wordbookService = wordbookService;
        this.taskService = taskService;
        this.taskNoteService = taskNoteService;
        this.providerService = providerService;
        this.settingsService = settingsService;
        this.llmClient = llmClient;
        this.llmQuotaService = llmQuotaService;
    }

    // ================= 句子收藏 =================

    /** 收藏/取消收藏（幂等切换），返回切换后的收藏状态 */
    public boolean toggleFav(long userId, long taskId, int sentIdx) {
        taskService.readableTask(new LoginUser(userId, null, null), taskId);
        LambdaQueryWrapper<LearnSentFav> qw = new LambdaQueryWrapper<LearnSentFav>()
                .eq(LearnSentFav::getUserId, userId)
                .eq(LearnSentFav::getTaskId, taskId)
                .eq(LearnSentFav::getSentIdx, sentIdx);
        LearnSentFav existing = favMapper.selectOne(qw);
        if (existing != null) {
            favMapper.deleteById(existing.getId());
            return false;
        }
        LearnSentFav row = new LearnSentFav();
        row.setUserId(userId);
        row.setTaskId(taskId);
        row.setSentIdx(sentIdx);
        favMapper.insert(row);
        return true;
    }

    public List<SentFavVO> listFavs(long userId, long taskId) {
        return favMapper.selectList(new LambdaQueryWrapper<LearnSentFav>()
                        .eq(LearnSentFav::getUserId, userId)
                        .eq(LearnSentFav::getTaskId, taskId)
                        .orderByDesc(LearnSentFav::getId))
                .stream()
                .map(r -> new SentFavVO(r.getSentIdx(),
                        r.getCreatedAt() == null ? "" : r.getCreatedAt().format(TS)))
                .toList();
    }

    // ================= 句子笔记 =================

    public List<SentNoteVO> listNotes(long userId, long taskId) {
        return noteMapper.selectList(new LambdaQueryWrapper<LearnSentNote>()
                        .eq(LearnSentNote::getUserId, userId)
                        .eq(LearnSentNote::getTaskId, taskId)
                        .orderByAsc(LearnSentNote::getSentIdx))
                .stream()
                .map(r -> new SentNoteVO(r.getSentIdx(), r.getContent(),
                        r.getUpdatedAt() == null ? "" : r.getUpdatedAt().format(TS)))
                .toList();
    }

    /** 保存句子笔记（upsert）；content 空白 = 删除 */
    public SentNoteVO saveNote(long userId, long taskId, int sentIdx, String content) {
        taskService.readableTask(new LoginUser(userId, null, null), taskId);
        String text = content == null ? "" : content.trim();
        if (text.length() > MAX_NOTE_LEN) {
            throw new BizException("笔记内容过长（上限 " + MAX_NOTE_LEN + " 字）");
        }
        LambdaQueryWrapper<LearnSentNote> qw = new LambdaQueryWrapper<LearnSentNote>()
                .eq(LearnSentNote::getUserId, userId)
                .eq(LearnSentNote::getTaskId, taskId)
                .eq(LearnSentNote::getSentIdx, sentIdx);
        LearnSentNote row = noteMapper.selectOne(qw);
        if (text.isEmpty()) {
            if (row != null) {
                noteMapper.deleteById(row.getId());
            }
            return null;
        }
        if (row == null) {
            row = new LearnSentNote();
            row.setUserId(userId);
            row.setTaskId(taskId);
            row.setSentIdx(sentIdx);
            row.setContent(text);
            row.setCreatedAt(java.time.LocalDateTime.now());
            row.setUpdatedAt(java.time.LocalDateTime.now());
            noteMapper.insert(row);
        } else {
            row.setContent(text);
            row.setUpdatedAt(java.time.LocalDateTime.now());
            noteMapper.updateById(row);
        }
        return new SentNoteVO(sentIdx, text, row.getUpdatedAt().format(TS));
    }

    /** 首页「笔记」聚合：以视频为单位统计字幕笔记数 + 句收藏数（仅有收藏无笔记的视频也进笔记页，按最近动态倒序） */
    public List<NoteSummaryVO> noteSummaries(long userId) {
        List<LearnSentNote> notes = noteMapper.selectList(new LambdaQueryWrapper<LearnSentNote>()
                .eq(LearnSentNote::getUserId, userId));
        List<LearnSentFav> favs = favMapper.selectList(new LambdaQueryWrapper<LearnSentFav>()
                .eq(LearnSentFav::getUserId, userId));
        // 2026-12-15：非空随手笔记也把视频带进笔记页（与句笔记/收藏同一聚合口径）
        java.util.Map<Long, java.time.LocalDateTime> quickNotes = taskNoteService.quickNoteTimes(userId);
        if (notes.isEmpty() && favs.isEmpty() && quickNotes.isEmpty()) {
            return List.of();
        }
        /** 单视频聚合中间态：计数 + 是否含随记 + 最近动态（笔记/收藏/随记时间取最大） */
        record Agg(long noteCount, long favCount, boolean hasQuickNote, java.time.LocalDateTime lastAt) {
            static Agg merge(Agg a, long noteDelta, long favDelta, boolean quick, java.time.LocalDateTime t) {
                return new Agg(a.noteCount + noteDelta, a.favCount + favDelta, a.hasQuickNote || quick,
                        t != null && (a.lastAt == null || t.isAfter(a.lastAt)) ? t : a.lastAt);
            }
        }
        Map<Long, Agg> byTask = new LinkedHashMap<>();
        for (LearnSentNote n : notes) {
            byTask.merge(n.getTaskId(), new Agg(1, 0, false, n.getUpdatedAt()), (a, b) -> Agg.merge(a, b.noteCount, b.favCount, false, b.lastAt));
        }
        for (LearnSentFav f : favs) {
            byTask.merge(f.getTaskId(), new Agg(0, 1, false, f.getCreatedAt()), (a, b) -> Agg.merge(a, b.noteCount, b.favCount, false, b.lastAt));
        }
        for (Map.Entry<Long, java.time.LocalDateTime> q : quickNotes.entrySet()) {
            byTask.merge(q.getKey(), new Agg(0, 0, true, q.getValue()), (a, b) -> Agg.merge(a, b.noteCount, b.favCount, true, b.lastAt));
        }
        List<NoteSummaryVO> out = new ArrayList<>();
        for (Map.Entry<Long, Agg> e : byTask.entrySet()) {
            try {
                VideoTask t = taskService.readableTask(new LoginUser(userId, null, null), e.getKey());
                Agg a = e.getValue();
                out.add(new NoteSummaryVO(e.getKey(), t.getTitle(), t.getCoverUrl(),
                        a.noteCount(), a.favCount(), t.getGroupId(), t.getCategoryId(), t.getBoardOrder(),
                        t.getNotesGroupId(), t.getNotesBoardOrder(),
                        t.getCreatedAt() == null ? "" : t.getCreatedAt().format(TS),
                        a.lastAt() == null ? "" : a.lastAt().format(TS),
                        t.getIssueNo(), a.hasQuickNote()));
            } catch (BizException ex) {
                // 视频已删除：跳过（笔记/收藏记录随视频语义失效，不在聚合页露出）
                log.debug("笔记聚合跳过已失效任务: taskId={}", e.getKey());
            }
        }
        out.sort(Comparator.comparing(NoteSummaryVO::lastNoteAt, Comparator.reverseOrder()));
        return out;
    }

    // ================= AI 讲解 =================

    /** AI 讲解：一/多句（按顺序编号给模型）+ 补充上下文 + 多轮追问，返回 Markdown 文本 */
    public String explain(long userId, com.vid2note.learn.dto.ExplainReq req) {
        long taskId = req.taskId();
        // 平台内容访问控制：试看（过期）买家不给 AI 讲解；买家调用计入 LLM 日限额
        TaskService.ReadAccess ra = taskService.readAccess(new LoginUser(userId, null, null), taskId);
        if (ra.platform() && !ra.full()) {
            throw BizException.forbidden("会员已过期，AI 讲解不可用");
        }
        llmQuotaService.check(userId);
        UserProvider p = providerService.active(userId, ProviderService.KIND_LLM);
        if (p == null) {
            throw new BizException("尚未启用大模型供应商，AI 讲解不可用（设置 → 供应商）");
        }
        UserSetting setting = settingsService.loadSetting(userId);
        boolean noThinking = setting != null && setting.getLlmNoThinking() != null && setting.getLlmNoThinking() == 1;

        String taskTitle = ra.task().getTitle();
        StringBuilder sys = new StringBuilder(EXPLAIN_SYSTEM);
        String nativeLang = setting == null ? null : setting.getLearnNativeLang();
        if (nativeLang != null && !nativeLang.isBlank()) {
            sys.append("\n学习者第一语言：").append(nativeLangName(nativeLang));
        }
        sys.append("\n当前视频标题：").append(taskTitle == null ? "未知" : taskTitle);

        List<String> sentences = req.sentences() == null ? List.of()
                : req.sentences().stream().filter(s -> s != null && !s.isBlank()).toList();
        List<LlmClient.ChatMessage> msgs = new ArrayList<>();
        msgs.add(LlmClient.ChatMessage.system(sys.toString()));
        StringBuilder userMsg = new StringBuilder();
        if (!sentences.isEmpty()) {
            userMsg.append("需要讲解的句子：\n");
            for (int i = 0; i < sentences.size(); i++) {
                userMsg.append(i + 1).append(". ").append(sentences.get(i).trim()).append('\n');
            }
        } else if (req.sentence() != null && !req.sentence().isBlank()) {
            userMsg.append("当前句子：").append(req.sentence().trim()).append('\n');
        }
        if (req.context() != null && !req.context().isBlank()) {
            userMsg.append("上下文（相邻句）：").append(req.context().trim()).append('\n');
        }
        if (req.history() != null && !req.history().isEmpty()) {
            int from = Math.max(0, req.history().size() - MAX_HISTORY);
            for (com.vid2note.learn.dto.ExplainReq.Turn t : req.history().subList(from, req.history().size())) {
                if (t == null) {
                    continue;
                }
                if (t.q() != null && !t.q().isBlank()) {
                    msgs.add(LlmClient.ChatMessage.user(t.q()));
                }
                if (t.a() != null && !t.a().isBlank()) {
                    msgs.add(LlmClient.ChatMessage.assistant(t.a()));
                }
            }
        }
        String q = req.question() == null || req.question().isBlank()
                ? (!sentences.isEmpty()
                        ? (sentences.size() > 1 ? "请讲解这些句子" : "请讲解当前句子")
                        : "请讲解这个视频的语言点")
                : req.question().trim();
        userMsg.append("问题：").append(q);
        msgs.add(LlmClient.ChatMessage.user(userMsg.toString()));
        return llmClient.chatDirect(p.getBaseUrl(), providerService.decryptKey(p), p.getModel(), msgs, 2000, noThinking);
    }

    // ================= 生词本（收藏进「当前收词本」） =================

    /** 收藏生词到当前收词本：同本同词幂等（保留最早加入日期，释义快照更新为最近一次查询） */
    public WordVO saveWord(long userId, WordSaveReq req) {
        String word = req.word() == null ? "" : req.word().trim();
        if (word.isEmpty()) {
            throw new BizException("单词为空");
        }
        if (word.length() > 64) {
            throw new BizException("单词过长");
        }
        Long taskId = req.taskId();
        if (taskId != null) {
            taskService.readableTask(new LoginUser(userId, null, null), taskId);
        }
        long bookId = wordbookService.currentBookId(userId);
        String norm = word.toLowerCase();
        LearnWord row = wordMapper.selectOne(new LambdaQueryWrapper<LearnWord>()
                .eq(LearnWord::getUserId, userId)
                .eq(LearnWord::getBookId, bookId)
                .apply("LOWER(word) = {0}", norm));
        String lemma = blankToNull(req.lemma());
        boolean sameHead = row == null || lemma == null
                || lemma.equalsIgnoreCase(row.getWord()) || lemma.equalsIgnoreCase(row.getLemma());
        if (row == null) {
            row = new LearnWord();
            row.setUserId(userId);
            row.setBookId(bookId);
            row.setWord(word);
            row.setLemma(lemma);
            row.setUk(blankToNull(req.uk()));
            row.setUs(blankToNull(req.us()));
            row.setDefinition(blankToNull(req.definition()));
            row.setSource(blankToNull(req.source()));
            row.setFromTaskId(taskId);
            row.setCreatedAt(java.time.LocalDateTime.now());
            wordMapper.insert(row);
        } else {
            if (!sameHead) {
                throw new BizException("该词已收藏为「" + row.getWord() + "」");
            }
            row.setLemma(lemma != null ? lemma : row.getLemma());
            row.setUk(blankToNull(req.uk()) != null ? blankToNull(req.uk()) : row.getUk());
            row.setUs(blankToNull(req.us()) != null ? blankToNull(req.us()) : row.getUs());
            if (req.definition() != null && !req.definition().isBlank()) {
                row.setDefinition(req.definition().trim());
            }
            if (req.source() != null && !req.source().isBlank()) {
                row.setSource(req.source().trim());
            }
            wordMapper.updateById(row);
        }
        String taskTitle = null;
        if (row.getFromTaskId() != null) {
            try {
                taskTitle = taskService.readableTask(new LoginUser(userId, null, null), row.getFromTaskId()).getTitle();
            } catch (BizException e) {
                // 来源视频已删除：标题置空
            }
        }
        return toWordVO(row, taskTitle);
    }

    /** 生词列表：bookId 传入时只看该本，否则跨全部生词本 */
    public List<WordVO> listWords(long userId, String query, Long bookId) {
        LambdaQueryWrapper<LearnWord> qw = new LambdaQueryWrapper<LearnWord>()
                .eq(LearnWord::getUserId, userId);
        if (bookId != null) {
            qw.eq(LearnWord::getBookId, bookId);
        }
        if (query != null && !query.isBlank()) {
            qw.apply("LOWER(word) LIKE {0}", "%" + query.trim().toLowerCase() + "%");
        }
        List<LearnWord> rows = wordMapper.selectList(qw);
        // 补来源视频标题（仅取存在的任务）
        Map<Long, String> titles = new LinkedHashMap<>();
        for (LearnWord r : rows) {
            if (r.getFromTaskId() != null && !titles.containsKey(r.getFromTaskId())) {
                try {
                    titles.put(r.getFromTaskId(),
                            taskService.readableTask(new LoginUser(userId, null, null), r.getFromTaskId()).getTitle());
                } catch (BizException e) {
                    titles.put(r.getFromTaskId(), null);
                }
            }
        }
        return rows.stream()
                .sorted(Comparator.comparing(LearnWord::getCreatedAt,
                        Comparator.nullsLast(Comparator.reverseOrder())))
                .map(r -> toWordVO(r, r.getFromTaskId() == null ? null : titles.get(r.getFromTaskId())))
                .toList();
    }

    public void deleteWord(long userId, long id) {
        LearnWord row = wordMapper.selectById(id);
        if (row == null || !row.getUserId().equals(userId)) {
            throw new BizException("生词不存在");
        }
        wordMapper.deleteById(id);
    }

    private static WordVO toWordVO(LearnWord r, String taskTitle) {
        return new WordVO(r.getBookId() == null ? 0 : r.getBookId(), r.getId(), r.getWord(), r.getLemma(),
                r.getUk(), r.getUs(), r.getDefinition(), r.getSource(),
                r.getFromTaskId(), taskTitle,
                r.getCreatedAt() == null ? "" : r.getCreatedAt().format(TS));
    }

    /** 第一语言代码 → 显示名（讲解提示词用） */
    private static String nativeLangName(String code) {
        return switch (code) {
            case "en" -> "English";
            case "ja" -> "日本語";
            case "ko" -> "한국어";
            default -> "中文";
        };
    }

    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s.trim();
    }
}
