package com.vid2note.learn;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.vid2note.auth.LoginUser;
import com.vid2note.common.exception.BizException;
import com.vid2note.learn.dto.WordbookVO;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 多生词本管理：创建/重命名/删除/选为当前收词本/封面拖拽排序。
 * 每用户至少一本（首次访问自动建「默认生词本」并选中）；查词收藏（saveWord）进「当前收词本」。
 */
@Service
public class WordbookService {

    /** 初始（默认）生词本名称 */
    public static final String DEFAULT_NAME = "默认生词本";
    /** 每用户生词本数量上限 */
    private static final int MAX_BOOKS = 50;
    /** 封面预览词数量 */
    private static final int PREVIEW_LIMIT = 8;
    private static final int MAX_NAME_LEN = 32;
    private static final DateTimeFormatter TS = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private final LearnWordbookMapper bookMapper;
    private final LearnWordMapper wordMapper;

    public WordbookService(LearnWordbookMapper bookMapper, LearnWordMapper wordMapper) {
        this.bookMapper = bookMapper;
        this.wordMapper = wordMapper;
    }

    /** 生词本列表（board_order 升序），确保至少有默认本；附词数与封面预览词 */
    public List<WordbookVO> list(long userId) {
        ensureDefault(userId);
        List<LearnWordbook> books = bookMapper.selectList(new LambdaQueryWrapper<LearnWordbook>()
                .eq(LearnWordbook::getUserId, userId)
                .orderByAsc(LearnWordbook::getBoardOrder)
                .orderByAsc(LearnWordbook::getId));
        // 一次拉全部生词的 (book_id, word, created_at)，按本聚合词数与最近加入的预览词
        List<LearnWord> words = wordMapper.selectList(new LambdaQueryWrapper<LearnWord>()
                .select(LearnWord::getBookId, LearnWord::getWord, LearnWord::getCreatedAt)
                .eq(LearnWord::getUserId, userId)
                .orderByDesc(LearnWord::getCreatedAt));
        Map<Long, Integer> counts = new LinkedHashMap<>();
        Map<Long, List<String>> previews = new LinkedHashMap<>();
        for (LearnWord w : words) {
            if (w.getBookId() == null) {
                continue;
            }
            counts.merge(w.getBookId(), 1, Integer::sum);
            List<String> p = previews.computeIfAbsent(w.getBookId(), k -> new ArrayList<>());
            if (p.size() < PREVIEW_LIMIT) {
                p.add(w.getWord());
            }
        }
        return books.stream()
                .map(b -> toVO(b, counts.getOrDefault(b.getId(), 0), previews.getOrDefault(b.getId(), List.of())))
                .toList();
    }

    public WordbookVO create(long userId, String name) {
        String n = normalizeName(name);
        Long count = bookMapper.selectCount(new LambdaQueryWrapper<LearnWordbook>()
                .eq(LearnWordbook::getUserId, userId));
        if (count != null && count >= MAX_BOOKS) {
            throw new BizException("生词本数量已达上限（" + MAX_BOOKS + " 个）");
        }
        ensureNameFree(userId, n, 0);
        LearnWordbook book = new LearnWordbook();
        book.setUserId(userId);
        book.setName(n);
        book.setSelected(0);
        book.setBoardOrder(nextOrder(userId));
        book.setCreatedAt(java.time.LocalDateTime.now());
        bookMapper.insert(book);
        return toVO(book, 0, List.of());
    }

    public WordbookVO rename(long userId, long id, String name) {
        String n = normalizeName(name);
        LearnWordbook book = mustOwned(userId, id);
        ensureNameFree(userId, n, id);
        book.setName(n);
        bookMapper.updateById(book);
        return toVO(book, -1, List.of());
    }

    /** 删除生词本：连同本内生词一起删除；删的是当前收词本时自动选中排序第一的剩余本 */
    public void delete(long userId, long id) {
        LearnWordbook book = mustOwned(userId, id);
        wordMapper.delete(new LambdaQueryWrapper<LearnWord>()
                .eq(LearnWord::getUserId, userId)
                .eq(LearnWord::getBookId, id));
        bookMapper.deleteById(id);
        if (book.getSelected() != null && book.getSelected() == 1) {
            LearnWordbook first = bookMapper.selectOne(new LambdaQueryWrapper<LearnWordbook>()
                    .eq(LearnWordbook::getUserId, userId)
                    .orderByAsc(LearnWordbook::getBoardOrder)
                    .orderByAsc(LearnWordbook::getId)
                    .last("LIMIT 1"));
            if (first != null) {
                first.setSelected(1);
                bookMapper.updateById(first);
            }
        }
    }

    /** 选为当前收词本（每用户唯一） */
    @Transactional
    public void select(long userId, long id) {
        mustOwned(userId, id);
        bookMapper.update(null, new LambdaUpdateWrapper<LearnWordbook>()
                .eq(LearnWordbook::getUserId, userId)
                .set(LearnWordbook::getSelected, 0));
        bookMapper.update(null, new LambdaUpdateWrapper<LearnWordbook>()
                .eq(LearnWordbook::getId, id)
                .eq(LearnWordbook::getUserId, userId)
                .set(LearnWordbook::getSelected, 1));
    }

    /** 封面拖拽排序：items=按新顺序排列的生词本 id（未包含的本保留原序） */
    public void saveOrder(long userId, List<Long> items) {
        if (items == null || items.isEmpty()) {
            return;
        }
        int order = 0;
        for (Long id : items) {
            if (id == null) {
                continue;
            }
            bookMapper.update(null, new LambdaUpdateWrapper<LearnWordbook>()
                    .eq(LearnWordbook::getId, id)
                    .eq(LearnWordbook::getUserId, userId)
                    .set(LearnWordbook::getBoardOrder, order++));
        }
    }

    /** 当前收词本 id（无选中时自动选中排序第一的本并返回） */
    public long currentBookId(long userId) {
        ensureDefault(userId);
        LearnWordbook selected = bookMapper.selectOne(new LambdaQueryWrapper<LearnWordbook>()
                .eq(LearnWordbook::getUserId, userId)
                .eq(LearnWordbook::getSelected, 1)
                .orderByAsc(LearnWordbook::getId)
                .last("LIMIT 1"));
        if (selected != null) {
            return selected.getId();
        }
        LearnWordbook first = bookMapper.selectOne(new LambdaQueryWrapper<LearnWordbook>()
                .eq(LearnWordbook::getUserId, userId)
                .orderByAsc(LearnWordbook::getBoardOrder)
                .orderByAsc(LearnWordbook::getId)
                .last("LIMIT 1"));
        if (first == null) {
            // 理论不可达（ensureDefault 已兜底），防御返回 0 由调用方报错
            throw new BizException("生词本不存在");
        }
        first.setSelected(1);
        bookMapper.updateById(first);
        return first.getId();
    }

    /** 生词本归属校验 */
    public LearnWordbook mustOwned(long userId, long id) {
        LearnWordbook book = bookMapper.selectById(id);
        if (book == null || !book.getUserId().equals(userId)) {
            throw new BizException("生词本不存在");
        }
        return book;
    }

    /** 每用户至少一本：一本都没有时建「默认生词本」并选中 */
    private void ensureDefault(long userId) {
        Long count = bookMapper.selectCount(new LambdaQueryWrapper<LearnWordbook>()
                .eq(LearnWordbook::getUserId, userId));
        if (count != null && count > 0) {
            return;
        }
        LearnWordbook book = new LearnWordbook();
        book.setUserId(userId);
        book.setName(DEFAULT_NAME);
        book.setSelected(1);
        book.setBoardOrder(0);
        book.setCreatedAt(java.time.LocalDateTime.now());
        bookMapper.insert(book);
    }

    private void ensureNameFree(long userId, String name, long excludeId) {
        Long count = bookMapper.selectCount(new LambdaQueryWrapper<LearnWordbook>()
                .eq(LearnWordbook::getUserId, userId)
                .eq(LearnWordbook::getName, name)
                .ne(excludeId > 0, LearnWordbook::getId, excludeId));
        if (count != null && count > 0) {
            throw new BizException("已存在同名生词本");
        }
    }

    private int nextOrder(long userId) {
        LearnWordbook last = bookMapper.selectOne(new LambdaQueryWrapper<LearnWordbook>()
                .eq(LearnWordbook::getUserId, userId)
                .orderByDesc(LearnWordbook::getBoardOrder)
                .last("LIMIT 1"));
        return last == null || last.getBoardOrder() == null ? 0 : last.getBoardOrder() + 1;
    }

    private static WordbookVO toVO(LearnWordbook b, int wordCount, List<String> preview) {
        return new WordbookVO(b.getId(), b.getName(),
                b.getSelected() != null && b.getSelected() == 1,
                Math.max(wordCount, 0), preview,
                b.getBoardOrder() == null ? 0 : b.getBoardOrder(),
                b.getCreatedAt() == null ? "" : b.getCreatedAt().format(TS));
    }

    private static String normalizeName(String name) {
        String n = name == null ? "" : name.trim();
        if (n.isEmpty()) {
            throw new BizException("请输入生词本名称");
        }
        if (n.length() > MAX_NAME_LEN) {
            throw new BizException("名称过长（上限 " + MAX_NAME_LEN + " 字）");
        }
        return n;
    }
}
