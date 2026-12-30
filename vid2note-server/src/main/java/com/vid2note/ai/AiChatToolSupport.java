package com.vid2note.ai;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

/**
 * AI 助手工具执行公共支持（2026-12-25 从 AiChatService 拆出）：
 * 参数解析、截断/兜底、时间戳、工具轮次字符预算、文案摘要与文稿数据源。
 * 只放无状态纯函数与值对象，不依赖 Spring Bean/数据库 Mapper，便于单测与复用。
 */
final class AiChatToolSupport {

    /** 单次文稿检索字符封顶（防一次吐太多烧 token） */
    static final int MAX_TOOL_FETCH_CHARS = 16000;
    /** 任务检索结果字符上限（单次调用） */
    static final int MAX_TASK_TOOL_CHARS = 12000;

    private AiChatToolSupport() {
    }

    /** 工具参数解析：{start_sec,end_sec} JSON；非法回退 [0,600]，start≥end 回退 start+600，负值钳 0 */
    static double[] parseRange(String arguments) {
        double start = 0;
        double end = 600;
        try {
            JsonNode n = new ObjectMapper().readTree(arguments == null ? "{}" : arguments);
            if (n.hasNonNull("start_sec")) {
                start = n.path("start_sec").asDouble();
            }
            if (n.hasNonNull("end_sec")) {
                end = n.path("end_sec").asDouble();
            }
        } catch (Exception ignored) {
            // 模型输出非法 JSON：回退默认区间
        }
        if (start < 0) {
            start = 0;
        }
        if (end <= start) {
            end = start + 600;
        }
        return new double[]{start, end};
    }

    /** 秒 → h:mm:ss / m:ss（工具中间态提示与文稿行前缀同口径） */
    static String fmtToolTs(double sec) {
        long s = Math.max(0, Math.round(sec));
        long h = s / 3600;
        long m = (s % 3600) / 60;
        long r = s % 60;
        return h > 0 ? String.format("%d:%02d:%02d", h, m, r) : String.format("%d:%02d", m, r);
    }

    static JsonNode parseArgs(ObjectMapper om, String arguments) {
        try {
            return om.readTree(arguments == null || arguments.isBlank() ? "{}" : arguments);
        } catch (Exception e) { /* 参数 JSON 解析失败按空对象处理 */
            return om.createObjectNode();
        }
    }

    static String text(JsonNode n, String field) {
        if (n == null || !n.hasNonNull(field)) {
            return null;
        }
        String v = n.get(field).asText(null);
        return v == null || v.isBlank() ? null : v.trim();
    }

    static Long asLong(Object o) {
        if (o == null) {
            return null;
        }
        if (o instanceof Number n) {
            return n.longValue();
        }
        try {
            return Long.parseLong(String.valueOf(o).trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    static String safe(String s) {
        return s == null ? "" : s.trim();
    }

    static String clamp(String s, int max) {
        if (s == null) {
            return "";
        }
        return s.length() <= max ? s : s.substring(0, max);
    }

    static <T> T matchByName(List<T> list, Function<T, String> nameFn, String query) {
        String q = query.trim();
        for (T x : list) {
            String n = nameFn.apply(x);
            if (n != null && n.trim().equalsIgnoreCase(q)) {
                return x;
            }
        }
        T hit = null;
        int count = 0;
        for (T x : list) {
            String n = nameFn.apply(x);
            if (n != null && n.contains(q)) {
                hit = x;
                count++;
            }
        }
        return count == 1 ? hit : null;
    }

    static void addDetail(List<String> parts, String label, String value) {
        if (value != null && !value.isBlank()) {
            parts.add(label + ":" + value);
        }
    }

    static List<Map<String, Object>> cardFields(Object... kv) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (int i = 0; i + 1 < kv.length; i += 2) {
            Map<String, Object> f = new LinkedHashMap<>();
            f.put("label", String.valueOf(kv[i]));
            f.put("value", kv[i + 1] == null ? "" : String.valueOf(kv[i + 1]));
            out.add(f);
        }
        return out;
    }

    static Map<String, Object> cardFieldsPair(String label, String value) {
        Map<String, Object> f = new LinkedHashMap<>();
        f.put("label", label);
        f.put("value", value);
        return f;
    }

    private static final Map<String, String> SETTING_LABELS = Map.ofEntries(
            Map.entry("llmNoThinking", "关闭深度思考"),
            Map.entry("noSummary", "仅生成文稿（不生成总结）"),
            Map.entry("dictProvider", "查词来源"),
            Map.entry("learnNativeLang", "第一语言"),
            Map.entry("learnSecondLang", "第二语言"),
            Map.entry("summaryVideoLanguageDefault", "总结/导图默认使用视频语言"),
            Map.entry("translationAutoSync", "原文译文同时修改自动按最新侧同步"),
            Map.entry("learnRepeatCount", "单句复读遍数"),
            Map.entry("learnRepeatPauseSec", "复读间隔（秒）"),
            Map.entry("learnPauseHidden", "后台暂停"),
            Map.entry("learnPronVoice", "发音口音"),
            Map.entry("learnListDualSub", "字幕列表同步双语"),
            Map.entry("learnChunkHints", "词块级高亮"),
            Map.entry("learnSentIpa", "整句 IPA"),
            Map.entry("learnVocabAutoPron", "词汇表展开自动发音"),
            Map.entry("regenOldHintOff", "不显示重新生成旧内容提示"),
            Map.entry("bilingualSubAuto", "自动预生成双语字幕"),
            Map.entry("summaryTsMode", "总结时间戳格式"),
            Map.entry("summaryMode", "总结方式"),
            Map.entry("regenClearLearn", "重新生成文稿清空收藏/笔记"),
            Map.entry("regenClearPrompt", "清空前弹确认提示"),
            Map.entry("subBilingualLink", "字幕双语开关联动"),
            Map.entry("speakerDiarization", "转写说话人分离"),
            Map.entry("chunkAnnotation", "词块标注生成"),
            Map.entry("punctPreferAsr", "文稿标点优先（无标点走 ASR）"),
            Map.entry("followBackfill", "订阅回填条数"),
            Map.entry("aiName", "AI 助手名称"));

    /** 设置键中文名（AI 工具报告/确认卡片展示） */
    static String settingLabel(String key) {
        return SETTING_LABELS.getOrDefault(key, key);
    }

    static String settingDisplay(String key, Object v) {
        if (v == null) {
            return "未设置";
        }
        if (v instanceof Boolean b) {
            return b ? "开" : "关";
        }
        String sv = String.valueOf(v);
        return switch (key) {
            case "dictProvider" -> dictProviderDisplay(sv);
            case "learnNativeLang", "learnSecondLang" -> learnNativeLangDisplay(sv);
            case "learnPronVoice" -> learnPronVoiceDisplay(sv);
            case "summaryTsMode" -> "range".equalsIgnoreCase(sv) ? "时间段" : "单点";
            case "summaryMode" -> "chunked".equalsIgnoreCase(sv) ? "分段摘要" : "全文单次";
            default -> sv;
        };
    }

    private static String dictProviderDisplay(String sv) {
        return switch (sv.toLowerCase()) {
            case "youdao" -> "有道";
            case "baidu" -> "百度";
            default -> "大模型";
        };
    }

    private static String learnNativeLangDisplay(String sv) {
        return switch (sv.toLowerCase()) {
            case "zh" -> "中文";
            case "en" -> "English";
            case "ja" -> "日本語";
            case "ko" -> "한국어";
            default -> sv;
        };
    }

    private static String learnPronVoiceDisplay(String sv) {
        return switch (sv.toLowerCase()) {
            case "uk" -> "英音";
            case "us" -> "美音";
            case "off" -> "关闭";
            default -> sv;
        };
    }

    static String yn(boolean b) {
        return b ? "已配置" : "未配置";
    }

    /** 文稿数据源（note 页 taskId → cues.json 一次载入；fetch 按秒区间过滤+字符封顶） */
    record TranscriptSource(long taskId, double totalSec, List<com.vid2note.asr.Cue> cues) {
        /** 取 [start,end] 区间文稿；行带【m:ss】前缀，超 MAX_TOOL_FETCH_CHARS 截断并标注 */
        String fetch(double start, double end) {
            StringBuilder sb = new StringBuilder();
            for (com.vid2note.asr.Cue c : cues) {
                if (c.e() < start || c.s() > end) {
                    continue;
                }
                String line = "【" + fmtToolTs(c.s()) + "】" + (c.t() == null ? "" : c.t().trim());
                if (sb.length() + line.length() > MAX_TOOL_FETCH_CHARS) {
                    sb.append("\n…（该区间文稿过长已截断，可缩小区间分次检索）…");
                    break;
                }
                sb.append(line).append('\n');
            }
            if (sb.isEmpty()) {
                return "（" + fmtToolTs(start) + " ~ " + fmtToolTs(end)
                        + " 区间没有文稿内容；视频总时长 " + fmtToolTs(totalSec) + "）";
            }
            return sb.toString();
        }
    }
}
