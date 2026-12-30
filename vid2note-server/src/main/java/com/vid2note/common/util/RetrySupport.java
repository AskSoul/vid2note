package com.vid2note.common.util;

/**
 * LLM/ASR 重试辅助：集中尝试次数判定与退避时长公式，调用方各自保留原有的
 * 异常类型、中断处理与测试覆写点（不改变既有重试语义）。
 */
public final class RetrySupport {
    private RetrySupport() {
    }

    /** 第 attempt 次尝试（从 1 开始）之后是否还有下一次机会 */
    public static boolean hasMoreAttempts(int attempt, int maxAttempts) {
        return attempt < maxAttempts;
    }

    /** 平方退避：baseMs * attempt^2（attempt 从 1 开始，如 2s/8s） */
    public static long quadraticDelayMs(int attempt, long baseMs) {
        return baseMs * (long) attempt * attempt;
    }

    /** 线性退避：baseMs * step（step 可按调用方既有口径传 attempt 或 attempt+1） */
    public static long linearDelayMs(int step, long baseMs) {
        return baseMs * step;
    }
}