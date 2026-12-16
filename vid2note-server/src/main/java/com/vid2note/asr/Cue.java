package com.vid2note.asr;

import com.fasterxml.jackson.annotation.JsonInclude;

/**
 * 转写 Cue：一句话（SRT 中的一条），时间单位为秒。
 * spk=说话人全局编号（说话人分离开启时由豆包聚类产生，按首次出现顺序从 0 重排）；
 * null=无说话人信息（普通转写/平台字幕直读/FunASR 兜底），前端不显示徽标。
 * brk=强制句边界（编辑拆行/换行拆句产生的 cue 置 true）：前端 groupSentences 遇到它收句——
 * 拆出的中间行通常没有句末标点，旧逻辑会按宽度上限把它们并回一句（单句复读回不到拆句粒度）。
 * NON_NULL 保持 cues.json 兼容：旧数据无这两个字段，新数据也不写冗余键。
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record Cue(double s, double e, String t, Integer spk, Boolean brk) {

    public Cue(double s, double e, String t) {
        this(s, e, t, null, null);
    }

    public Cue(double s, double e, String t, Integer spk) {
        this(s, e, t, spk, null);
    }
}
