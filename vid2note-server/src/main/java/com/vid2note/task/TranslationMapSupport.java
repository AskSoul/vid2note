package com.vid2note.task;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;

/**
 * 导图翻译的节点文字遍历/回填与模型返回数组解析（纯逻辑辅助，不读写文件）。
 */
final class TranslationMapSupport {

    private TranslationMapSupport() {
    }

    /** 按树先序收集节点 content（不包含 children/source/t 等字段名，供翻译与源语言检测复用） */
    static void collectContents(JsonNode node, List<String> out) {
        if (node == null || !node.isObject()) {
            return;
        }
        out.add(node.path("content").asText(""));
        JsonNode children = node.get("children");
        if (children != null && children.isArray()) {
            for (JsonNode child : children) {
                collectContents(child, out);
            }
        }
    }

    static void replaceContents(JsonNode node, Iterator<String> it) {
        if (node == null || !node.isObject() || !it.hasNext()) {
            return;
        }
        ((com.fasterxml.jackson.databind.node.ObjectNode) node).put("content", it.next());
        JsonNode children = node.get("children");
        if (children != null && children.isArray()) {
            for (JsonNode child : children) {
                replaceContents(child, it);
            }
        }
    }

    /** 只按节点文字（content）检测导图源语言：不把 map.json 的英文字段名计入，无法识别返回 null */
    static String detectSourceLang(JsonNode root) {
        List<String> contents = new ArrayList<>();
        collectContents(root, contents);
        return TranslationLanguageSupport.detect(String.join("\n", contents));
    }

    static List<String> parseTranslatedArray(ObjectMapper om, String raw, int expected) {
        if (raw == null) {
            return null;
        }
        int start = raw.indexOf('[');
        int end = raw.lastIndexOf(']');
        if (start < 0 || end <= start) {
            return null;
        }
        try {
            JsonNode arr = om.readTree(raw.substring(start, end + 1));
            if (arr == null || !arr.isArray() || arr.size() != expected) {
                return null;
            }
            List<String> out = new ArrayList<>(expected);
            for (JsonNode item : arr) {
                if (!item.isTextual() || item.asText().isBlank()) {
                    return null;
                }
                out.add(item.asText().trim());
            }
            return out;
        } catch (Exception e) {
            return null;
        }
    }
}