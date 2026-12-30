package com.vid2note.ai;

import java.util.Locale;

/**
 * #93（2026-12-20）AI 助手写操作权限与思考深度参数策略（纯函数，便于单测与复用）。
 */
final class AiChatPolicy {

    static final String PERM_CONFIRM = "confirm";
    static final String PERM_AUTO = "auto";
    static final String PERM_FULL = "full";

    private AiChatPolicy() {
    }

    /** 归一确认粒度：缺省/空白/未知值统一回退 confirm（2026-12-20 用户需求：操作方式默认变更前确认） */
    static String normPermissionMode(String m) {
        if (m == null) {
            return PERM_CONFIRM;
        }
        String v = m.trim().toLowerCase();
        if ("auto".equals(v)) {
            return PERM_AUTO;
        }
        if ("full".equals(v)) {
            return PERM_FULL;
        }
        return PERM_CONFIRM;
    }

    /**
     * 2026-12-21 模型面板思考深度参数白名单：off=不思考 / low / high / max；空或非法=未指定（跟随全局设置）。
     * 大小写与首尾空格容错。
     */
    static String normThinkingDepth(String raw) {
        if (raw == null) {
            return null;
        }
        String v = raw.trim().toLowerCase(Locale.ROOT);
        return switch (v) {
            case "off", "low", "high", "max" -> v;
            default -> null;
        };
    }

    /** 判断思考深度参数被网关拒绝（400/422 参数错误）：用于去掉 reasoning_effort 降级重试一次 */
    static boolean isThinkingParamError(String msg) {
        if (msg == null) {
            return false;
        }
        String m = msg.toLowerCase(Locale.ROOT);
        boolean status = m.contains("(400)") || m.contains("(422)")
                || m.contains("http 400") || m.contains("http 422");
        if (!status) {
            return false;
        }
        return m.contains("reasoning_effort") || m.contains("enable_thinking") || m.contains("unknown field")
                || m.contains("unknown param") || m.contains("unrecognized") || m.contains("unsupported")
                || m.contains("extra field") || m.contains("invalid parameter") || m.contains("invalid_parameter")
                || m.contains("不支持") || m.contains("未知");
    }

    static boolean needsConfirm(String mode, boolean highRisk) {
        if (PERM_FULL.equals(mode)) {
            return false;
        }
        if (PERM_AUTO.equals(mode)) {
            return highRisk;
        }
        return true;
    }

    static boolean isWriteTool(String name) {
        return "update_setting".equals(name) || "task_action".equals(name)
                || "create_group".equals(name) || "create_task".equals(name);
    }
}
