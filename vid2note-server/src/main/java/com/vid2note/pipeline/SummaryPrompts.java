package com.vid2note.pipeline;

/**
 * 总结 Prompt 模板（技术文档 §5.4，F6.1/F6.2）。
 * 内置模板三种（2026-12-08 起）：默认模板（固定五段）/ 内容总结（视频概览 + 分节要点 + 一句话概括）
 * / 灵活总结（按内容自定结构，全面详细）；>0 = 用户自定义模板。
 * 三种内置模板的结构文案可在设置→总结模板中查看修改（覆盖存 user_setting，NULL=内置文案），
 * 「总结定位」时间标记要求始终由系统按用户设置（point=单点【12:34】默认，range=时间段【12:34-13:20】）
 * 动态拼接在末尾，不写进结构文案——切换总结定位格式对修改过的模板同样生效。
 *
 * ★2026-12-08 用户指令：删除内置「标准阅读」「精简速览」，把用户自建的「内容总结」提为内置模板，
 * 排序=默认模板 → 内容总结 → 灵活总结。原 STANDARD 结构（## 视频概览 / ## 一、【内容一】/ … /
 * --- 一句话概括）原样保留，只在措辞上做了不改变结构的优化（见 CONTENT_STRUCTURE 注释）。
 */
public final class SummaryPrompts {

    private SummaryPrompts() {
    }

    /** 内置「灵活总结」在任务上的模板 id（null/0=默认模板，>0=自定义模板 summary_template.id） */
    public static final long FLEXIBLE_TEMPLATE_ID = -1L;
    /** 内置「内容总结」模板 id（2026-12-08 由用户自定义模板提升而来，原「标准阅读」占同一号位）。
     *  注意：-2 号位历史上是「标准阅读」，存量任务已在 SchemaMigration 里迁到 NULL（默认模板），
     *  这里复用该号位表示新模板，不会再出现旧语义的数据。 */
    public static final long CONTENT_TEMPLATE_ID = -2L;

    /**
     * 说话人分离附加规则（2026-11-03）：转写启用了说话人聚类时，文稿行首会带「说话人N:」前缀，
     * 该规则追加在任一模板的系统提示词之后，指导模型区分观点归属；无说话人标记的任务不追加。
     */
    public static final String SPEAKER_RULE = """

            说话人区分：文稿中部分或全部行首带有「说话人N:」标记，表示该行内容出自不同声音的发言人（按声纹自动区分，编号不代表身份）。总结时请区分不同发言人的观点与分工，可依据称呼、谈话内容推断身份（如主持人/嘉宾/记者/讲者）并优先用推断的身份指代；无法推断时用「发言人N」。若全篇实际只有一位发言人，忽略该标记。""";

    /** 默认模板结构文案（不含时间标记要求，可被用户覆盖） */
    public static final String DEFAULT_STRUCTURE = """
            你是专业的视频笔记助手。请基于用户提供的视频文稿，输出中文总结，严格使用以下 Markdown 结构（五个二级标题，顺序固定，不得增删）：

            ## 一句话主题
            ## 核心观点
            ## 方法与步骤
            ## 可执行行动清单
            ## 原文关键句

            要求：
            1. 「一句话主题」不超过 30 字；「核心观点」3~6 条；「方法与步骤」按顺序列出（若文稿没有方法类内容，写"本视频未涉及具体方法步骤"）；「可执行行动清单」3~5 条可立即执行的行动（若无则写"无"）；「原文关键句」3~6 条；
            2. 「原文关键句」必须逐字摘自文稿原文，不得改写；
            3. 所有列表以 "- " 开头；除五个小节外不要输出任何其他内容（包括开头语和结尾语）；
            4. 只基于文稿内容总结，禁止编造文稿中不存在的信息。""";

    /** 灵活总结结构文案（不含时间标记要求，可被用户覆盖） */
    public static final String FLEXIBLE_STRUCTURE = """
            你是专业的视频笔记助手。请通读用户提供的视频文稿，根据内容的实际情况自行设计最合适的笔记结构，输出一份全面、详细、清晰的中文总结。

            要求：
            1. 结构由你根据文稿内容决定：用 Markdown 的 ## 划分 3~8 个小节，小节标题应反映视频的实际主题（如核心主题、观点论述、方法步骤、案例数据、常见问题、总结与启示等，按需取舍，不必照搬示例）；
            2. 内容要详细清晰：覆盖文稿的主要信息，重要概念、论据、数据、例子充分展开说明，不遗漏关键内容；要点之间层次分明，便于日后复习；
            3. 只基于文稿内容总结，禁止编造文稿中不存在的信息；
            4. 所有列表以 "- " 开头；除正文小节外不要输出任何其他内容（包括开头语和结尾语）。""";

    /**
     * 内容总结结构文案（2026-12-08：用户自建模板「内容总结」提升为内置模板，原「标准阅读」号位）。
     *
     * ★结构严格保留用户原模板（section 骨架一字未改）：
     *   ## 视频概览 / ## 一、【内容一】/ ## 二、【内容二】/ ## 等等 / --- / 一句话概括：**概括内容**
     * 只做了三处不改变结构的优化：
     *   ① 补上系统提示词前缀——原模板走 customSystem 拼接（外层已有一句引导），提为内置后必须自带；
     *   ② 把原来压在末尾「注意：…」的口语说明整理成编号要求，并补上「视频概览写多少」「一句话概括放哪、多长」
     *      这类原模板没写死、模型每次自由发挥的点（用户反馈过总结长短不稳）；
     *   ③ 补「禁止编造」——内置模板不走 customSystem 的 baseRules，这条必须自带。
     */
    public static final String CONTENT_STRUCTURE = """
            你是专业的视频笔记助手。请基于用户提供的视频文稿，输出中文总结，严格使用以下 Markdown 结构（顺序固定）：

            ## 视频概览
            -
            ## 一、【内容一】
            -
            ## 二、【内容二】
            -
            ## 等等
            ---
            一句话概括：**概括内容**

            要求：
            1. 【内容一】、【内容二】等方括号内容必须替换成该要点实际的标题文字（概括这一节讲的是什么），不得保留「内容一」这类占位词；
            2. 「等等」表示占位——内容要点不止两个时按「三、」「四、」顺延增加小节，不要输出「等等」二字；
            3. 「视频概览」放在最前，2~4 条交代视频的主题、背景与整体范围，让读者先建立全貌；
            4. 各内容小节按视频讲述的先后顺序排列，与「视频概览」不重复；小节内用 "- " 列表分条，## 之下可用多级小标题展开层次（最多到 ######）；
            5. 重点内容可用 **加粗** 强调关键词或结论，但不要整段加粗；
            6. 全部内容之后单独一行输出 "---"，下一行以「一句话概括：」开头，用 **加粗** 给出不超过 30 字的全片一句话总结；
            7. 除上述内容外不要输出任何其他内容（包括开头语和结尾语）；
            8. 只基于文稿内容总结，禁止编造文稿中不存在的信息。""";

    /** 总结定位：要点末尾的时间标记要求（三条模板共用）。文稿行首已带 [分:秒] / [时:分:秒] 标记（文稿格式不动），
     *  总结正文统一输出【】全角括号（#56 2026-12-04），模型只能引用不得编造。
     *  tsRange=false（默认）统一单点，true 统一起止区间——两种格式前端都能识别，这里按用户设置收敛写法 */
    private static String tsRule(boolean tsRange) {
        // #56（2026-12-04）：统一全角【】——不与 Markdown 链接语法 [x](url) 冲突；前端解析双括号兼容存量总结
        String fmt = tsRange
                ? "格式固定为起止区间【起始-结束】（例如【12:34-13:20】；视频超过 1 小时用【时:分:秒】形式，例如【1:02:03-1:03:40】），不要只写单个时间点"
                : "格式固定为单个时间点【分:秒】（例如【12:34】；视频超过 1 小时用【时:分:秒】，例如【1:02:03】），不要写时间段/区间";
        return "总结定位：每条要点（\"- \" 列表项或小节内的正文段）末尾附上该内容在视频中对应的时间标记，" + fmt + "；\n"
                + "每条要点只在末尾标注一个时间标记——即使要点包含多个分句或多个话题，也只标该要点整体在文稿中首次出现的位置，严禁在要点内部逐分句重复标注；\n"
                + "时间只能取自文稿行首的时间标记，不得编造；小节标题与「一句话主题」这类整句概述不加时间标记。";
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

    /** 结构文案合成：用户覆盖为空时用内置文案，末尾统一拼时间标记要求（总结定位随用户设置动态变化） */
    private static String compose(String overrideStructure, String builtin, boolean tsRange) {
        String structure = overrideStructure == null || overrideStructure.isBlank() ? builtin : overrideStructure.strip();
        return structure.strip() + "\n\n" + tsRule(tsRange);
    }

    /** 默认模板：固定五段结构（overrideStructure=设置页修改过的结构文案，null/空=内置） */
    public static String system(String overrideStructure, boolean tsRange) {
        return compose(overrideStructure, DEFAULT_STRUCTURE, tsRange);
    }

    /** 内置灵活总结：结构由模型根据视频内容自行设计，全面详细清晰（overrideStructure=设置页修改过的结构文案） */
    public static String flexibleSystem(String overrideStructure, boolean tsRange) {
        return compose(overrideStructure, FLEXIBLE_STRUCTURE, tsRange);
    }

    /** 内置内容总结：视频概览 + 按要点分节 + 一句话概括（overrideStructure=设置页修改过的结构文案） */
    public static String contentSystem(String overrideStructure, boolean tsRange) {
        return compose(overrideStructure, CONTENT_STRUCTURE, tsRange);
    }

    /** 用户自定义模板：模板 content 即结构要求，拼接到固定引导与基础约束之间 */
    public static String customSystem(String content, boolean tsRange) {
        return """
                你是专业的视频笔记助手。请基于用户提供的视频文稿，输出中文总结。总结的结构与要求如下（用户自定义模板，请严格遵循）：

                %s

                %s""".strip().formatted(content.strip(), baseRules(tsRange).strip());
    }

    /** 时间标记格式说明（分段 map / 汇总 reduce 用，与系统提示词口径一致） */
    private static String tsFmtHint(boolean tsRange) {
        return tsRange ? "【起始-结束】（或【时:分:秒-时:分:秒】）" : "【分:秒】（或【时:分:秒】）";
    }

    /** 长文稿分段摘要（map）：分段要点同样带时间标记，供 reduce 汇总保留 */
    public static String chunkUserPrompt(int index, int total, String chunk, boolean tsRange) {
        return "以下是视频文稿的第 " + index + "/" + total + " 段。请提炼该段的要点（保持客观、忠实原文，每条以 - 开头；"
                + "每条要点只在末尾附上一个该内容在本段中对应的时间标记（不要逐分句重复标注），格式 " + tsFmtHint(tsRange) + "，"
                + "只取文稿行首的时间标记，不得编造）：\n\n" + chunk;
    }

    /** 分段结果汇总（reduce）：要求原样保留各要点末尾的时间标记 */
    public static String reduceUserPrefix(boolean tsRange) {
        return "以下是一个长视频各分段的内容要点（每条要点末尾带有该内容在视频中对应的时间标记）。"
                + "请基于这些要点输出最终总结，严格遵循系统提示词中规定的结构，合并要点时每条仍只在末尾保留一个时间标记（格式 "
                + tsFmtHint(tsRange) + "）。\n\n各分段要点：\n\n";
    }

    public static final int LONG_THRESHOLD = 12_000;
    public static final int CHUNK_SIZE = 8_000;
}
