package com.vid2note.common.util;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import com.vid2note.asr.Cue;

public final class SrtUtil {

    private SrtUtil() {
    }

    private static final Pattern ANSI = Pattern.compile("\\u001B\\[[0-9;]*m");

    public static String stripAnsi(String s) {
        return s == null ? "" : ANSI.matcher(s).replaceAll("");
    }

    public static String urlEncode(String s) {
        return URLEncoder.encode(s, StandardCharsets.UTF_8).replace("+", "%20");
    }

    public static String formatTime(double seconds) {
        if (seconds < 0) {
            seconds = 0;
        }
        long total = (long) seconds;
        long ms = Math.round((seconds - total) * 1000);
        if (ms >= 1000) {
            total += 1;
            ms = 0;
        }
        long h = total / 3600;
        long m = (total % 3600) / 60;
        long s = total % 60;
        return "%02d:%02d:%02d,%03d".formatted(h, m, s, ms);
    }

    /** 供前端等处使用的 mm:ss 短格式 */
    public static String shortTime(double seconds) {
        long total = (long) seconds;
        long h = total / 3600;
        long m = (total % 3600) / 60;
        long s = total % 60;
        return h > 0 ? "%d:%02d:%02d".formatted(h, m, s) : "%02d:%02d".formatted(m, s);
    }

    public static String matchGroup(String text, Pattern p) {
        Matcher m = p.matcher(text);
        return m.find() ? m.group(1) : null;
    }

    /** Cue 列表 → SRT 字幕文本（F5.2） */
    public static String toSrt(List<Cue> cues) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < cues.size(); i++) {
            Cue c = cues.get(i);
            sb.append(i + 1).append('\n')
                    .append(formatTime(c.s())).append(" --> ").append(formatTime(c.e())).append('\n')
                    .append(c.t() == null ? "" : c.t().trim()).append("\n\n");
        }
        return sb.toString();
    }
}
