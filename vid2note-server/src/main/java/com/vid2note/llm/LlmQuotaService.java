package com.vid2note.llm;

import com.vid2note.common.exception.BizException;
import com.vid2note.common.kv.KvStore;
import com.vid2note.config.AppProperties;
import com.vid2note.user.User;
import com.vid2note.user.UserMapper;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.LocalDate;
import java.util.List;

/**
 * 买家在线 LLM 调用日限额（C 端素材库）：AI 讲解 + LLM 查词兜底共用计数。
 * 查词主走本地词典（ECDICT 毫秒级零成本）不计数；员工账号不限。
 */
@Service
public class LlmQuotaService {

    private final KvStore kv;
    private final UserMapper userMapper;
    private final AppProperties props;

    public LlmQuotaService(KvStore kv, UserMapper userMapper, AppProperties props) {
        this.kv = kv;
        this.userMapper = userMapper;
        this.props = props;
    }

    /** 超限抛 42901（前端引导明日再来）；计数 key 按自然日 TTL 1 天自动清零 */
    public void check(long userId) {
        User u = userMapper.selectById(userId);
        if (u == null || !User.ROLE_BUYER.equals(u.getRole())) {
            return; // 员工不限
        }
        int limit = props.getBuyer().getLlmDailyLimit();
        String key = "v2n:llm:" + userId + ":" + LocalDate.now();
        long n = kv.increment(key, Duration.ofDays(1));
        if (n > limit) {
            throw BizException.rateLimited("今日 AI 使用次数已用完（每日 " + limit + " 次），明天再来吧");
        }
    }

    /** 管理员 AI 助手日限（2026-11-16）：同一 kv 自然日计数口径，独立 key + 独立上限（管理员对话成本高，100/日兜底防滥用） */
    private static final int ADMIN_AI_DAILY_LIMIT = 100;

    public void checkAdmin(long userId) {
        if (isExempt(userId)) {
            return; // 豁免名单（vid2note.ai.exempt-emails，默认主账号）：不计数不限次（2026-11-17 #14）
        }
        String key = "v2n:llm:admin:" + userId + ":" + LocalDate.now();
        long n = kv.increment(key, Duration.ofDays(1));
        if (n > ADMIN_AI_DAILY_LIMIT) {
            throw BizException.rateLimited("今日 AI 助手使用次数已用完（每日 " + ADMIN_AI_DAILY_LIMIT + " 次）");
        }
    }

    /** AI 豁免名单判定：账号绑定邮箱（大小写不敏感）命中 vid2note.ai.exempt-emails 即豁免 */
    public boolean isExempt(long userId) {
        List<String> allow = props.getAi().getExemptEmails();
        if (allow == null || allow.isEmpty()) {
            return false;
        }
        User u = userMapper.selectById(userId);
        if (u == null || u.getEmail() == null || u.getEmail().isBlank()) {
            return false;
        }
        String email = u.getEmail().trim().toLowerCase();
        for (String e : allow) {
            if (e != null && e.trim().toLowerCase().equals(email)) {
                return true;
            }
        }
        return false;
    }
}
