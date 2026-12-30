package com.vid2note.pipeline;

import com.vid2note.asr.Cue;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 导图节点时间锚点确定性校验（2026-12-28 #107，2026-12-29 #110 提高覆盖，纯逻辑不调用 LLM）：
 * 用 cues 文稿对节点文字做关键词/窗口匹配——模型给的合法 t（时长范围内）保留，仅当附近窗口未命中且有明确更强匹配证据时纠正；
 * 无 t 时强匹配优先，未达强匹配但有弱匹配（至少命中 1 个 token）回退最佳匹配时间；完全无命中保持 null 不编造；超时长丢弃；
 * 子节点先校验，父节点自身不可靠时取子节点最早可靠锚点。
 * 匹配 token：英文/数字词（长度≥2，去停用词）+ 中文连续段二元组；按命中权重评分。
 */
public final class MindmapTimeGrounder {

    private static final double NEAR_WINDOW_SEC = 20.0;
    private static final int DURATION_SLACK_SEC = 5;
    private static final Set<String> STOP_WORDS = Set.of(
            "the", "a", "an", "of", "to", "in", "and", "or", "is", "are", "be", "on", "for", "with",
            "at", "by", "from", "as", "that", "this", "it", "its", "their", "his", "her", "was",
            "were", "will", "can", "not", "but", "have", "has", "had", "we", "you", "they");

    private MindmapTimeGrounder() {
    }

    private record Unit(int index, int startSec, double s, double e, Set<String> tokens) {
    }

    private record Match(int unitIndex, int sec, double score, double ratio, boolean strong) {
        static final Match NONE = new Match(-1, -1, 0, 0, false);
    }

    private static final class Profile {
        final Map<String, Integer> tokens = new HashMap<>();
        double totalWeight = 0;
    }

    /** 校验整棵树并返回同一对象（原地更新 t） */
    public static MindmapParser.Node ground(MindmapParser.Node tree, List<Cue> cues) {
        return ground(tree, cues, maxDuration(cues));
    }

    public static MindmapParser.Node ground(MindmapParser.Node tree, List<Cue> cues, double durationSec) {
        if (tree == null) {
            return null;
        }
        List<Unit> units = buildUnits(cues, durationSec);
        groundRecursive(tree, units, durationSec);
        return tree;
    }

    private static void groundRecursive(MindmapParser.Node node, List<Unit> units, double durationSec) {
        for (MindmapParser.Node child : node.getChildren()) {
            groundRecursive(child, units, durationSec);
        }
        Profile profile = profileOf(node.getContent());
        Match best = bestMatch(profile, units);
        Integer existing = validExisting(node.getT(), durationSec);
        node.setT(resolveT(existing, profile, best, units));
        if (node.getT() == null) {
            Integer earliest = earliestChildAnchor(node);
            if (earliest != null) {
                node.setT(earliest);
            }
        }
    }

    private static Integer earliestChildAnchor(MindmapParser.Node node) {
        Integer earliest = null;
        for (MindmapParser.Node child : node.getChildren()) {
            Integer t = child.getT();
            if (t != null && (earliest == null || t < earliest)) {
                earliest = t;
            }
        }
        return earliest;
    }

    private static Integer validExisting(Integer t, double durationSec) {
        if (t == null || t < 0) {
            return null;
        }
        if (durationSec > 0 && t > (int) Math.ceil(durationSec) + DURATION_SLACK_SEC) {
            return null;
        }
        return t;
    }

    private static Integer resolveT(Integer existing, Profile profile, Match best, List<Unit> units) {
        if (existing != null) {
            Unit near = nearUnit(units, existing);
            double nearScore = near == null ? 0 : scoreAt(profile, near);
            double nearRatio = profile.totalWeight == 0 ? 0 : nearScore / profile.totalWeight;
            boolean bestStronger = best.strong && (near == null || nearScore == 0
                    || (best.score > nearScore
                    && (best.ratio >= nearRatio + 0.25 || best.score >= nearScore + 2)));
            return bestStronger ? best.sec : existing;
        }
        if (best.strong) {
            return best.sec;
        }
        return best.score() > 0 ? best.sec : null;
    }

    private static Unit nearUnit(List<Unit> units, int t) {
        Unit nearest = null;
        double nearestDist = Double.MAX_VALUE;
        for (Unit u : units) {
            if (t >= u.s - DURATION_SLACK_SEC && t <= u.e + DURATION_SLACK_SEC) {
                return u;
            }
            double dist = Math.abs(u.s - t);
            if (dist < nearestDist) {
                nearestDist = dist;
                nearest = u;
            }
        }
        return nearestDist <= NEAR_WINDOW_SEC ? nearest : null;
    }

    private static Match bestMatch(Profile p, List<Unit> units) {
        if (p.totalWeight <= 0) {
            return Match.NONE;
        }
        Match best = Match.NONE;
        for (Unit u : units) {
            double score = scoreAt(p, u);
            if (score > best.score()) {
                double ratio = score / p.totalWeight;
                boolean strong = score >= 3 || (p.totalWeight <= 2 && ratio >= 0.5)
                        || (ratio >= 0.6 && score >= 2);
                best = new Match(u.index(), u.startSec(), score, ratio, strong);
            }
        }
        return best;
    }

    private static double scoreAt(Profile p, Unit u) {
        double score = 0;
        for (Map.Entry<String, Integer> e : p.tokens.entrySet()) {
            if (u.tokens().contains(e.getKey())) {
                score += e.getValue();
            }
        }
        return score;
    }

    private static List<Unit> buildUnits(List<Cue> cues, double durationSec) {
        List<Unit> units = new ArrayList<>();
        if (cues == null) {
            return units;
        }
        int idx = 0;
        for (Cue c : cues) {
            if (c == null || c.t() == null || c.t().isBlank() || c.s() < 0) {
                continue;
            }
            if (durationSec > 0 && c.s() > durationSec + DURATION_SLACK_SEC) {
                continue;
            }
            Set<String> tokens = profileOf(c.t()).tokens.keySet();
            if (tokens.isEmpty()) {
                continue;
            }
            units.add(new Unit(idx++, (int) Math.max(0, Math.floor(c.s())), c.s(), c.e(), tokens));
        }
        return units;
    }

    private static double maxDuration(List<Cue> cues) {
        double max = 0;
        if (cues != null) {
            for (Cue c : cues) {
                if (c != null && c.e() > max) {
                    max = c.e();
                }
            }
        }
        return max;
    }

    static Profile profileOf(String text) {
        Profile p = new Profile();
        String norm = normalize(text);
        if (norm.isEmpty()) {
            return p;
        }
        for (String word : norm.split("\\s+")) {
            if (word.isEmpty()) {
                continue;
            }
            boolean cjk = isCjk(word.charAt(0));
            if (cjk) {
                addCjkBigrams(word, p);
            } else if (word.length() >= 2 && !STOP_WORDS.contains(word)) {
                addToken(p, word, word.length() >= 4 ? 2 : 1);
            }
        }
        return p;
    }

    private static void addCjkBigrams(String run, Profile p) {
        if (run.length() < 2) {
            return;
        }
        for (int i = 0; i + 1 < run.length(); i++) {
            addToken(p, run.substring(i, i + 2), 1);
        }
    }

    private static void addToken(Profile p, String token, int weight) {
        if (!p.tokens.containsKey(token)) {
            p.totalWeight += weight;
        }
        p.tokens.merge(token, weight, Math::max);
    }

    private static boolean isCjk(char c) {
        return c >= 0x4E00 && c <= 0x9FFF;
    }

    private static String normalize(String text) {
        if (text == null) {
            return "";
        }
        String s = text.toLowerCase(Locale.ROOT)
                .replaceAll("<[^>]+>", " ")
                .replace("&amp;", " ").replace("&lt;", " ").replace("&gt;", " ")
                .replace("&quot;", " ").replace("&#39;", " ");
        StringBuilder out = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (Character.isLetterOrDigit(c) || isCjk(c)) {
                out.append(c);
            } else {
                out.append(' ');
            }
        }
        // 中文字符间插入空格：保证 split 后中文连续段单独处理；英文单词保持整体
        StringBuilder spaced = new StringBuilder(out.length() + 8);
        char prev = 0;
        for (int i = 0; i < out.length(); i++) {
            char c = out.charAt(i);
            if (prev != 0 && (isCjk(c) != isCjk(prev)) && c != ' ' && prev != ' ') {
                spaced.append(' ');
            }
            spaced.append(c);
            prev = c;
        }
        return spaced.toString().trim().replaceAll("\\s+", " ");
    }
}