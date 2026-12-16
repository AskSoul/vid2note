package com.vid2note.pipeline;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.vid2note.asr.Cue;
import com.vid2note.common.exception.BizException;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 平台字幕文件 → 转写 Cue（秒）。按内容嗅探格式，覆盖三条下载链路：
 * B 站 AI 字幕（{body:[{from,to,content}]}）、YouTube json3（{events:[…]}）、yt-dlp 转出的 VTT/SRT。
 */
public final class SubtitleParser {

    private SubtitleParser() {
    }

    private static final ObjectMapper OM = new ObjectMapper();

    private static final Pattern TIME_LINE = Pattern.compile(
            "(\\d{1,2}):(\\d{2}):(\\d{2})[.,](\\d{1,3})\\s*-->\\s*(\\d{1,2}):(\\d{2}):(\\d{2})[.,](\\d{1,3})");

    public static List<Cue> parse(Path file) {
        String content;
        try {
            content = Files.readString(file, StandardCharsets.UTF_8).trim();
        } catch (IOException e) {
            throw new BizException("字幕文件读取失败: " + file.getFileName());
        }
        if (content.startsWith("{")) {
            try {
                JsonNode root = OM.readTree(content);
                if (root.has("body")) {
                    return fromBilibiliJson(root);
                }
                if (root.has("events")) {
                    return fromJson3(root);
                }
            } catch (IOException e) {
                throw new BizException("字幕 JSON 解析失败");
            }
        }
        if (content.contains("-->")) {
            return fromTimedText(content);
        }
        throw new BizException("无法识别的字幕格式: " + file.getFileName());
    }

    /** B 站 AI 字幕：{"body":[{"from":1.2,"to":3.4,"content":"…"}]}（秒） */
    private static List<Cue> fromBilibiliJson(JsonNode root) {
        List<Cue> cues = new ArrayList<>();
        for (JsonNode item : root.path("body")) {
            double s = item.path("from").asDouble(-1);
            double e = item.path("to").asDouble(-1);
            String t = item.path("content").asText("").trim();
            if (s >= 0 && e > s && !t.isEmpty()) {
                cues.add(new Cue(s, e, t));
            }
        }
        return cues;
    }

    /** YouTube json3：{"events":[{"tStartMs":1200,"dDurationMs":2200,"segs":[{"utf8":"…"}]}]} */
    private static List<Cue> fromJson3(JsonNode root) {
        List<Cue> cues = new ArrayList<>();
        for (JsonNode ev : root.path("events")) {
            if (!ev.hasNonNull("segs")) {
                continue; // 窗口/提示事件无文本段
            }
            double s = ev.path("tStartMs").asLong(-1) / 1000.0;
            double d = ev.path("dDurationMs").asLong(0) / 1000.0;
            StringBuilder sb = new StringBuilder();
            for (JsonNode seg : ev.path("segs")) {
                sb.append(seg.path("utf8").asText(""));
            }
            String t = clean(sb.toString());
            if (s >= 0 && d > 0 && !t.isEmpty()) {
                cues.add(new Cue(s, s + d, t));
            }
        }
        return cues;
    }

    /** WebVTT/SRT：空行分块，时间行后跟文本（可能多行） */
    private static List<Cue> fromTimedText(String content) {
        List<Cue> cues = new ArrayList<>();
        for (String block : content.split("\\R\\R+")) {
            Matcher m = TIME_LINE.matcher(block);
            if (!m.find()) {
                continue;
            }
            double s = timeSec(m.group(1), m.group(2), m.group(3), m.group(4));
            double e = timeSec(m.group(5), m.group(6), m.group(7), m.group(8));
            int lineEnd = block.indexOf('\n', m.end());
            String t = lineEnd >= 0 ? clean(block.substring(lineEnd + 1)) : "";
            if (!t.isEmpty() && e > s) {
                cues.add(new Cue(s, e, t));
            }
        }
        return cues;
    }

    private static double timeSec(String h, String m, String s, String ms) {
        return Integer.parseInt(h) * 3600 + Integer.parseInt(m) * 60
                + Integer.parseInt(s) + Integer.parseInt(ms) / 1000.0;
    }

    /** 去 VTT 内联标签/HTML 实体，折叠空白 */
    private static String clean(String t) {
        t = t.replaceAll("<[^>]+>", " ");
        t = t.replace("\\n", " ");
        t = t.replaceAll("&nbsp;?", " ")
                .replace("&amp;", "&")
                .replace("&lt;", "<")
                .replace("&gt;", ">")
                .replace("&quot;", "\"")
                .replace("&#39;", "'");
        return t.replaceAll("\\s+", " ").trim();
    }
}
