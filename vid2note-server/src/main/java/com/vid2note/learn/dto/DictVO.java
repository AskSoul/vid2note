package com.vid2note.learn.dto;

import java.util.List;

/**
 * 查词结果（悬浮窗按有道词典样式渲染）：
 * provider=llm 时 senses 为词性分组的词典释义（含音标/网络释义/例句）；
 * provider=youdao/baidu 时为翻译平台返回的释义行（无音标）；
 * provider=dict 时 forms 为词形变化（来自 ECDICT exchange：过去式/过去分词/现在分词/第三人称单数/复数/比较级/最高级）。
 */
public record DictVO(
        String provider,
        String word,
        /** 还原后的原形（如查询 meaning 返回 mean），与 word 相同或为空时不展示 */
        String lemma,
        String uk,
        String us,
        List<Sense> senses,
        List<WebSense> web,
        Example example,
        /** 词形变化（仅本地词典来源），展开「更多释义」时展示 */
        List<WordForm> forms,
        /** 释义来源：词典名（本地词典）或模型名（大模型生成），前端右下角展示 */
        String source) {

    public record Sense(String pos, String def) {
    }

    public record WebSense(String key, String def) {
    }

    public record Example(String en, String zh) {
    }

    public record WordForm(String label, String word) {
    }
}
