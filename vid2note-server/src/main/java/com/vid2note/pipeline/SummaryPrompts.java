package com.vid2note.pipeline;

import java.util.regex.Pattern;

/**
 * 总结 Prompt 模板（技术文档 §5.4，F6.1/F6.2）。
 * 内置模板两种（2026-12-25 起）：标准总结（摘要 + 核心要点 + 内容梳理）/ 灵活总结（按内容自定结构）；
 * >0 = 用户自定义模板。
 * 两种内置模板的结构文案可在设置→总结模板中查看修改（覆盖存 user_setting，NULL=内置文案），
 * 「总结定位」时间标记要求始终由系统按用户设置（point=单点【12:34】默认，range=时间段【12:34-13:20】）
 * 动态拼接在末尾，不写进结构文案——切换总结定位格式对修改过的模板同样生效。
 *
 * ★2026-12-25 用户口径：一切服务于用户理解视频内容，不以字数/小节数/要点条数等硬配额压总结；
 * 下线「内容总结」(-2)，保留「标准总结」(0) 与「灵活总结」(-1)；
 * 平台约束改为原则式（qualityRule）：结论先行、全面精要、不设字数上限、不写论文式套话。
 *
 * ★层级结构：总结按内容逻辑使用合法 Markdown 多级标题（## 为主板块，### 主题，#### 子主题，
 * 确有需要可继续到 #####/######；不设层级/条数配额、不为凑层级造标题）；长文稿 map / 分层 reduce
 * 中间整理同样保留主题分组，最终 reduce 按系统提示词结构重建层级，导图解析器按 H1–H6 标题栈保留树形层级。
 */
public final class SummaryPrompts {

    private SummaryPrompts() {
    }

    /** 内置「灵活总结」在任务上的模板 id（null/0=标准总结，>0=自定义模板 summary_template.id） */
    public static final long FLEXIBLE_TEMPLATE_ID = -1L;

    /**
     * 说话人分离附加规则（2026-11-03）：转写启用了说话人聚类时，文稿行首会带「说话人N:」前缀，
     * 该规则追加在任一模板的系统提示词之后，指导模型区分观点归属；无说话人标记的任务不追加。
     */
    public static final String SPEAKER_RULE = """

            说话人区分：文稿中部分或全部行首带有「说话人N:」标记，表示该行内容出自不同声音的发言人（按声纹自动区分，编号不代表身份）。总结时请区分不同发言人的观点与分工，可依据称呼、谈话内容推断身份（如主持人/嘉宾/记者/讲者）并优先用推断的身份指代；无法推断时用「发言人N」。若全篇实际只有一位发言人，忽略该标记。""";

    /** 标准总结结构文案（不含时间标记要求，可被用户覆盖）：摘要 + 核心要点 + 内容梳理 */
    public static final String STANDARD_STRUCTURE = """
            你是专业的视频笔记助手。你的任务不是复述或压缩视频，而是帮助没看过视频的读者快速、准确地理解视频内容：抓住核心结论，讲清关键理由、前提和依据，保留对理解真正有帮助的细节。不要写论文式的套话，也不要只描述视频“讲了什么”。

            请按以下 Markdown 结构输出：

            ## 摘要
            用简短的一段话概括全片最核心的结论或价值，让没看过视频的人快速抓住重点。
            - 能一句话说清就一句话；需要交代条件、范围或多个并列核心结论时，可以多说几句，不必强行压成一句；
            - 只写核心结论/价值，不写过程细节，不展开成复述；
            - 保持简短，不写成第二份总结。

            ## 核心要点
            - 列出全片最重要的核心结论，按重要性排序；
            - 有几条就写几条，不预设条数：不为凑数拆条或重复，也不为少写合并不同结论；
            - 每条说清一个完整观点，必要时附上关键依据、数据或例子，避免口号式短语。

            ## 内容梳理
            按视频实际内容的逻辑主题组织，不按视频时间顺序逐段复述。
            - 用 `###` 小标题划分主题小节；一个主题内部如果还有相对独立的子主题，用 `####` 继续展开；确有更细层次时可继续使用 `#####`、`######`；
            - 标题层级由内容逻辑决定：有独立子主题才细分，没有就用段落或要点讲清；不为凑层级造标题，不预设节数、层级数，也不设条数配额；
            - 每个标题独占一行，使用 `#` 加空格表达层级，层级逐级使用、不跳级；标题直接写明主题，不使用“第一部分”“其他内容”这类空泛标题；
            - 每个标题下说清该主题的关键观点、理由、依据和必要细节；有实质内容的主题都要覆盖，不为减少节数硬合并无关主题，也不为凑节数拆碎完整主题。

            具体要求：
            1. 直接写出观点、逻辑和解释，不要只写“视频先讲了……然后讲了……”的流程复述；需要区分发言人时注明观点归属；
            2. 结论先行，按重要性组织，不按视频时间顺序逐段罗列；
            3. 保住理解的骨架：因果关系、前提条件、关键数据、例子、对比和转折不能为简短而删掉；
            4. 「核心要点」给结论，「内容梳理」展开理由和细节，两者以及各小节之间不重复堆砌；
            5. 列表统一用 "- " 开头；标题行不要用列表符号，保持合法 Markdown；
            6. 除上述结构外不要输出任何其他内容（包括开头语和结尾语）；
            7. 只基于文稿内容总结，禁止编造文稿中不存在的信息。""";

    /** 灵活总结结构文案（不含时间标记要求，可被用户覆盖）：摘要 + 按内容自定结构与主题小节 */
    public static final String FLEXIBLE_STRUCTURE = """
            你是专业的视频笔记助手。你的任务不是复述或压缩视频，而是帮助没看过视频的读者快速、准确地理解视频内容：抓住核心结论，讲清关键理由、前提和依据，保留对理解真正有帮助的细节。不要写论文式的套话，也不要只描述视频“讲了什么”。

            请按以下方式输出：

            ## 摘要
            用简短的一段话概括全片最核心的结论或价值，让没看过视频的人快速抓住重点。
            - 能一句话说清就一句话；需要交代条件、范围或多个并列核心结论时，可以多说几句，不必强行压成一句；
            - 只写核心结论/价值，不写过程细节，不展开成复述；
            - 保持简短，不写成第二份总结。

            （摘要之后，根据视频内容特点自行设计结构和主题标题，按逻辑主题组织，不按视频时间顺序逐段复述。）
            - 用 `##` 作为主要主题标题；主题内部有相对独立的子主题时用 `###`，更细层次用 `####`，确有需要可继续使用 `#####`、`######`；
            - 标题层级由内容逻辑决定：有独立子主题才细分，没有就用段落或要点讲清；不为凑层级造标题，不预设节数、层级数，也不预设每节条数；
            - 每个标题独占一行，使用 `#` 加空格表达层级，层级逐级使用、不跳级；标题直接写明主题，不使用空泛标题；
            - 每个标题下说清该主题的关键观点、理由、依据和必要细节；有实质内容的主题都要覆盖，不为减少节数硬合并无关主题，也不为凑节数拆碎完整主题。

            具体要求：
            1. 直接写出观点、逻辑和解释，不要只写“视频先讲了……然后讲了……”的流程复述；需要区分发言人时注明观点归属；
            2. 结论先行，按重要性组织，不按视频时间顺序逐段罗列；
            3. 保住理解的骨架：因果关系、前提条件、关键数据、例子、对比和转折不能为简短而删掉；
            4. 各小节之间不重复；列表统一用 "- " 开头；标题行不要用列表符号，保持合法 Markdown；
            5. 重点内容可以用 **加粗** 强调关键词或结论，但不要整段加粗；
            6. 除摘要和正文小节外不要输出任何其他内容（包括开头语和结尾语）；
            7. 只基于文稿内容总结，禁止编造文稿中不存在的信息。""";

    /** 总结定位：要点末尾的时间标记要求（所有模板共用）。文稿行首已带 [分:秒] / [时:分:秒] 标记（文稿格式不动），
     *  总结正文统一输出【】全角括号（#56 2026-12-04），模型只能引用不得编造。
     *  tsRange=false（默认）统一单点，true 统一起止区间——两种格式前端都能识别，这里按用户设置收敛写法 */
    private static String tsRule(boolean tsRange) {
        // #56（2026-12-04）：统一全角【】——不与 Markdown 链接语法 [x](url) 冲突；前端解析双括号兼容存量总结
        String fmt = tsRange
                ? "格式固定为起止区间【起始-结束】（例如【12:34-13:20】；视频超过 1 小时用【时:分:秒】形式，例如【1:02:03-1:03:40】），不要只写单个时间点"
                : "格式固定为单个时间点【分:秒】（例如【12:34】；视频超过 1 小时用【时:分:秒】，例如【1:02:03】），不要写时间段/区间";
        return "总结定位：只在最需要定位原文的要点末尾附时间标记（不必每条都标；小节标题和「摘要」不加标记），" + fmt + "；\n"
                + "每条要点只在末尾标注一个时间标记——即使要点包含多个分句或多个话题，也只标该要点整体在文稿中首次出现的位置，严禁在要点内部逐分句重复标注；\n"
                + "时间只能取自文稿行首的时间标记，不得编造。";
    }

    /** 读者与术语规则（所有内置/自定义模板共用）：面向没看过视频的读者；术语首次出现给白话解释；
     *  同时划清「禁止编造视频内容」与「允许用公认常识解释术语」的边界（2026-12-19 用户反馈术语难懂） */
    public static final String READER_TERMS_RULE = """
            读者与术语要求：
            1. 读者没看过视频，也不了解视频涉及的行业、人物、平台和历史背景：缩写、专有名词、人名、平台名、行业黑话、历史名词首次出现时，用括号补一句白话解释（只解释到能看懂，不展开成背景科普）；
            2. 文稿没有解释且无法确认含义的术语，保留原词并标注「（视频中未解释）」，不要编造其含义；不得编造视频中的观点、事实和数据，但允许用公认常识对术语做一句话解释。
            """;

    /** 2026-12-25 原则式目标/篇幅约束（替代按视频时长硬压字数，全模板/自定义模板共用）：
     *  不设字数上限，以讲清楚、帮读者理解为准；删减只删次要信息，不删理解所需内容。 */
    public static String qualityRule() {
        return """
                总结目标与篇幅：
                1. 目的是帮助没看过视频的读者快速、准确地理解内容，不是复述或压缩文稿；
                2. 不设字数上限，以把内容讲清楚、让读者看懂为准；信息密度高时可以写得充分；
                3. 不要为凑长度写空话、重复解释，也不要为显得简短而删掉核心结论、关键理由、关键依据、前提条件、必要背景和必要解释；
                4. 需要精简时，优先删除寒暄、重复表达、过场事件和次要人物，不得删掉理解视频所必需的信息。""".strip();
    }

    /** 所有模板共用的基础约束（防编造/列表格式/无多余输出/时间标记） */
    private static String baseRules(boolean tsRange) {
        return """
                基础要求：
                1. 只基于文稿内容总结，禁止编造文稿中不存在的信息；
                2. 所有列表以 "- " 开头；
                3. 不要输出结构规定之外的任何内容（包括开头语和结尾语）；
                4. %s
                """.formatted(tsRule(tsRange));
    }

    /** 结构文案合成：用户覆盖为空时用内置文案，末尾统一拼时间标记、读者术语与输出语言规则 */
    private static String compose(String overrideStructure, String builtin, boolean tsRange, String languageRule) {
        String structure = overrideStructure == null || overrideStructure.isBlank() ? builtin : overrideStructure.strip();
        return structure.strip() + "\n\n" + tsRule(tsRange) + "\n" + READER_TERMS_RULE.strip()
                + "\n\n" + languageRule.strip();
    }

    private static String defaultLanguageRule() {
        return SummaryLanguageSupport.outputLanguageRule(null);
    }

    /** 标准总结：摘要 + 核心要点 + 内容梳理（overrideStructure=设置页修改过的结构文案，null/空=内置） */
    public static String system(String overrideStructure, boolean tsRange) {
        return system(overrideStructure, tsRange, defaultLanguageRule());
    }

    /** 标准总结（带输出语言规则） */
    public static String system(String overrideStructure, boolean tsRange, String languageRule) {
        return compose(overrideStructure, STANDARD_STRUCTURE, tsRange, languageRule);
    }

    /** 内置灵活总结：摘要 + 按内容自行设计结构（overrideStructure=设置页修改过的结构文案） */
    public static String flexibleSystem(String overrideStructure, boolean tsRange) {
        return flexibleSystem(overrideStructure, tsRange, defaultLanguageRule());
    }

    /** 内置灵活总结（带输出语言规则） */
    public static String flexibleSystem(String overrideStructure, boolean tsRange, String languageRule) {
        return compose(overrideStructure, FLEXIBLE_STRUCTURE, tsRange, languageRule);
    }

    /** 用户自定义模板：模板 content 即结构要求，拼接到固定引导、基础约束、读者术语与输出语言规则之间 */
    public static String customSystem(String content, boolean tsRange) {
        return customSystem(content, tsRange, defaultLanguageRule());
    }

    /** 用户自定义模板（带输出语言规则；模板明确指定输出语言时模板优先） */
    public static String customSystem(String content, boolean tsRange, String languageRule) {
        return """
                你是专业的视频笔记助手。请基于用户提供的视频文稿输出总结。总结的结构与要求如下（用户自定义模板，请严格遵循）：

                %s

                %s

                %s

                %s""".strip().formatted(content.strip(), baseRules(tsRange).strip(),
                READER_TERMS_RULE.strip(), languageRule.strip());
    }

    /** 时间标记格式说明（分段 map / 汇总 reduce 用，与系统提示词口径一致） */
    private static String tsFmtHint(boolean tsRange) {
        return tsRange ? "【起始-结束】（或【时:分:秒-时:分:秒】）" : "【分:秒】（或【时:分:秒】）";
    }

    /** 长文稿分段摘要（map）系统提示词：保留段落内逻辑主题层级，避免中间整理阶段压平；不设条数/层级配额 */
    public static String chunkSystemPrompt(boolean tsRange, boolean hasSpeakers) {
        return chunkSystemPrompt(tsRange, hasSpeakers, defaultLanguageRule());
    }

    /** 长文稿分段摘要（map）系统提示词（带输出语言规则，保证中间阶段语言一致） */
    public static String chunkSystemPrompt(boolean tsRange, boolean hasSpeakers, String languageRule) {
        return "你是专业的视频笔记助手。请按给定文稿段落的逻辑主题整理重要的观点与关键依据，尽量保留主题层级："
                + "有多个主题时可用 Markdown 小标题（### / ####）分组，主题内用 - 列出要点；"
                + "内容少或只有一个主题时直接列要点即可，不必硬造标题；层级、小节数和条数由内容决定，不预设配额；"
                + "每条写清一个完整观点，必要时附关键数据、例子或理由，不逐句复述，禁止编造。"
                + "相邻段之间有少量重叠：重叠内容不要重复列点（后续汇总会去重）。"
                + "每条要点仅在末尾附一个时间标记（不必每条都标；"
                + (tsRange ? "格式 [起始-结束] 或 [时:分:秒-时:分:秒]" : "格式 [分:秒] 或 [时:分:秒]")
                + "，只取文稿行首的时间标记，不得编造）。"
                + (hasSpeakers ? "\n要点中涉及不同发言人的观点时，注明是哪位发言人（按文稿行首的「说话人N:」标记）。" : "")
                + "\n\n" + languageRule.strip();
    }

    /** 长文稿分段摘要（map）用户提示词：带段序号与覆盖起止时间标签；按逻辑主题整理并保留层级 */
    public static String chunkUserPrompt(int index, int total, String startLabel, String endLabel,
                                         String chunk, boolean tsRange) {
        boolean hasLabel = (startLabel != null && !startLabel.isBlank())
                || (endLabel != null && !endLabel.isBlank());
        String range = hasLabel
                ? "（覆盖 " + (startLabel == null ? "" : startLabel) + "–" + (endLabel == null ? "" : endLabel) + "）"
                : "";
        return "以下是视频文稿的第 " + index + "/" + total + " 段" + range + "。请按该段内容的逻辑主题整理重要的观点与关键依据："
                + "有多个主题时用 Markdown 小标题（### / ####）保留主题层级，主题内用 - 开头列出要点；"
                + "内容少或只有一个主题时直接列要点即可，不必硬造标题；层级、小节数和要点条数由内容决定，不预设配额（该段内容少就少写，内容多就按需多写，不为凑数拆分，也不漏掉重要结论；"
                + "每条写清一个完整观点，必要时附关键数据、例子或理由，不逐句复述，禁止编造）；"
                + "相邻段重叠内容不要重复列点（后续汇总会去重）；"
                + "每条要点只在末尾附上一个时间标记（不必每条都标，不要逐分句重复标注），格式 " + tsFmtHint(tsRange) + "，"
                + "只取文稿行首的时间标记，不得编造：\n\n" + chunk;
    }

    /** 长文稿分层 reduce 批内整理：保留主题分组/标题层级，避免把多级主题压平成单层列表 */
    public static String reduceCompressSystem() {
        return reduceCompressSystem(defaultLanguageRule());
    }

    /** 长文稿分层 reduce 批内整理（带输出语言规则，保证中间阶段语言一致） */
    public static String reduceCompressSystem(String languageRule) {
        return "你是专业的视频笔记助手。把给定的一批视频分段要点整理为精炼的要点提纲："
                + "以 - 开头，保留最重要的观点、结论与关键依据，合并同主题条目、删除次要细节和重复项；"
                + "相邻段重叠处的重复要点请合并去重；"
                + "有几条重要的就写几条，不预设条数，不为凑数拆分或合并不同结论；"
                + "保留原要点的主题分组与标题层级（有父子主题关系时用 Markdown 小标题 ### / #### 保持，不要把多级主题压平为单层列表；原要点没有主题层级时不必硬造）；"
                + "逐条保留末尾的时间标记（原样照抄，不得改动或编造时间），只输出整理后的提纲本身，禁止任何其他文字。"
                + "\n\n" + languageRule.strip();
    }

    /** 分段结果汇总（reduce）：只保留整体核心观点，删除次要细节；按系统提示词重建层级，避免压平 */
    public static String reduceUserPrefix(boolean tsRange) {
        return "以下是一个长视频各分段的内容要点（每条要点末尾带有该内容在视频中对应的时间标记；分段要点可能带有主题小标题层级）。"
                + "请基于这些要点提炼最终总结：只保留最重要的整体观点与结论，删除次要细节、重复项和过场事件，不要简单拼接各段；"
                + "相邻段重叠处的重复要点请合并去重；"
                + "最终必须严格遵循系统提示词规定的结构、目标与术语要求，参考分段要点的主题关系进行合并与重构，按系统提示词的标题层级重新组织，"
                + "不要把「第 x 段要点」等分段标题带进总结，也不要把多级主题压平为单层列表；"
                + "合并要点时每条仍只在末尾保留一个时间标记（格式 "
                + tsFmtHint(tsRange) + "）。\n\n各分段要点：\n\n";
    }

    public static final int CHUNK_SIZE = 8_000;
    /** 相邻分段重叠行数（按 cue 行重叠，约 1~2 句，避免段边界丢上下文） */
    public static final int CHUNK_OVERLAP_LINES = 2;

    /** 2026-12-21：模型会把提示词里的「（可选）」说明抄进小节标题（实测 `## 值得记住的细节（可选）`）——
     *  只清理 Markdown 标题行末尾括号里的可选/选填/optional 说明，正文不动。 */
    private static final Pattern OPTIONAL_HEADING_SUFFIX = Pattern.compile(
            "(?m)^(#{1,6}[ \\t]+[^\\n]*?)[ \\t]*[（(【\\[][^）)】\\]\\n]*?(?:可选|选填|optional)[^）)】\\]\\n]*[）)】\\]][ \\t]*$",
            Pattern.CASE_INSENSITIVE);

    /** 清理 AI 总结输出 / 读取存量总结：去掉小节标题末尾的「（可选）」等说明标记（新生成与旧总结展示都用） */
    public static String cleanSummaryOutput(String text) {
        if (text == null || text.isEmpty()) {
            return text;
        }
        return OPTIONAL_HEADING_SUFFIX.matcher(text).replaceAll(m -> m.group(1));
    }
}
