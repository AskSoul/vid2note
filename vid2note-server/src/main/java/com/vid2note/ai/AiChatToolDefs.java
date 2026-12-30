package com.vid2note.ai;

import java.util.Map;

/** AI 对话工具定义与提示词常量（2026-12-19 #23/#93：从 AiChatService 拆出，便于工具清单集中维护）。 */
final class AiChatToolDefs {
    private AiChatToolDefs() {
    }

    // ================= #23 检索式文稿注入（2026-11-19） =================

    /** get_transcript 工具定义（OpenAI function 格式，流式 tools 通道） */
    static final Map<String, Object> TRANSCRIPT_TOOL = Map.of(
            "type", "function",
            "function", Map.of(
                    "name", "get_transcript",
                    "description", "检索当前视频文稿原文的指定时间段。返回该区间内每句话，"
                            + "行首带【m:ss】时间标记。需要回答视频中段具体内容、引用原话或核对细节时调用；"
                            + "可多次调用覆盖不同区间。",
                    "parameters", Map.of(
                            "type", "object",
                            "properties", Map.of(
                                    "start_sec", Map.of("type", "number", "description", "起始秒数"),
                                    "end_sec", Map.of("type", "number", "description", "结束秒数（不早于起始秒）")),
                            "required", java.util.List.of("start_sec", "end_sec"))));

    /** 需求 2026-12-05：工作台任务检索工具——按条件筛全部任务（不受前端上下文 500 条上限约束）。
     *  只读、仅本人任务、返回结构化摘要（不返回全文，正文另用 get_task_note 取）。 */
    static final Map<String, Object> QUERY_TASKS_TOOL = Map.of(
            "type", "function",
            "function", Map.of(
                    "name", "query_tasks",
                    "description", "检索当前用户的视频笔记任务。"
                            + "**scope 决定统计哪个板块，数量类问题必须写清口径**："
                            + "current（默认）=当前页面口径（工作台=未归档+按页面设置排除/计入订阅创作者任务；频道页=该创作者）；"
                            + "archived=只看归档任务；all=全库（含归档与订阅创作者任务）。"
                            + "可按状态/平台/分类/难度/关键词/时长过滤，或只取统计计数。"
                            + "返回条摘要：id/标题/状态/平台/分类/分组/难度/时长/创建时间/失败原因。",
                    "parameters", Map.of(
                            "type", "object",
                            "properties", Map.of(
                                    "scope", Map.of("type", "string",
                                            "description", "统计板块：current（当前页面口径，默认）/ archived（仅归档）/ all（全库含归档+订阅创作者）"),
                                    "status", Map.of("type", "string",
                                            "description", "任务状态：DONE/FAILED/处理中(PROCESSING) 或留空=全部"),
                                    "platform", Map.of("type", "string",
                                            "description", "平台标识：youtube/bilibili/douyin/local 等，留空=全部"),
                                    "category", Map.of("type", "string",
                                            "description", "分类名（模糊匹配），留空=全部"),
                                    "keyword", Map.of("type", "string",
                                            "description", "标题关键词（模糊匹配）"),
                                    "level", Map.of("type", "string",
                                            "description", "CEFR 难度 A1~C2，留空=全部"),
                                    "min_duration_sec", Map.of("type", "number", "description", "最小时长（秒）"),
                                    "max_duration_sec", Map.of("type", "number", "description", "最大时长（秒）"),
                                    "limit", Map.of("type", "integer",
                                            "description", "最多返回条数（默认 100，上限 300）"),
                                    "count_only", Map.of("type", "boolean",
                                            "description", "true=只返回统计（总数/按状态/按平台/按分类），不列明细")))));

    /** 需求 2026-12-05：读某个任务的产物内容（总结全文 / 文稿片段），配合 query_tasks 使用。 */
    static final Map<String, Object> GET_TASK_NOTE_TOOL = Map.of(
            "type", "function",
            "function", Map.of(
                    "name", "get_task_note",
                    "description", "读取指定任务的笔记内容：kind=summary 返回总结全文；"
                            + "kind=transcript 按起止秒返回文稿片段（行首带【m:ss】）；kind=vocab 返回词汇表；kind=meta 返回任务元数据（状态/作者/时长/分类/分组/入口链接）。可多次调用。",
                    "parameters", Map.of(
                            "type", "object",
                            "properties", Map.of(
                                    "task_id", Map.of("type", "integer", "description", "任务 id（来自 query_tasks 结果）"),
                                    "kind", Map.of("type", "string", "description", "summary（总结）或 transcript（文稿）"),
                                    "start_sec", Map.of("type", "number", "description", "文稿起始秒（kind=transcript 时用）"),
                                    "end_sec", Map.of("type", "number", "description", "文稿结束秒（kind=transcript 时用）")),
                            "required", java.util.List.of("task_id", "kind"))));

    /** #93：全局只读工具——观看历史（任意页面可查） */
    static final Map<String, Object> QUERY_HISTORY_TOOL = Map.of(
            "type", "function",
            "function", Map.of(
                    "name", "query_history",
                    "description", "检索当前用户的观看历史（最近看过的视频、观看进度、最近观看时间）。可按标题关键词过滤。",
                    "parameters", Map.of(
                            "type", "object",
                            "properties", Map.of(
                                    "keyword", Map.of("type", "string", "description", "标题关键词（模糊匹配，可省略）"),
                                    "limit", Map.of("type", "integer", "description", "最多返回条数（默认 20，上限 50）")))));

    /** #93：全局只读工具——订阅频道与动态 */
    static final Map<String, Object> QUERY_SUBSCRIPTIONS_TOOL = Map.of(
            "type", "function",
            "function", Map.of(
                    "name", "query_subscriptions",
                    "description", "检索当前用户的订阅频道列表（创作者、平台、新视频数、启用状态）与订阅动态/收件箱视频（新视频、已忽略等）。",
                    "parameters", Map.of(
                            "type", "object",
                            "properties", Map.of(
                                    "keyword", Map.of("type", "string", "description", "创作者名或视频标题关键词（可省略）"),
                                    "limit", Map.of("type", "integer", "description", "最多返回动态条数（默认 20，上限 50）"),
                                    "include_channels", Map.of("type", "boolean", "description", "是否返回订阅频道列表（默认 true）"),
                                    "include_videos", Map.of("type", "boolean", "description", "是否返回动态视频列表（默认 true）")))));

    /** #93：全局只读工具——笔记/生词本/句笔记/生词 */
    static final Map<String, Object> QUERY_LEARNING_TOOL = Map.of(
            "type", "function",
            "function", Map.of(
                    "name", "query_learning",
                    "description", "检索当前用户的语言学习数据：type=notes 视频笔记聚合（句笔记数/收藏数/随记）；"
                            + "wordbooks 生词本列表；words 生词（可按词头关键词过滤）；sent_notes 句子笔记（可按内容关键词/任务 id 过滤）。",
                    "parameters", Map.of(
                            "type", "object",
                            "properties", Map.of(
                                    "type", Map.of("type", "string", "description", "notes / wordbooks / words / sent_notes"),
                                    "keyword", Map.of("type", "string", "description", "标题/词头/笔记内容关键词（可省略）"),
                                    "task_id", Map.of("type", "integer", "description", "限定某个任务（sent_notes 等可用，可省略）"),
                                    "limit", Map.of("type", "integer", "description", "最多返回条数（默认 20，上限 50）")),
                            "required", java.util.List.of("type"))));

    /** #93：全局只读工具——百度网盘（已连接时列目录） */
    static final Map<String, Object> QUERY_DRIVE_TOOL = Map.of(
            "type", "function",
            "function", Map.of(
                    "name", "query_drive",
                    "description", "检索当前用户的百度网盘文件/文件夹（需已在网盘页登录连接）。可按目录路径和文件名关键词过滤，默认只看视频文件。",
                    "parameters", Map.of(
                            "type", "object",
                            "properties", Map.of(
                                    "dir", Map.of("type", "string", "description", "网盘目录路径（默认 /）"),
                                    "keyword", Map.of("type", "string", "description", "文件名关键词（可省略）"),
                                    "limit", Map.of("type", "integer", "description", "最多返回条数（默认 30，上限 60）")))));

    /** #93：全局只读工具——设置白名单查询（敏感项只返回是否已配置） */
    static final Map<String, Object> QUERY_SETTINGS_TOOL = Map.of(
            "type", "function",
            "function", Map.of(
                    "name", "query_settings",
                    "description", "查询当前用户设置中的非敏感行为偏好（生成总结/深度思考、学习偏好、字幕偏好、下载设置、AI 名称等），"
                            + "以及 Cookie/API Key 等凭据是否已配置（只返回已配置/未配置，绝不返回内容）。修改设置前可先调用它确认当前值。",
                    "parameters", Map.of("type", "object", "properties", Map.of())));

    /** #93：写操作——修改设置白名单行为偏好 */
    static final Map<String, Object> UPDATE_SETTING_TOOL = Map.of(
            "type", "function",
            "function", Map.of(
                    "name", "update_setting",
                    "description", "修改用户设置中的行为偏好（仅白名单；Cookie/API Key/密码等凭据类不可修改）。"
                            + "updates 是「设置键 → 新值」对象，可一次改多项。可写键："
                            + "llmNoThinking(关闭深度思考 bool), noSummary(仅生成文稿 bool), dictProvider(llm/youdao/baidu), "
                            + "learnNativeLang(第一语言 zh/en/ja/ko), learnSecondLang(第二语言 zh/en/ja/ko，总结/导图翻译可选目标之一), summaryVideoLanguageDefault(总结/导图默认用视频语言 bool), translationAutoSync(原文译文同时修改自动按最新侧同步 bool), "
                            + "learnRepeatCount(0~9), learnRepeatPauseSec(0~30), learnPauseHidden(bool), "
                            + "learnPronVoice(uk/us/off), learnListDualSub(bool), learnChunkHints(bool), learnSentIpa(bool), "
                            + "learnVocabAutoPron(bool), regenOldHintOff(bool), bilingualSubAuto(bool), summaryTsMode(point/range), summaryMode(full/chunked), "
                            + "regenClearLearn(bool), regenClearPrompt(bool), subBilingualLink(bool), speakerDiarization(bool), "
                            + "chunkAnnotation(bool), punctPreferAsr(bool), followBackfill(1~50), aiName(字符串)。"
                            + "操作结果会先请求用户确认（由系统按确认粒度决定），被取消时如实告知不要重复调用。",
                    "parameters", Map.of(
                            "type", "object",
                            "properties", Map.of(
                                    "updates", Map.of("type", "object",
                                            "description", "要修改的设置键值对，例如 {\"llmNoThinking\": true, \"summaryTsMode\": \"range\"}",
                                            "additionalProperties", true)),
                            "required", java.util.List.of("updates"))));

    /** #93：写操作——任务整理动作（归档/分类/分组，支持批量） */
    static final Map<String, Object> TASK_ACTION_TOOL = Map.of(
            "type", "function",
            "function", Map.of(
                    "name", "task_action",
                    "description", "对当前用户的任务执行整理操作：action=archive 归档 / unarchive 取消归档 / "
                            + "set_category 设置分类（category 填已有分类名，空串=取消分类）/ set_group 移动分组（group 填已有分组名，空串=移出分组；scope=workbench 工作台或 notes 笔记页，默认 workbench）。"
                            + "task_ids 支持单个或批量（最多 50 个）。分类/分组需已存在；若用户需要新分组，请先调用 create_group 创建（可在创建时直接移入任务）。"
                            + "操作结果会先请求用户确认（低风险单任务操作在自主模式可直接执行），被取消时如实告知不要重复调用。",
                    "parameters", Map.of(
                            "type", "object",
                            "properties", Map.of(
                                    "action", Map.of("type", "string", "description", "archive / unarchive / set_category / set_group"),
                                    "task_ids", Map.of("type", "array", "items", Map.of("type", "integer"),
                                            "description", "任务 id 列表（来自 query_tasks）"),
                                    "category", Map.of("type", "string", "description", "分类名（set_category 时用；空串=取消分类）"),
                                    "group", Map.of("type", "string", "description", "分组名（set_group 时用；空串=移出分组）"),
                                    "scope", Map.of("type", "string", "description", "分组作用域：workbench（默认）/ notes")),
                            "required", java.util.List.of("action", "task_ids"))));

    /** 2026-12-22：写操作——创建任务分组（可同时移入任务/指定父分组；AI 之前只能使用已有分组） */
    static final Map<String, Object> CREATE_GROUP_TOOL = Map.of(
            "type", "function",
            "function", Map.of(
                    "name", "create_group",
                    "description", "创建新的任务分组（工作台或笔记页），可同时把指定任务移入该分组；可通过 parent_group 在已有分组下创建子分组。"
                            + "用户要求「新建分组 / 建一个分组 / 把这些任务放到新分组」时使用本工具（不要回复不能新建分组）。"
                            + "若同名分组已存在会返回已存在提示；操作会按确认粒度请求用户确认，被取消时如实告知不要重复调用。",
                    "parameters", Map.of(
                            "type", "object",
                            "properties", Map.of(
                                    "name", Map.of("type", "string", "description", "新分组名称（≤32 字）"),
                                    "scope", Map.of("type", "string", "description", "作用域：workbench（默认，工作台）/ notes（笔记页）"),
                                    "task_ids", Map.of("type", "array", "items", Map.of("type", "integer"),
                                            "description", "可选：创建后同时移入该分组的任务 id 列表（来自 query_tasks，最多 50 个）"),
                                    "parent_group", Map.of("type", "string", "description", "可选：父分组名（在已有分组下创建子分组）")),
                            "required", java.util.List.of("name"))));

    /** #93：写操作——按链接创建任务（支持单任务级「不要总结」/ 多链接） */
    static final Map<String, Object> CREATE_TASK_TOOL = Map.of(
            "type", "function",
            "function", Map.of(
                    "name", "create_task",
                    "description", "根据一个或多个视频链接创建视频笔记任务。当用户发来链接并表达「帮我创建任务 / 生成笔记 / 不要总结」等意图时调用。"
                            + "skip_summary=true 表示该任务跳过 AI 总结和导图（只保留文稿/词汇，不影响账号级全局设置）；"
                            + "group 可选填已有工作台分组名；template_id 可选（null=标准总结，-1=内置灵活总结，>0=自定义模板 id）；sub_lang 可选（如 en/zh）。"
                            + "最多一次 5 条链接；同一链接已有未删除任务时不会重复创建而是返回已有任务入口。"
                            + "创建前会请求用户确认（展示链接/是否总结/分组等），被取消时如实告知不要重复调用。",
                    "parameters", Map.of(
                            "type", "object",
                            "properties", Map.of(
                                    "urls", Map.of("type", "array", "items", Map.of("type", "string"),
                                            "description", "视频链接或包含链接的分享文本列表（最多 5 条）"),
                                    "skip_summary", Map.of("type", "boolean", "description", "true=该任务不生成总结和导图（保留文稿/词汇）"),
                                    "group", Map.of("type", "string", "description", "已有工作台分组名（可省略）"),
                                    "template_id", Map.of("type", "integer", "description", "总结模板 id（可省略）"),
                                    "sub_lang", Map.of("type", "string", "description", "字幕轨语言偏好 en/zh（可省略）")),
                            "required", java.util.List.of("urls"))));

    /** Kimi/Moonshot Chat Completions 无内置联网：暴露本地 function 工具，服务端调用 Moonshot /v1/tools/search */
    static final Map<String, Object> WEB_SEARCH_TOOL = Map.of(
            "type", "function",
            "function", Map.of(
                    "name", "web_search",
                    "description", "联网搜索互联网获取最新信息、网页内容与真实网址。当用户询问外部资讯、实时信息、网站/产品网址或平台数据查不到时调用；返回搜索结果的标题/网址/摘要，请引用其中真实链接。",
                    "parameters", Map.of(
                            "type", "object",
                            "properties", Map.of(
                                    "query", Map.of("type", "string", "description", "搜索关键词或问题")),
                            "required", java.util.List.of("query"))));

    static final String TASK_TOOL_HINT = """
    你可以用 query_tasks 检索该用户的视频笔记任务。
    ★口径规则（2026-12-11 用户反馈，必须遵守）：
    1) 页面上下文里的 displayTotal/counts.total 就是页面右上角「共 N 个任务」的权威数字（工作台含分组内任务），
       问「工作台/当前页面展示多少任务」时优先直接用它，不要用 query_tasks 的全库数字替换它。
    2) 工作台默认口径=未归档 + 按设置可能排除订阅创作者任务；任务全库（含归档/订阅创作者）要用 scope=all，
       归档板块用 scope=archived。回答数量时必须写明口径（工作台当前视图 / 频道页 / 归档 / 全库），
       不要把全库数字说成工作台数字。
    3) 判断某类任务有多少、找特定标题/平台/分类/难度的任务、查失败任务及原因时，先调 query_tasks；
       需要具体内容再对目标 id 调 get_task_note（kind=summary 总结 / transcript 文稿 / vocab 词汇 / meta 元数据）。计数类问题以 query_tasks 的 count_only 结果为准，不要估算。
    4) 工具结果里的链接路径（如 /player/123、/notes/123）请用 Markdown 链接格式输出成可点击入口，例如 [打开视频](/player/123)。""";

    /** #93：全局工具与入口协议 system 提示（任意页面都注入） */
    static final String GLOBAL_TOOL_HINT = """
            你现在可以跨页面查询当前用户的全部非敏感信息，不必局限在当前页面；当前页面注入的数据仅作默认口径提示。
            可用工具（按需调用，不要凭空猜测）：
            - query_tasks / get_task_note：任务检索、统计、总结/文稿/词汇/元数据（任意页面可用）
            - query_history：观看历史；query_subscriptions：订阅频道与动态；query_learning：笔记聚合/生词本/生词/句子笔记；query_drive：网盘文件
            - query_settings：非敏感设置白名单与凭据是否已配置；update_setting：修改行为偏好（凭据/Cookie/密钥类永远不可读写内容）
            - task_action：归档/取消归档/设置分类/移动分组（支持批量）；create_group：新建任务分组（可指定父分组并同时移入任务）；create_task：按链接创建任务（可设 skip_summary 不要总结）
            ★写操作规则：工具调用可能先由系统弹出确认卡片等待用户确认；若工具返回「用户取消了该操作」或「超时未确认」，如实告知并停止，不要重复调用或绕过。
            ★入口链接规则：给用户指路或引用具体任务/页面时，使用 Markdown 站内链接（路径必须在白名单内，不要编造 id）：
            - 视频任务：[标题](/player/{taskId})；视频笔记：[标题](/notes/{taskId})
            - **工作台分组页：[分组名](/workbench?group={groupId})** —— 打开某个分组页必须用 `group={groupId}`（groupId 来自 query_tasks/task_action 结果里的「现有分组」或任务行「分组:名称(id=数字)」），**不要用 q=分组名 搜索代替**；分类筛选可用 `/workbench?cat={categoryId}`
            - 工作台搜索/筛选：[工作台](/workbench?q=关键词)（仅按关键词搜索或按条件筛选时用，可带 status/cat/level/platforms/channel）
            - 其他页面：[笔记](/notes)、[生词本](/vocab)、[历史](/history)、[订阅](/following)、[网盘](/drive)、[设置](/settings?tab=general|llm|asr|template|keys|learn|download|cookie|guide)
            - 注意：query_tasks 的「现有分类/现有分组」括号里的 id 只用于拼入口链接，调用 task_action 时 group/category 仍填名称（不要带 id）。
            ★站内入口与外部链接：站内入口必须使用上述白名单路径（不要编造 id/路径）；
            外部网址仅在联网搜索结果或用户明确索要时给出，必须引用搜索/上下文中的真实网址，不要编造未出现过的域名。""";

    /** 2026-12-22：模型具联网能力时显式告知（此前系统提示只列平台内工具 + 禁止外部链接，模型会误称自己不能上网/不能给链接） */
    static final String WEB_SEARCH_HINT = """
            你已启用联网搜索能力（服务端会随请求附带联网搜索工具）。
            当用户询问外部资讯、实时信息、网站/产品网址、外部资料，或平台内数据查不到时，必须先使用联网搜索再回答；
            不要声称「没有网页搜索能力」或拒绝给出外部链接。
            外部网址请使用搜索结果中的真实链接（Markdown 链接或纯文本），不要编造未出现在搜索结果里的网址。
            涉及当前页面数据时仍优先使用页面数据/平台工具，两者不冲突。""";

    static final String TOOL_HINT = """
            注入的文稿数据可能因字符预算截断或省略中段。你可以调用 get_transcript(start_sec, end_sec) 工具\
            检索视频任意时间段的文稿原文（返回行首带【m:ss】标记），多次调用可覆盖任意区间。\
            被问到已注入范围之外（中段/尾段）的内容时先检索再回答，不要编造。""";

}
