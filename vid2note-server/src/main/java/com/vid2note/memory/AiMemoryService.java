package com.vid2note.memory;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.vid2note.common.exception.BizException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * AI 助手长期记忆服务（#65，2026-12-04）。
 * <p>
 * L2 记忆条目：scope 命中检索 → 独立预算（{@link #MAX_INJECT_CHARS}）拼 system 注入；
 * 写入走正文哨兵协议 {@code [[MEMO scope=... title=...]]内容[[/MEMO]]}（避开 DeepSeek 联网/工具互斥）。
 * <p>
 * 硬性治理：每用户 ≤{@link #MAX_ITEMS} 条、单条内容 ≤{@link #MAX_CONTENT} 字、
 * 注入 ≤{@link #MAX_INJECT_CHARS} 字（不挤占视频文稿预算）、超额按 last_used_at LRU 淘汰。
 */
@Service
public class AiMemoryService {

    private static final Logger log = LoggerFactory.getLogger(AiMemoryService.class);

    /** 每用户记忆条数上限（去重合并后按 LRU 淘汰超额） */
    public static final int MAX_ITEMS = 200;
    /** 单条内容字数上限 */
    public static final int MAX_CONTENT = 500;
    /** 单条标题字数上限 */
    public static final int MAX_TITLE = 64;
    /** 注入预算（独立于视频文稿上下文预算，避免挤占） */
    public static final int MAX_INJECT_CHARS = 2000;
    /** 近似重复判定：内容字符集合重叠率阈值 */
    private static final double DUP_SIMILARITY = 0.85;

    /** 正文哨兵：[[MEMO scope=global title=xxx]]内容[[/MEMO]]（scope/title 可选，缺省 global + 自动标题） */
    private static final Pattern MEMO_TOKEN = Pattern.compile(
            "\\[\\[MEMO\\b([^\\]]*)\\]\\]([\\s\\S]*?)\\[\\[/MEMO\\]\\]", Pattern.CASE_INSENSITIVE);
    private static final Pattern MEMO_ATTR = Pattern.compile("(\\w+)=(\"[^\"]*\"|'[^']*'|[^\\s]+)");

    private final AiMemoryMapper memoryMapper;
    private final AiConversationMapper convMapper;
    private final AiMessageMapper msgMapper;
    /** 2026-12-18：会话列表补 note:<taskId> 对应的视频标题（历史会话显示视频标题而非「笔记 #id」） */
    private final com.vid2note.task.VideoTaskMapper taskMapper;

    private final com.fasterxml.jackson.databind.ObjectMapper om = new com.fasterxml.jackson.databind.ObjectMapper();

    public AiMemoryService(AiMemoryMapper memoryMapper, AiConversationMapper convMapper, AiMessageMapper msgMapper,
                           com.vid2note.task.VideoTaskMapper taskMapper) {
        this.memoryMapper = memoryMapper;
        this.convMapper = convMapper;
        this.msgMapper = msgMapper;
        this.taskMapper = taskMapper;
    }

    // ================= L2：读写 =================

    /** 面板用：列出该用户有效记忆（未删除，按 scope + 最近使用倒序） */
    public List<AiMemory> list(long userId) {
        return memoryMapper.selectList(new LambdaQueryWrapper<AiMemory>()
                .eq(AiMemory::getUserId, userId)
                .isNull(AiMemory::getDeletedAt)
                .orderByAsc(AiMemory::getScope)
                .orderByDesc(AiMemory::getLastUsedAt)
                .orderByDesc(AiMemory::getId));
    }

    /** 面板/哨兵写入：scope 缺省 global；内容超长截断；近似重复合并（更新旧条而不是新增） */
    @Transactional
    public AiMemory put(long userId, String scope, String title, String content, String tags, String source) {
        String sc = normalizeScope(scope);
        if (sc == null) {
            throw new BizException("记忆作用域不合法（scope=" + scope + "），已跳过");
        }
        String body = clamp(content == null ? "" : content.trim(), MAX_CONTENT);
        if (body.isEmpty()) {
            throw new BizException("记忆内容不能为空");
        }
        String t = clamp(title == null || title.isBlank() ? autoTitle(body) : title.trim(), MAX_TITLE);
        // 同 scope 近似重复 → 更新旧条（防模型自我重复膨胀）
        AiMemory similar = findSimilar(userId, sc, body);
        if (similar != null) {
            similar.setTitle(t);
            similar.setContent(body);
            if (tags != null && !tags.isBlank()) {
                similar.setTags(clamp(tags.trim(), 128));
            }
            similar.setUpdatedAt(LocalDateTime.now());
            memoryMapper.updateById(similar);
            return similar;
        }
        AiMemory m = new AiMemory();
        m.setUserId(userId);
        m.setScope(sc);
        m.setTitle(t);
        m.setContent(body);
        m.setTags(tags == null || tags.isBlank() ? null : clamp(tags.trim(), 128));
        m.setSource(source == null || source.isBlank() ? "explicit" : source);
        m.setHitCount(0);
        m.setCreatedAt(LocalDateTime.now());
        memoryMapper.insert(m);
        enforceLimit(userId);
        return m;
    }

    /** 面板编辑（仅本人） */
    @Transactional
    public AiMemory update(long userId, long id, String scope, String title, String content, String tags) {
        AiMemory m = owned(userId, id);
        if (scope != null && !scope.isBlank()) {
            String sc = normalizeScope(scope);
            if (sc == null) {
                throw new BizException("记忆作用域不合法（scope=" + scope + "）");
            }
            m.setScope(sc);
        }
        if (title != null) {
            m.setTitle(clamp(title.trim(), MAX_TITLE));
        }
        if (content != null && !content.isBlank()) {
            m.setContent(clamp(content.trim(), MAX_CONTENT));
        }
        if (tags != null) {
            m.setTags(tags.isBlank() ? null : clamp(tags.trim(), 128));
        }
        m.setUpdatedAt(LocalDateTime.now());
        memoryMapper.updateById(m);
        return m;
    }

    /** 软删除（面板单条删除 / 撤销哨兵写入） */
    @Transactional
    public void delete(long userId, long id) {
        AiMemory m = owned(userId, id);
        m.setDeletedAt(LocalDateTime.now());
        memoryMapper.updateById(m);
    }

    /** 清空全部记忆（面板「清空全部」） */
    @Transactional
    public int deleteAll(long userId) {
        AiMemory m = new AiMemory();
        m.setDeletedAt(LocalDateTime.now());
        return memoryMapper.update(m, new LambdaQueryWrapper<AiMemory>()
                .eq(AiMemory::getUserId, userId)
                .isNull(AiMemory::getDeletedAt));
    }

    private AiMemory owned(long userId, long id) {
        AiMemory m = memoryMapper.selectById(id);
        if (m == null || m.getDeletedAt() != null || !Long.valueOf(userId).equals(m.getUserId())) {
            throw new BizException("记忆不存在");
        }
        return m;
    }

    // ================= L2：检索注入 =================

    /**
     * 构建「长期记忆」system 段：命中 global + 当前 task:/page: + tags/关键词，按 last_used_at 倒序取到预算为止。
     *
     * @param taskId note 页的视频任务 id（null=非播放器页）
     * @param page   当前页面 key（note/analytics/workbench/…）
     * @return system 文本；无命中返回 null
     */
    public String buildMemoryPrompt(long userId, Long taskId, String page, String userQuery) {
        List<AiMemory> all = memoryMapper.selectList(new LambdaQueryWrapper<AiMemory>()
                .eq(AiMemory::getUserId, userId)
                .isNull(AiMemory::getDeletedAt));
        if (all.isEmpty()) {
            return null;
        }
        String taskScope = taskId == null ? null : "task:" + taskId;
        String pageScope = page == null || page.isBlank() ? null : "page:" + page;
        String q = userQuery == null ? "" : userQuery.toLowerCase();

        List<AiMemory> hits = new ArrayList<>();
        for (AiMemory m : all) {
            String sc = m.getScope() == null ? "global" : m.getScope();
            boolean scopeHit = "global".equals(sc)
                    || (taskScope != null && sc.equalsIgnoreCase(taskScope))
                    || (pageScope != null && sc.equalsIgnoreCase(pageScope));
            boolean keywordHit = !q.isEmpty() && (
                    (m.getTitle() != null && q.contains(m.getTitle().toLowerCase()))
                            || (m.getTags() != null && java.util.Arrays.stream(m.getTags().split(","))
                            .map(String::trim).filter(s -> !s.isEmpty())
                            .anyMatch(tag -> q.contains(tag.toLowerCase()))));
            if (scopeHit || keywordHit) {
                hits.add(m);
            }
        }
        if (hits.isEmpty()) {
            return null;
        }
        hits.sort(Comparator
                .comparing((AiMemory m) -> m.getLastUsedAt() == null ? LocalDateTime.MIN : m.getLastUsedAt())
                .reversed());

        StringBuilder sb = new StringBuilder();
        sb.append("【长期记忆】以下是该用户此前明确要求记住的信息，回答时遵守；");
        sb.append("若与本次注入的页面数据矛盾，以页面数据为准：\n");
        List<Long> used = new ArrayList<>();
        int usedChars = sb.length();
        for (AiMemory m : hits) {
            String line = "- (" + m.getScope() + ") " + m.getTitle() + "：" + m.getContent() + "\n";
            if (usedChars + line.length() > MAX_INJECT_CHARS) {
                break;
            }
            sb.append(line);
            usedChars += line.length();
            used.add(m.getId());
        }
        if (used.isEmpty()) {
            return null;
        }
        // 异步回写命中统计（不阻塞流式首字节）
        final List<Long> ids = used;
        try {
            LocalDateTime now = LocalDateTime.now();
            memoryMapper.update(null, new com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper<AiMemory>()
                    .in(AiMemory::getId, ids)
                    .setSql("hit_count = hit_count + 1")
                    .set(AiMemory::getLastUsedAt, now));
        } catch (Exception e) {
            log.warn("记忆命中统计回写失败（忽略）: {}", e.getMessage());
        }
        return sb.toString();
    }

    /** 2026-12-18：称呼类记忆识别（称呼/称谓/叫我/喊我/称为/昵称/名字叫/名字是/call me/my name…） */
    private static boolean isAddressMemory(AiMemory m) {
        String s = ((m.getTitle() == null ? "" : m.getTitle()) + " "
                + (m.getContent() == null ? "" : m.getContent())).toLowerCase(Locale.ROOT);
        return s.contains("称呼") || s.contains("称谓") || s.contains("叫我") || s.contains("喊我")
                || s.contains("称我") || s.contains("称为") || s.contains("昵称")
                || s.contains("我的名字") || s.contains("名字叫") || s.contains("名字是")
                || s.contains("call me") || s.contains("address me") || s.contains("my name");
    }

    /** 记忆新近度：优先 updatedAt（编辑/合并更新会刷新），否则 createdAt；都空为 null */
    private static LocalDateTime memoryRecency(AiMemory m) {
        if (m == null) {
            return null;
        }
        return m.getUpdatedAt() != null ? m.getUpdatedAt() : m.getCreatedAt();
    }

    /**
     * 最新一条「称呼/称谓」类长期记忆（按 updatedAt/createdAt 最新、再按 id 最大；跨 scope）。
     * AI 助手称呼用户时：默认用设置里的用户名，存在本记忆时以这条最新记忆为准。
     */
    public AiMemory latestAddressMemory(long userId) {
        List<AiMemory> all = memoryMapper.selectList(new LambdaQueryWrapper<AiMemory>()
                .eq(AiMemory::getUserId, userId)
                .isNull(AiMemory::getDeletedAt));
        return all.stream()
                .filter(AiMemoryService::isAddressMemory)
                .max(Comparator.comparing(AiMemoryService::memoryRecency,
                                Comparator.nullsFirst(Comparator.naturalOrder()))
                        .thenComparing(m -> m.getId() == null ? 0L : m.getId()))
                .orElse(null);
    }

    // ================= L2：哨兵协议 =================

    /** 哨兵解析结果：剥离后的正文 + 待落库记忆 */
    public record MemoParse(String stripped, List<MemoItem> items) {
    }

    public record MemoItem(String scope, String title, String content) {
    }

    /** 流式响应 text 中的哨兵解析（模型按提示输出 → 后端剥离不发给前端、落库后回 memo 事件） */
    public MemoParse parseMemos(String text) {
        if (text == null || !text.contains("[[MEMO")) {
            return new MemoParse(text, List.of());
        }
        List<MemoItem> items = new ArrayList<>();
        Matcher m = MEMO_TOKEN.matcher(text);
        StringBuffer sb = new StringBuffer();
        while (m.find()) {
            String attrs = m.group(1) == null ? "" : m.group(1).trim();
            String body = m.group(2) == null ? "" : m.group(2).trim();
            String scope = "global";
            String title = null;
            Matcher am = MEMO_ATTR.matcher(attrs);
            while (am.find()) {
                String k = am.group(1).toLowerCase();
                String v = am.group(2).replaceAll("^[\"']|[\"']$", "").trim();
                if ("scope".equals(k)) {
                    scope = v;
                } else if ("title".equals(k)) {
                    title = v;
                }
            }
            if (!body.isEmpty()) {
                String sc = normalizeScope(scope);
                // 非法 scope（如模型写成 task:undefined）直接丢弃该条，不降级为 global 污染全局记忆
                if (sc != null) {
                    items.add(new MemoItem(sc, title, body));
                } else {
                    org.slf4j.LoggerFactory.getLogger(AiMemoryService.class)
                            .warn("哨兵记忆 scope 不合法，已丢弃该条: scope={}, title={}", scope, title);
                }
            }
            m.appendReplacement(sb, "");
        }
        m.appendTail(sb);
        // 清理剥离后的行尾空白与连续空行
        String stripped = sb.toString().replaceAll("[ \\t]+$", "").replaceAll("\\n{3,}", "\n\n").trim();
        return new MemoParse(stripped, items);
    }

    /** 写入哨兵解析出的记忆（返回已落库条目，供前端「已记住」胶囊展示） */
    public List<AiMemory> saveMemos(long userId, List<MemoItem> items) {
        if (items == null || items.isEmpty()) {
            return List.of();
        }
        List<AiMemory> out = new ArrayList<>();
        for (MemoItem it : items) {
            try {
                out.add(put(userId, it.scope(), it.title(), it.content(), null, "explicit"));
            } catch (Exception e) {
                log.warn("记忆写入失败（忽略该条）: {}", e.getMessage());
            }
        }
        return out;
    }

    /** 哨兵协议提示词（追加在 SYSTEM 之后；模型据此判断何时记忆） */
    public static final String MEMO_PROTOCOL = """
            你可以替用户记住跨会话长期有效的信息。当用户明确要求「记住」「以后都」「记住这期…」时，\
            在回答正文之外单独输出一段:\
            [[MEMO scope=global title=简短标题]]要记住的内容（不超过300字）[[/MEMO]]。\
            scope 取值：global=账号级偏好（如「回答控制在3行内」）；task:<当前视频id>=仅本视频有效；\
            page:<页面名>=仅该页面有效。普通对话不要输出该标记。\
            用户要求改变称呼/称谓（如「以后叫我老王」「记住我的称谓是…」）时：用 scope=global 记住（title 建议写「称呼」），\
            并在本次回复中立即按新称呼称呼用户。""";

    // ================= L1：会话存档 =================

    /** #83（2026-12-11）：`/home` 与 `/workbench` 是同一个页面，早期版本留下的两种 key 统一归一到
     *  `/workbench`（存量 `/home` 会话由 SchemaMigration 启动时合并）。
     *  2026-12-22：同一任务多条会话用 `任务键#t-xxx` 作为线程键（默认会话=任务键本身），`/home#...` 同样归一。 */
    public static String canonicalPageKey(String pageKey) {
        String k = pageKey == null || pageKey.isBlank() ? "default" : pageKey.trim();
        if ("/home".equals(k)) return "/workbench";
        if (k.startsWith("/home#")) return "/workbench" + k.substring(5);
        return clamp(k, 128);
    }

    /** 取或建会话（page_key 唯一；page_key 现为线程键：任务键 或 任务键#t-xxx） */
    @Transactional
    public AiConversation ensureConversation(long userId, String pageKey, String firstUserText) {
        String key = canonicalPageKey(pageKey);
        AiConversation c = convMapper.selectOne(new LambdaQueryWrapper<AiConversation>()
                .eq(AiConversation::getUserId, userId).eq(AiConversation::getPageKey, key));
        if (c == null) {
            c = new AiConversation();
            c.setUserId(userId);
            c.setPageKey(key);
            c.setTitle(firstUserText == null ? null : clamp(firstUserText.trim(), 60));
            c.setCreatedAt(LocalDateTime.now());
            c.setUpdatedAt(LocalDateTime.now());
            try {
                convMapper.insert(c);
            } catch (Exception e) {
                // 并发插入撞唯一键 → 重读
                c = convMapper.selectOne(new LambdaQueryWrapper<AiConversation>()
                        .eq(AiConversation::getUserId, userId).eq(AiConversation::getPageKey, key));
                if (c == null) {
                    throw e;
                }
            }
        } else if ((c.getTitle() == null || c.getTitle().isBlank())
                && firstUserText != null && !firstUserText.isBlank()) {
            // 2026-12-22：清空后的会话（墓碑 title=null）再次写入时补回标题，否则新对话在历史列表里不可见
            c.setTitle(clamp(firstUserText.trim(), 60));
            c.setUpdatedAt(LocalDateTime.now());
            convMapper.updateById(c);
        }
        return c;
    }

    /** 追加消息（存档全量不截断；图片存 URL JSON）。
     *  #83（2026-12-11）：clientMsgId 幂等键——同一客户端消息重复上报（网络重试/跨设备合并补传）
     *  直接跳过，不产生重复消息；历史消息为 NULL，不受唯一键影响。 */
    public void appendMessage(long userId, long conversationId, String role, String content,
                              String reasoning, List<String> imageUrls, List<String> attachNames,
                              String clientMsgId) {
        String cmid = clientMsgId == null || clientMsgId.isBlank() ? null : clamp(clientMsgId.trim(), 64);
        if (cmid != null) {
            Long dup = msgMapper.selectCount(new LambdaQueryWrapper<AiMessage>()
                    .eq(AiMessage::getConversationId, conversationId)
                    .eq(AiMessage::getClientMsgId, cmid));
            if (dup != null && dup > 0) {
                // 已写入（重试/补传）：只刷新会话更新时间，保证另一端的「会话活跃」语义
                convMapper.update(null, new com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper<AiConversation>()
                        .eq(AiConversation::getId, conversationId)
                        .set(AiConversation::getUpdatedAt, LocalDateTime.now()));
                return;
            }
        }
        AiMessage m = new AiMessage();
        m.setConversationId(conversationId);
        m.setUserId(userId);
        m.setRole(role);
        m.setClientMsgId(cmid);
        m.setContent(content);
        m.setReasoning(reasoning);
        if (imageUrls != null && !imageUrls.isEmpty()) {
            try {
                m.setImageUrls(om.writeValueAsString(imageUrls));
            } catch (Exception ignored) {
            }
        }
        if (attachNames != null && !attachNames.isEmpty()) {
            m.setAttachNames(clamp(String.join(",", attachNames), 512));
        }
        m.setCreatedAt(LocalDateTime.now());
        try {
            msgMapper.insert(m);
        } catch (org.springframework.dao.DuplicateKeyException e) {
            // 并发重试撞唯一键：视为已写入，不报错
            return;
        }
        convMapper.update(null, new com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper<AiConversation>()
                .eq(AiConversation::getId, conversationId)
                .set(AiConversation::getUpdatedAt, LocalDateTime.now()));
    }

    /** 读会话消息（按 pageKey；limit 从末尾回溯） */
    public List<AiMessage> messages(long userId, String pageKey, int limit) {
        return sessionMessages(userId, pageKey, limit).messages();
    }

    /** #83：会话消息 + 清空墓碑（跨设备合并用）。
     *  clearedSeq = 最近一次清空前的最大消息 id：前端据此丢弃「清空前」的本地旧消息，
     *  保证一端清空后另一端刷新不会把旧内容复活。 */
    public SessionMessages sessionMessages(long userId, String pageKey, int limit) {
        String key = canonicalPageKey(pageKey);
        AiConversation c = convMapper.selectOne(new LambdaQueryWrapper<AiConversation>()
                .eq(AiConversation::getUserId, userId).eq(AiConversation::getPageKey, key));
        if (c == null) {
            return new SessionMessages(List.of(), null);
        }
        List<AiMessage> asc = msgMapper.selectList(new LambdaQueryWrapper<AiMessage>()
                .eq(AiMessage::getConversationId, c.getId())
                .orderByDesc(AiMessage::getId)
                .last("LIMIT " + Math.max(1, Math.min(limit, 200))));
        java.util.Collections.reverse(asc);
        return new SessionMessages(asc, c.getClearedSeq());
    }

    /** #83：会话消息快照（消息列表 + 清空墓碑序号） */
    public record SessionMessages(List<AiMessage> messages, Long clearedSeq) {
    }

    /** 会话列表（该用户全部 page_key，附最后更新时间） */
    public List<AiConversation> conversations(long userId) {
        return convMapper.selectList(new LambdaQueryWrapper<AiConversation>()
                .eq(AiConversation::getUserId, userId)
                .orderByDesc(AiConversation::getUpdatedAt));
    }

    /** 清空某页会话（含消息）。
     *  #83（2026-12-11）：不再删除会话行，改为**保留墓碑**（cleared_seq=清空前的最大消息 id）——
     *  否则另一端刷新时用本地旧消息合并补传，会把刚清空的内容整条复活。 */
    @Transactional
    public void deleteConversation(long userId, String pageKey) {
        String key = canonicalPageKey(pageKey);
        AiConversation c = convMapper.selectOne(new LambdaQueryWrapper<AiConversation>()
                .eq(AiConversation::getUserId, userId).eq(AiConversation::getPageKey, key));
        if (c == null) {
            return;
        }
        Long maxId = 0L;
        List<AiMessage> last = msgMapper.selectList(new LambdaQueryWrapper<AiMessage>()
                .eq(AiMessage::getConversationId, c.getId())
                .orderByDesc(AiMessage::getId)
                .last("LIMIT 1"));
        if (!last.isEmpty() && last.get(0).getId() != null) {
            maxId = last.get(0).getId();
        }
        msgMapper.delete(new LambdaQueryWrapper<AiMessage>().eq(AiMessage::getConversationId, c.getId()));
        long seq = Math.max(maxId == null ? 0L : maxId, c.getClearedSeq() == null ? 0L : c.getClearedSeq());
        c.setClearedSeq(seq);
        c.setTitle(null);
        c.setUpdatedAt(LocalDateTime.now());
        // 2026-12-22：MyBatis-Plus 默认 updateById 忽略 null 字段 → title 清空必须用 UpdateWrapper.set 显式写 NULL，
        // 否则清空后的会话标题残留，历史列表（过滤空标题）仍显示旧会话且再次写入时标题不更新
        convMapper.update(null, new com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper<AiConversation>()
                .eq(AiConversation::getId, c.getId())
                .set(AiConversation::getClearedSeq, seq)
                .set(AiConversation::getTitle, null)
                .set(AiConversation::getUpdatedAt, c.getUpdatedAt()));
    }

    // ================= 内部工具 =================

    private void enforceLimit(long userId) {
        Long n = memoryMapper.selectCount(new LambdaQueryWrapper<AiMemory>()
                .eq(AiMemory::getUserId, userId).isNull(AiMemory::getDeletedAt));
        if (n == null || n <= MAX_ITEMS) {
            return;
        }
        List<AiMemory> byLru = memoryMapper.selectList(new LambdaQueryWrapper<AiMemory>()
                .eq(AiMemory::getUserId, userId).isNull(AiMemory::getDeletedAt)
                .orderByAsc(AiMemory::getLastUsedAt).orderByAsc(AiMemory::getId));
        int toDelete = (int) (n - MAX_ITEMS);
        for (int i = 0; i < toDelete && i < byLru.size(); i++) {
            memoryMapper.deleteById(byLru.get(i).getId());
        }
        log.info("记忆超额 LRU 淘汰: userId={}, 删除 {} 条（上限 {}）", userId, toDelete, MAX_ITEMS);
    }

    private AiMemory findSimilar(long userId, String scope, String content) {
        Set<Character> a = charSet(content);
        for (AiMemory m : memoryMapper.selectList(new LambdaQueryWrapper<AiMemory>()
                .eq(AiMemory::getUserId, userId).eq(AiMemory::getScope, scope).isNull(AiMemory::getDeletedAt))) {
            if (m.getContent() == null) {
                continue;
            }
            Set<Character> b = charSet(m.getContent());
            if (a.isEmpty() || b.isEmpty()) {
                continue;
            }
            Set<Character> inter = new LinkedHashSet<>(a);
            inter.retainAll(b);
            Set<Character> union = new LinkedHashSet<>(a);
            union.addAll(b);
            if (union.isEmpty()) {
                continue;
            }
            if ((double) inter.size() / union.size() >= DUP_SIMILARITY) {
                return m;
            }
        }
        return null;
    }

    private static Set<Character> charSet(String s) {
        Set<Character> set = new LinkedHashSet<>();
        for (char c : s.toCharArray()) {
            if (!Character.isWhitespace(c)) {
                set.add(c);
            }
        }
        return set;
    }

    /** 归一化 scope：合法返回规范值，非法返回 null（由调用方决定丢弃，不再静默降级 global——
     *  原先 `task:undefined` 这类畸形值会被悄悄变成全局记忆，污染跨视频上下文，2026-12-05 修）。
     *  空串 → global（面板手填留空属正常）；global 原样；task:/page:/topic: 必须有非空标识。 */
    private static String normalizeScope(String scope) {
        String s = scope == null ? "" : scope.trim();
        if (s.isEmpty() || "global".equalsIgnoreCase(s)) {
            return "global";
        }
        String lower = s.toLowerCase();
        for (String prefix : new String[]{"task:", "page:", "topic:"}) {
            if (lower.startsWith(prefix)) {
                String id = s.substring(prefix.length()).trim();
                // 拒绝空标识与模型常见的畸形占位（undefined/null/NaN/{{...}}/<...>）
                if (id.isEmpty() || id.equalsIgnoreCase("undefined") || id.equalsIgnoreCase("null")
                        || id.equalsIgnoreCase("nan") || id.startsWith("{{") || id.startsWith("<")) {
                    return null;
                }
                return clamp(s, 64);
            }
        }
        return null;
    }

    private static String autoTitle(String content) {
        String one = content.replaceAll("\\s+", " ").trim();
        return clamp(one.length() <= 20 ? one : one.substring(0, 20) + "…", MAX_TITLE);
    }

    private static String clamp(String s, int max) {
        if (s == null) {
            return null;
        }
        return s.length() <= max ? s : s.substring(0, max);
    }

    /** 面板写入/编辑请求体（#65）：scope 缺省 global，source 缺省 explicit */
    public record MemoryReq(String scope, String title, String content, String tags, String source) {
    }

    /** 面板展示用 VO（含 hover 可读的完整字段） */
    public record MemoryVO(Long id, String scope, String title, String content, String tags,
                           String source, int hitCount, String lastUsedAt, String createdAt) {
    }

    public static MemoryVO toVO(AiMemory m) {
        return new MemoryVO(m.getId(), m.getScope(), m.getTitle(), m.getContent(), m.getTags(),
                m.getSource(), m.getHitCount() == null ? 0 : m.getHitCount(),
                m.getLastUsedAt() == null ? null : m.getLastUsedAt().toString(),
                m.getCreatedAt() == null ? null : m.getCreatedAt().toString());
    }

    /** 会话列表 VO：sourceTitle=note:<taskId> 对应视频标题（2026-12-18，null=非笔记页或任务已删） */
    public record ConversationVO(Long id, String pageKey, String title, String updatedAt, String sourceTitle) {
    }

    /** 会话列表 VO：note:<taskId> 批量补本人视频标题（不跨用户；任务已删/标题空则 null，前端回退「笔记 #id」） */
    public List<ConversationVO> conversationVOs(long userId) {
        List<AiConversation> rows = conversations(userId);
        Set<Long> noteIds = new LinkedHashSet<>();
        for (AiConversation c : rows) {
            Long tid = noteTaskId(c.getPageKey());
            if (tid != null) {
                noteIds.add(tid);
            }
        }
        Map<Long, String> titleMap = new LinkedHashMap<>();
        if (!noteIds.isEmpty()) {
            try {
                List<com.vid2note.task.VideoTask> tasks = taskMapper.selectList(
                        new LambdaQueryWrapper<com.vid2note.task.VideoTask>()
                                .eq(com.vid2note.task.VideoTask::getUserId, userId)
                                .in(com.vid2note.task.VideoTask::getId, noteIds));
                for (com.vid2note.task.VideoTask t : tasks) {
                    if (t != null && t.getId() != null) {
                        titleMap.put(t.getId(), t.getTitle());
                    }
                }
            } catch (Exception e) {
                log.warn("会话列表补视频标题失败（回退笔记 #id）: {}", e.getMessage());
            }
        }
        List<ConversationVO> out = new ArrayList<>(rows.size());
        for (AiConversation c : rows) {
            Long tid = noteTaskId(c.getPageKey());
            String sourceTitle = tid == null ? null : titleMap.get(tid);
            if (sourceTitle != null && sourceTitle.isBlank()) {
                sourceTitle = null;
            }
            out.add(new ConversationVO(c.getId(), c.getPageKey(), c.getTitle(),
                    c.getUpdatedAt() == null ? null : c.getUpdatedAt().toString(), sourceTitle));
        }
        return out;
    }

    /** 解析 pageKey=note:<taskId> 中的数字 id（线程键 `note:<taskId>#t-xxx` 取 # 前部分）；其它页面/null 返回 null */
    private static Long noteTaskId(String pageKey) {
        if (pageKey == null || !pageKey.startsWith("note:")) {
            return null;
        }
        String rest = pageKey.substring(5);
        int hash = rest.indexOf('#');
        if (hash >= 0) {
            rest = rest.substring(0, hash);
        }
        try {
            return Long.parseLong(rest.trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    public static ConversationVO toVO(AiConversation c) {
        return new ConversationVO(c.getId(), c.getPageKey(), c.getTitle(),
                c.getUpdatedAt() == null ? null : c.getUpdatedAt().toString(), null);
    }

    /** 消息 VO（图片 URL 反序列化为数组；clientMsgId 供前端跨设备合并去重） */
    public record MessageVO(Long id, String role, String content, String reasoning,
                            List<String> imageUrls, List<String> attachNames, String createdAt,
                            String clientMsgId) {
    }

    public MessageVO toMessageVO(AiMessage m) {
        List<String> imgs = List.of();
        if (m.getImageUrls() != null && !m.getImageUrls().isBlank()) {
            try {
                imgs = om.readValue(m.getImageUrls(), new com.fasterxml.jackson.core.type.TypeReference<List<String>>() {
                });
            } catch (Exception ignored) {
            }
        }
        List<String> atts = m.getAttachNames() == null || m.getAttachNames().isBlank()
                ? List.of() : java.util.Arrays.asList(m.getAttachNames().split(","));
        return new MessageVO(m.getId(), m.getRole(), m.getContent(), m.getReasoning(), imgs, atts,
                m.getCreatedAt() == null ? null : m.getCreatedAt().toString(), m.getClientMsgId());
    }
}