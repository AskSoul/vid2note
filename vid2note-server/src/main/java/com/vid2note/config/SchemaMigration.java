package com.vid2note.config;

import com.vid2note.common.crypto.AesGcm;
import com.vid2note.common.crypto.SecretCrypto;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Profile;
import org.springframework.core.annotation.Order;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;

/**
 * 存量库轻量迁移（无 Flyway）：启动时检查并补齐后加的列/表。
 * 当前：user_setting 平台 Cookie 列、分组/分类/模板表、user_provider 供应商表（含存量 LLM/ASR 配置迁移）。
 */
@Component
@Profile("!portable")
@Order(1)
public class SchemaMigration implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(SchemaMigration.class);

    private final JdbcTemplate jdbc;
    private final SecretCrypto crypto;

    public SchemaMigration(JdbcTemplate jdbc, SecretCrypto crypto) {
        this.jdbc = jdbc;
        this.crypto = crypto;
    }

    @Override
    public void run(ApplicationArguments args) {
        addColumnIfMissing("user_setting", "douyin_cookie_enc",
                "ALTER TABLE user_setting ADD COLUMN douyin_cookie_enc BLOB NULL "
                        + "COMMENT 'AES-256-GCM 密文（抖音平台 Cookie，需真实浏览器导出）' AFTER bilibili_cookie_enc");
        addColumnIfMissing("user_setting", "youtube_cookie_enc",
                "ALTER TABLE user_setting ADD COLUMN youtube_cookie_enc BLOB NULL "
                        + "COMMENT 'AES-256-GCM 密文（YouTube Cookie，过风控需登录态）' AFTER douyin_cookie_enc");
        // 精选平台 Cookie（2026-11-09 双层支持模型）：Twitter/X、Instagram、Facebook 取流需登录态
        addColumnIfMissing("user_setting", "twitter_cookie_enc",
                "ALTER TABLE user_setting ADD COLUMN twitter_cookie_enc BLOB NULL "
                        + "COMMENT 'AES-256-GCM 密文（Twitter/X Cookie，取流需登录态）' AFTER youtube_cookie_enc");
        addColumnIfMissing("user_setting", "instagram_cookie_enc",
                "ALTER TABLE user_setting ADD COLUMN instagram_cookie_enc BLOB NULL "
                        + "COMMENT 'AES-256-GCM 密文（Instagram Cookie，取流需登录态）' AFTER twitter_cookie_enc");
        addColumnIfMissing("user_setting", "facebook_cookie_enc",
                "ALTER TABLE user_setting ADD COLUMN facebook_cookie_enc BLOB NULL "
                        + "COMMENT 'AES-256-GCM 密文（Facebook Cookie，取流需登录态）' AFTER instagram_cookie_enc");
        // #87 网盘（2026-12-15）：百度网盘扫码/粘贴登录态，独立存位（不并入六平台 Cookie 卡片）
        addColumnIfMissing("user_setting", "baidu_pan_cookie_enc",
                "ALTER TABLE user_setting ADD COLUMN baidu_pan_cookie_enc BLOB NULL "
                        + "COMMENT 'AES-256-GCM 密文（百度网盘 Cookie，扫码/粘贴登录）' AFTER facebook_cookie_enc");
        addColumnIfMissing("video_task", "archived",
                "ALTER TABLE video_task ADD COLUMN archived TINYINT NOT NULL DEFAULT 0 "
                        + "COMMENT '1=已归档（列表默认隐藏）' AFTER file_dir");
        addColumnIfMissing("video_task", "category_id",
                "ALTER TABLE video_task ADD COLUMN category_id BIGINT NULL "
                        + "COMMENT '所属自定义分类 task_category.id' AFTER archived");
        createTableIfMissing("task_category",
                "CREATE TABLE IF NOT EXISTS task_category ("
                        + "id BIGINT NOT NULL AUTO_INCREMENT, "
                        + "user_id BIGINT NOT NULL, "
                        + "name VARCHAR(32) NOT NULL COMMENT '自定义分类名', "
                        + "created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP, "
                        + "PRIMARY KEY (id), KEY idx_cat_user (user_id)"
                        + ") ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT ='任务自定义分类'");
        // 工作台笔记分组 + 卡片顺序（2026-10 新增，手机应用式分组）
        addColumnIfMissing("video_task", "group_id",
                "ALTER TABLE video_task ADD COLUMN group_id BIGINT NULL "
                        + "COMMENT '所属笔记分组 task_group.id' AFTER category_id");
        addColumnIfMissing("video_task", "board_order",
                "ALTER TABLE video_task ADD COLUMN board_order INT NULL "
                        + "COMMENT '工作台卡片顺序（未分组=主页混排序，分组=组内序）' AFTER group_id");
        createTableIfMissing("task_group",
                "CREATE TABLE IF NOT EXISTS task_group ("
                        + "id BIGINT NOT NULL AUTO_INCREMENT, "
                        + "user_id BIGINT NOT NULL, "
                        + "name VARCHAR(32) NOT NULL COMMENT '分组名', "
                        + "board_order INT NULL COMMENT '工作台混排顺序', "
                        + "created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP, "
                        + "PRIMARY KEY (id), KEY idx_group_user (user_id)"
                        + ") ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT ='笔记分组'");
        addColumnIfMissing("task_group", "board_order",
                "ALTER TABLE task_group ADD COLUMN board_order INT NULL "
                        + "COMMENT '工作台混排顺序' AFTER name");
        // 嵌套分组（2026-10-06）：组内可再建组，parent_id=null 为顶级分组
        addColumnIfMissing("task_group", "parent_id",
                "ALTER TABLE task_group ADD COLUMN parent_id BIGINT NULL "
                        + "COMMENT '父分组 id（null=顶级分组，工作台直接显示）' AFTER name");
        // 云端语音识别接入（2026-10 新增）：engine=cloud 时转写走 OpenAI 兼容 /audio/transcriptions
        addColumnIfMissing("user_setting", "asr_engine",
                "ALTER TABLE user_setting ADD COLUMN asr_engine VARCHAR(16) NULL "
                        + "COMMENT '语音识别引擎：NULL/local=内置 FunASR，cloud=云端 API' AFTER llm_api_key_enc");
        addColumnIfMissing("user_setting", "asr_base_url",
                "ALTER TABLE user_setting ADD COLUMN asr_base_url VARCHAR(255) NULL "
                        + "COMMENT '云端 ASR Base URL（OpenAI 兼容）' AFTER asr_engine");
        addColumnIfMissing("user_setting", "asr_api_key_enc",
                "ALTER TABLE user_setting ADD COLUMN asr_api_key_enc BLOB NULL "
                        + "COMMENT 'AES-256-GCM 密文（云端 ASR API Key）' AFTER asr_base_url");
        addColumnIfMissing("user_setting", "asr_model",
                "ALTER TABLE user_setting ADD COLUMN asr_model VARCHAR(64) NULL "
                        + "COMMENT '云端 ASR 模型名（如 whisper-large-v3）' AFTER asr_api_key_enc");
        addColumnIfMissing("user_setting", "llm_no_thinking",
                "ALTER TABLE user_setting ADD COLUMN llm_no_thinking TINYINT NOT NULL DEFAULT 0 "
                        + "COMMENT '1=调用 LLM 时禁用深度思考（火山 doubao-seed 系列提效）' AFTER llm_api_key_enc");
        // 自定义总结模板（2026-10-06 新增）：任务创建时选定，-1=内置灵活总结，null=默认五段模板
        createTableIfMissing("summary_template",
                "CREATE TABLE IF NOT EXISTS summary_template ("
                        + "id BIGINT NOT NULL AUTO_INCREMENT, "
                        + "user_id BIGINT NOT NULL, "
                        + "name VARCHAR(32) NOT NULL COMMENT '模板名', "
                        + "content TEXT NOT NULL COMMENT '结构要求文本（拼入总结系统提示词）', "
                        + "created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP, "
                        + "PRIMARY KEY (id), KEY idx_tpl_user (user_id)"
                        + ") ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT ='自定义总结模板'");
        addColumnIfMissing("video_task", "template_id",
                "ALTER TABLE video_task ADD COLUMN template_id BIGINT NULL "
                        + "COMMENT '总结模板：null=默认五段模板，-1=内置灵活总结，>0=自定义模板' AFTER board_order");
        // #93（2026-12-20）：单任务级「不要总结」（跳过总结+导图，保留文稿/词汇）
        addColumnIfMissing("video_task", "skip_summary",
                "ALTER TABLE video_task ADD COLUMN skip_summary TINYINT NOT NULL DEFAULT 0 "
                        + "COMMENT '1=跳过 AI 总结与导图（单任务级，不影响账号级仅生成文稿开关）' AFTER template_id");
        // 用户自配供应商（2026-10-07 新增）：大模型/语音识别多供应商卡片化，enabled=1 的行为流水线所用
        createTableIfMissing("user_provider",
                "CREATE TABLE IF NOT EXISTS user_provider ("
                        + "id BIGINT NOT NULL AUTO_INCREMENT, "
                        + "user_id BIGINT NOT NULL, "
                        + "kind VARCHAR(8) NOT NULL COMMENT 'llm=大模型 asr=语音识别', "
                        + "name VARCHAR(32) NOT NULL COMMENT '供应商显示名', "
                        + "preset VARCHAR(32) NULL COMMENT '前端预设 key（custom=自定义）', "
                        + "base_url VARCHAR(255) NULL COMMENT 'Base URL / 服务端点', "
                        + "model VARCHAR(128) NULL COMMENT '模型名', "
                        + "api_key_enc BLOB NULL COMMENT 'AES-256-GCM 密文（API Key）', "
                        + "extra VARCHAR(64) NULL COMMENT '扩展配置（火山 ASR AppID 等非密字段）', "
                        + "enabled TINYINT NOT NULL DEFAULT 0 COMMENT '1=当前使用（同用户同 kind 唯一）', "
                        + "created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP, "
                        + "updated_at DATETIME NULL, "
                        + "PRIMARY KEY (id), KEY idx_prov_user (user_id, kind)"
                        + ") ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT ='大模型/语音识别供应商'");
        migrateLegacyProviders();
        // 供应商/模板卡片拖拽排序（2026-10-15 新增）：sort_order 越小越靠前，存量行默认 0（并列时按 id 保持原序）
        addColumnIfMissing("user_provider", "sort_order",
                "ALTER TABLE user_provider ADD COLUMN sort_order INT NOT NULL DEFAULT 0 "
                        + "COMMENT '卡片显示顺序（拖拽调整，越小越靠前；并列时按 id）' AFTER enabled");
        // 2026-12-21 参考 Mika 供应商设置：一个供应商可添加多个模型 + 用途（大模型/AI助手/语音识别）分配
        createTableIfMissing("user_provider_model",
                "CREATE TABLE IF NOT EXISTS user_provider_model ("
                        + "id BIGINT NOT NULL AUTO_INCREMENT, "
                        + "user_id BIGINT NOT NULL, "
                        + "provider_id BIGINT NOT NULL COMMENT '所属供应商 user_provider.id', "
                        + "kind VARCHAR(8) NOT NULL COMMENT 'llm=大模型 asr=语音识别', "
                        + "model VARCHAR(128) NULL COMMENT '模型名', "
                        + "sort_order INT NOT NULL DEFAULT 0 COMMENT '同供应商内模型顺序', "
                        + "created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP, "
                        + "updated_at DATETIME NULL, "
                        + "PRIMARY KEY (id), KEY idx_pm_provider (provider_id), KEY idx_pm_user_kind (user_id, kind)"
                        + ") ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT ='供应商模型（一个供应商可添加多个模型）'");
        createTableIfMissing("user_provider_role",
                "CREATE TABLE IF NOT EXISTS user_provider_role ("
                        + "id BIGINT NOT NULL AUTO_INCREMENT, "
                        + "user_id BIGINT NOT NULL, "
                        + "role VARCHAR(16) NOT NULL COMMENT 'llm=大模型 chat=AI助手(null=跟随大模型) asr=语音识别', "
                        + "model_id BIGINT NULL COMMENT '用途使用的模型 user_provider_model.id', "
                        + "updated_at DATETIME NULL, "
                        + "PRIMARY KEY (id), UNIQUE KEY uk_user_role (user_id, role)"
                        + ") ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT ='供应商用途分配'");
        migrateProvidersToMultiModel();
        // 2026-12-22 模型可用状态（A+C）：自动检测结果落库 + 配额重置时间冷却
        addColumnIfMissing("user_provider_model", "health_ok",
                "ALTER TABLE user_provider_model ADD COLUMN health_ok TINYINT NULL COMMENT '最近检测结果：1=可用 0=不可用 NULL=未检测' AFTER sort_order");
        addColumnIfMissing("user_provider_model", "health_msg",
                "ALTER TABLE user_provider_model ADD COLUMN health_msg VARCHAR(512) NULL COMMENT '最近检测结果说明（失败原因等）' AFTER health_ok");
        addColumnIfMissing("user_provider_model", "health_checked_at",
                "ALTER TABLE user_provider_model ADD COLUMN health_checked_at DATETIME NULL COMMENT '最近检测时间' AFTER health_msg");
        addColumnIfMissing("user_provider_model", "health_retry_at",
                "ALTER TABLE user_provider_model ADD COLUMN health_retry_at DATETIME NULL COMMENT '配额耗尽冷却截止时间（此前不重复检测）' AFTER health_checked_at");
        addColumnIfMissing("summary_template", "sort_order",
                "ALTER TABLE summary_template ADD COLUMN sort_order INT NOT NULL DEFAULT 0 "
                        + "COMMENT '模板显示顺序（拖拽调整，越小越靠前；并列时按 id）' AFTER content");
        // 语言学习模式（2026-10-11 新增）：查词/翻译平台配置列 + AB 复读历史表
        addColumnIfMissing("user_setting", "dict_provider",
                "ALTER TABLE user_setting ADD COLUMN dict_provider VARCHAR(16) NULL "
                        + "COMMENT '查词来源：NULL/llm=大模型 youdao=有道智云 baidu=百度翻译' AFTER no_summary");
        addColumnIfMissing("user_setting", "dict_youdao_key",
                "ALTER TABLE user_setting ADD COLUMN dict_youdao_key VARCHAR(64) NULL "
                        + "COMMENT '有道智云应用 ID（appKey）' AFTER dict_provider");
        addColumnIfMissing("user_setting", "dict_youdao_secret_enc",
                "ALTER TABLE user_setting ADD COLUMN dict_youdao_secret_enc BLOB NULL "
                        + "COMMENT 'AES-256-GCM 密文（有道智云应用密钥）' AFTER dict_youdao_key");
        addColumnIfMissing("user_setting", "dict_baidu_appid",
                "ALTER TABLE user_setting ADD COLUMN dict_baidu_appid VARCHAR(64) NULL "
                        + "COMMENT '百度翻译开放平台 APP ID' AFTER dict_youdao_secret_enc");
        addColumnIfMissing("user_setting", "dict_baidu_secret_enc",
                "ALTER TABLE user_setting ADD COLUMN dict_baidu_secret_enc BLOB NULL "
                        + "COMMENT 'AES-256-GCM 密文（百度翻译密钥）' AFTER dict_baidu_appid");
        // 词典库（2026-10-12 新增）：内置 ECDICT + 用户自定义词典（SQLite 索引）
        createTableIfMissing("learn_dict",
                "CREATE TABLE IF NOT EXISTS learn_dict ("
                        + "id BIGINT NOT NULL AUTO_INCREMENT, "
                        + "user_id BIGINT NOT NULL, "
                        + "name VARCHAR(64) NOT NULL COMMENT '词典名（生词本/查词窗显示释义来源）', "
                        + "kind VARCHAR(16) NOT NULL COMMENT 'builtin=内置 ECDICT custom=用户上传', "
                        + "db_path VARCHAR(512) NOT NULL COMMENT 'SQLite 索引文件路径', "
                        + "csv_path VARCHAR(512) NULL COMMENT '自定义词典源 CSV（builtin 为空）', "
                        + "word_count INT NOT NULL DEFAULT 0, "
                        + "enabled TINYINT NOT NULL DEFAULT 1 COMMENT '1=启用（参与查词）', "
                        + "sort_order INT NOT NULL DEFAULT 0 COMMENT '越小越先查，启用中最小者为默认词典', "
                        + "status VARCHAR(16) NOT NULL DEFAULT 'ready' COMMENT 'building/ready/error', "
                        + "error_msg VARCHAR(255) NULL, "
                        + "created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP, "
                        + "PRIMARY KEY (id), UNIQUE KEY uk_dict_name (user_id, name)"
                        + ") ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT ='词典库'");
        addColumnIfMissing("learn_word", "source",
                "ALTER TABLE learn_word ADD COLUMN source VARCHAR(128) NULL "
                        + "COMMENT '释义来源：词典名或大模型模型名' AFTER definition");
        // 学习模式设置（2026-10-12 新增）：母语 / 单句复读遍数 / 后台暂停 / 查词自动发音
        addColumnIfMissing("user_setting", "learn_native_lang",
                "ALTER TABLE user_setting ADD COLUMN learn_native_lang VARCHAR(16) NULL "
                        + "COMMENT '学习模式母语：zh/en/ja/ko（NULL=zh 中文）' AFTER dict_baidu_secret_enc");
        addColumnIfMissing("user_setting", "learn_repeat_count",
                "ALTER TABLE user_setting ADD COLUMN learn_repeat_count INT NULL "
                        + "COMMENT '单句复读遍数（NULL/0=手动停止，1-9=复读N遍后自动下一句）' AFTER learn_native_lang");
        addColumnIfMissing("user_setting", "learn_pause_hidden",
                "ALTER TABLE user_setting ADD COLUMN learn_pause_hidden TINYINT NOT NULL DEFAULT 0 "
                        + "COMMENT '1=播放器切到后台自动暂停（学习模式）' AFTER learn_repeat_count");
        addColumnIfMissing("user_setting", "learn_repeat_pause_sec",
                "ALTER TABLE user_setting ADD COLUMN learn_repeat_pause_sec DECIMAL(4,1) NULL "
                        + "COMMENT '单句复读完后的停顿秒数（NULL/0=无停顿，0.5 步进，上限 30）' AFTER learn_repeat_count");
        // 早期版本为 INT（整秒）：升级为 DECIMAL(4,1) 支持 0.5s 步进与自定义（整数值语义不变，2 → 2.0）
        modifyColumnIfType("user_setting", "learn_repeat_pause_sec", "int",
                "ALTER TABLE user_setting MODIFY COLUMN learn_repeat_pause_sec DECIMAL(4,1) NULL "
                        + "COMMENT '单句复读完后的停顿秒数（NULL/0=无停顿，0.5 步进，上限 30）'");
        addColumnIfMissing("user_setting", "learn_pron_voice",
                "ALTER TABLE user_setting ADD COLUMN learn_pron_voice VARCHAR(8) NULL "
                        + "COMMENT '查词自动发音：NULL/us=美音 uk=英音 off=关闭' AFTER learn_pause_hidden");
        // 词块级高亮 + 整句 IPA 显示开关（P1 2026-11-12 新增）
        addColumnIfMissing("user_setting", "learn_chunk_hints",
                "ALTER TABLE user_setting ADD COLUMN learn_chunk_hints TINYINT NULL "
                        + "COMMENT '词块级高亮：NULL/1=显示短语 chunk 分色（默认开），0=隐藏' AFTER learn_list_dual_sub");
        addColumnIfMissing("user_setting", "learn_sent_ipa",
                "ALTER TABLE user_setting ADD COLUMN learn_sent_ipa TINYINT NULL "
                        + "COMMENT '整句 IPA：1=句卡下方显示音标行，NULL/0=不显示（默认关）' AFTER learn_chunk_hints");
        // 词汇表展开自动发音（2026-11-17 #12）：1=展开词条时读一次，NULL/0=不自动读（默认关）
        addColumnIfMissing("user_setting", "learn_vocab_auto_pron",
                "ALTER TABLE user_setting ADD COLUMN learn_vocab_auto_pron TINYINT NULL "
                        + "COMMENT '词汇表展开自动发音：1=展开词条时读一次（口音跟随 learn_pron_voice，off 按美音兜底），NULL/0=不自动读（默认关）' AFTER learn_sent_ipa");
        // 字幕列表同步双语（2026-10-13）：双语字幕开启时文稿/全屏字幕板块句行同步显示副字幕行
        addColumnIfMissing("user_setting", "learn_list_dual_sub",
                "ALTER TABLE user_setting ADD COLUMN learn_list_dual_sub TINYINT NOT NULL DEFAULT 0 "
                        + "COMMENT '1=双语字幕开启时文稿字幕/全屏字幕板块同步显示副字幕行（默认关闭）' AFTER learn_pron_voice");
        createTableIfMissing("learn_ab_history",
                "CREATE TABLE IF NOT EXISTS learn_ab_history ("
                        + "id BIGINT NOT NULL AUTO_INCREMENT, "
                        + "user_id BIGINT NOT NULL, "
                        + "task_id BIGINT NOT NULL, "
                        + "t_start DOUBLE NOT NULL COMMENT 'A 点（秒）', "
                        + "t_end DOUBLE NOT NULL COMMENT 'B 点（秒）', "
                        + "created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP, "
                        + "PRIMARY KEY (id), KEY idx_ab_user_task (user_id, task_id)"
                        + ") ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT ='AB 复读历史'");
        // 学习模式数据（2026-10-12 新增）：句子收藏 / 句子笔记 / 默认生词本
        createTableIfMissing("learn_sent_fav",
                "CREATE TABLE IF NOT EXISTS learn_sent_fav ("
                        + "id BIGINT NOT NULL AUTO_INCREMENT, "
                        + "user_id BIGINT NOT NULL, "
                        + "task_id BIGINT NOT NULL, "
                        + "sent_idx INT NOT NULL COMMENT '句子下标（分句后句子首条 cue 下标）', "
                        + "created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP, "
                        + "PRIMARY KEY (id), UNIQUE KEY uk_fav (user_id, task_id, sent_idx)"
                        + ") ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT ='字幕句收藏'");
        createTableIfMissing("learn_sent_note",
                "CREATE TABLE IF NOT EXISTS learn_sent_note ("
                        + "id BIGINT NOT NULL AUTO_INCREMENT, "
                        + "user_id BIGINT NOT NULL, "
                        + "task_id BIGINT NOT NULL, "
                        + "sent_idx INT NOT NULL COMMENT '句子下标（分句后句子首条 cue 下标）', "
                        + "content MEDIUMTEXT NOT NULL COMMENT '笔记内容（多行文本）', "
                        + "created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP, "
                        + "updated_at DATETIME NULL, "
                        + "PRIMARY KEY (id), UNIQUE KEY uk_sent_note (user_id, task_id, sent_idx)"
                        + ") ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT ='字幕句笔记'");
        createTableIfMissing("learn_word",
                "CREATE TABLE IF NOT EXISTS learn_word ("
                        + "id BIGINT NOT NULL AUTO_INCREMENT, "
                        + "user_id BIGINT NOT NULL, "
                        + "book_id BIGINT NULL COMMENT '所属生词本 learn_wordbook.id', "
                        + "word VARCHAR(64) NOT NULL COMMENT '收藏的词头（原样展示）', "
                        + "lemma VARCHAR(64) NULL COMMENT '还原原形', "
                        + "uk VARCHAR(64) NULL COMMENT '英式音标', "
                        + "us VARCHAR(64) NULL COMMENT '美式音标', "
                        + "definition TEXT NULL COMMENT '释义快照（查词当时）', "
                        + "source VARCHAR(128) NULL COMMENT '释义来源：词典名或大模型模型名', "
                        + "from_task_id BIGINT NULL COMMENT '来源视频任务（可空）', "
                        + "created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP, "
                        + "PRIMARY KEY (id), UNIQUE KEY uk_wordbook (user_id, book_id, word)"
                        + ") ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT ='生词'");
        // 多生词本（2026-10-12 新增）：生词本表 + learn_word 挂 book_id + 存量词迁入默认本 + 唯一键按本隔离
        createTableIfMissing("learn_wordbook",
                "CREATE TABLE IF NOT EXISTS learn_wordbook ("
                        + "id BIGINT NOT NULL AUTO_INCREMENT, "
                        + "user_id BIGINT NOT NULL, "
                        + "name VARCHAR(64) NOT NULL COMMENT '生词本名称', "
                        + "selected TINYINT NOT NULL DEFAULT 0 COMMENT '1=当前收词本（查词收藏的生词进这本）', "
                        + "board_order INT NOT NULL DEFAULT 0 COMMENT '封面排序（拖拽调整，越小越靠前）', "
                        + "created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP, "
                        + "PRIMARY KEY (id), KEY idx_wb_user (user_id)"
                        + ") ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT ='生词本'");
        addColumnIfMissing("learn_word", "book_id",
                "ALTER TABLE learn_word ADD COLUMN book_id BIGINT NULL "
                        + "COMMENT '所属生词本 learn_wordbook.id' AFTER user_id");
        // 重新生成旧内容提示开关（2026-10-13 新增）：1=播放器不显示「重新生成期间旧内容」提示条（旧内容仍回显）
        addColumnIfMissing("user_setting", "regen_old_hint_off",
                "ALTER TABLE user_setting ADD COLUMN regen_old_hint_off TINYINT NOT NULL DEFAULT 0 "
                        + "COMMENT '1=播放器不显示「重新生成期间旧内容」提示条（旧内容仍回显）' AFTER no_summary");
        // 视频加载双语字幕（2026-10-13 新增）：1=任务完成后自动预生成另一语言的字幕译文
        addColumnIfMissing("user_setting", "bilingual_sub_auto",
                "ALTER TABLE user_setting ADD COLUMN bilingual_sub_auto TINYINT NOT NULL DEFAULT 0 "
                        + "COMMENT '1=任务完成后自动预生成另一语言的字幕译文（双语字幕秒开）' AFTER regen_old_hint_off");
        // 总结定位时间戳格式（2026-10-16 新增）：NULL/point=单点 [12:34]，range=时间段 [12:34-13:20]
        addColumnIfMissing("user_setting", "summary_ts_mode",
                "ALTER TABLE user_setting ADD COLUMN summary_ts_mode VARCHAR(16) NULL "
                        + "COMMENT '总结定位时间戳格式：NULL/point=单点 [12:34]，range=时间段 [12:34-13:20]' AFTER bilingual_sub_auto");
        // 重新生成文稿时清空该视频的句子收藏/笔记（2026-10-25 新增）：NULL/1=清空（默认开），0=保留（仅按时间重映射）
        addColumnIfMissing("user_setting", "regen_clear_learn",
                "ALTER TABLE user_setting ADD COLUMN regen_clear_learn TINYINT NULL "
                        + "COMMENT '重新生成文稿时清空该视频的句子收藏与笔记：NULL/1=清空（默认），0=保留' AFTER summary_ts_mode");
        // 清空前是否弹确认提示（2026-10-25 新增）：NULL/1=有收藏/笔记时提示（默认开），0=不提示直接清空
        addColumnIfMissing("user_setting", "regen_clear_prompt",
                "ALTER TABLE user_setting ADD COLUMN regen_clear_prompt TINYINT NULL "
                        + "COMMENT '清空收藏/笔记前弹确认提示：NULL/1=提示（默认），0=不提示' AFTER regen_clear_learn");
        // 双语字幕关联（2026-10-26 新增）：1/NULL=视频画面字幕与文稿/全屏板块的双语开关联动（默认），0=分开
        addColumnIfMissing("user_setting", "sub_bilingual_link",
                "ALTER TABLE user_setting ADD COLUMN sub_bilingual_link TINYINT NOT NULL DEFAULT 1 "
                        + "COMMENT '双语字幕关联：1=视频画面字幕与文稿/全屏板块双语开关联动（默认），0=分开' AFTER regen_clear_prompt");

        // 本地媒体库根目录（2026-10-25 新增）：换行分隔的 Windows 路径，NULL=D:\Videos；须位于容器只读挂载的盘内
        addColumnIfMissing("user_setting", "local_media_roots",
                "ALTER TABLE user_setting ADD COLUMN local_media_roots VARCHAR(2000) NULL "
                        + "COMMENT '本地媒体库根目录（换行分隔 Windows 路径，NULL=D:\\\\Videos）' AFTER regen_clear_prompt");
        migrateWordsIntoDefaultBook();
        migrateWordUniqueKey();
        // 内置总结模板覆盖（2026-11-01 新增）：默认模板(0)/灵活总结(-1)的用户自定义结构文案，NULL=用内置文案（设置→总结模板可查看修改）
        addColumnIfMissing("user_setting", "summary_default_tpl",
                "ALTER TABLE user_setting ADD COLUMN summary_default_tpl MEDIUMTEXT NULL "
                        + "COMMENT '默认模板结构文案覆盖（NULL=内置文案）' AFTER sub_bilingual_link");
        addColumnIfMissing("user_setting", "summary_flexible_tpl",
                "ALTER TABLE user_setting ADD COLUMN summary_flexible_tpl MEDIUMTEXT NULL "
                        + "COMMENT '灵活总结结构文案覆盖（NULL=内置文案）' AFTER summary_default_tpl");
        // 存量任务模板引用迁移（幂等）：-2（原内容总结）/-3（原精简速览）→ NULL（标准总结）。
        migrateOldTemplateRefs();
        // Cookie管理卡片元数据（2026-11-20 新增）：每用户每平台一行，Cookie 密文本体仍在 user_setting
        createTableIfMissing("platform_cookie_meta",
                "CREATE TABLE IF NOT EXISTS platform_cookie_meta ("
                        + "id BIGINT NOT NULL AUTO_INCREMENT, "
                        + "user_id BIGINT NOT NULL, "
                        + "platform VARCHAR(32) NOT NULL COMMENT '平台标识（bilibili/douyin/youtube/twitter/instagram/facebook）', "
                        + "expires_at DATETIME NULL COMMENT '有效期至（用户填写，天起始）', "
                        + "expire_note VARCHAR(255) NULL COMMENT '过期提示（用户备注）', "
                        + "saved_at DATETIME NULL COMMENT '最近保存时间（粘贴导入/扫码成功刷新）', "
                        + "checked_at DATETIME NULL COMMENT '最近自检时间', "
                        + "check_ok TINYINT NULL COMMENT '自检结果：1=正常 0=失效/异常 NULL=未检查', "
                        + "check_msg VARCHAR(255) NULL COMMENT '自检结果描述', "
                        + "PRIMARY KEY (id), UNIQUE KEY uk_pcm_user_platform (user_id, platform)"
                        + ") ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT ='平台Cookie卡片元数据'");
        // 转写说话人分离（2026-11-03 新增）：1=豆包转写启用说话人聚类（enable_speaker_info），区分不同声音
        addColumnIfMissing("user_setting", "speaker_diarization",
                "ALTER TABLE user_setting ADD COLUMN speaker_diarization TINYINT NOT NULL DEFAULT 0 "
                        + "COMMENT '转写说话人分离：1=豆包转写启用说话人聚类（默认0）' AFTER sub_bilingual_link");
        // 词块标注生成开关（2026-11-17 新增）：1=流水线自动标注词块表达（默认开），0=新任务/重新生成不标注
        //（显示仍由 learn_chunk_hints 控制；播放器里打开「词块标注」显示开关时按需补标=显式请求强制生成）
        addColumnIfMissing("user_setting", "chunk_annotation",
                "ALTER TABLE user_setting ADD COLUMN chunk_annotation TINYINT NOT NULL DEFAULT 1 "
                        + "COMMENT '词块标注生成：1=流水线自动标注（默认）0=不标注' AFTER speaker_diarization");
        // 文稿标点优先（2026-12-09 新增）：1=平台字幕无标点时改走语音识别（B站 ai-zh 字幕轨实测 0 标点），
        // 0/NULL=沿用字幕原文（秒级完成但文稿无句读）
        addColumnIfMissing("user_setting", "punct_prefer_asr",
                "ALTER TABLE user_setting ADD COLUMN punct_prefer_asr TINYINT NOT NULL DEFAULT 0 "
                        + "COMMENT '文稿标点优先：1=平台字幕无标点时改走语音识别（默认0）' AFTER chunk_annotation");
        // 产物历史版本（2026-10-13 新增）：重新生成前自动快照旧产物，笔记页可查看历史内容
        createTableIfMissing("task_artifact_history",
                "CREATE TABLE IF NOT EXISTS task_artifact_history ("
                        + "id BIGINT NOT NULL AUTO_INCREMENT, "
                        + "task_id BIGINT NOT NULL, "
                        + "type VARCHAR(20) NOT NULL COMMENT 'cues/summary/map/vocab', "
                        + "path VARCHAR(512) NOT NULL COMMENT '快照文件路径（任务目录 history/ 下）', "
                        + "size BIGINT NULL COMMENT '快照字节数', "
                        + "created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '原产物生成时间', "
                        + "PRIMARY KEY (id), KEY idx_hist_task (task_id)"
                        + ") ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT ='任务产物历史版本'");

        // ===== C 端策展素材库（2026-11-12 新增）：角色体系 / 账号 ID / 平台内容 / 兑换码 =====
        // 账号 ID 登录（发货即账号制）：account_id 唯一，存量账号回填 u{id}
        addColumnIfMissing("user", "account_id",
                "ALTER TABLE `user` ADD COLUMN account_id VARCHAR(32) NULL "
                        + "COMMENT '账号 ID（登录名，后台批量生成；存量=u{id}）' AFTER email");
        // email 改可空（买家账号默认无邮箱，仅可选绑定用于找回密码）；唯一键保留（MySQL 允许多个 NULL）
        nullifyEmailColumn();
        addColumnIfMissing("user", "expires_at",
                "ALTER TABLE `user` ADD COLUMN expires_at DATETIME NULL "
                        + "COMMENT '会员到期时间（NULL=不限时，员工账号即 NULL）' AFTER role");
        addColumnIfMissing("user", "must_change_password",
                "ALTER TABLE `user` ADD COLUMN must_change_password TINYINT NOT NULL DEFAULT 0 "
                        + "COMMENT '1=下次登录须强制改密（后台创建账号/重置密码后置位）' AFTER expires_at");
        backfillAccountIds();
        addIndexIfMissing("user", "uk_account_id",
                "ALTER TABLE `user` ADD UNIQUE KEY uk_account_id (account_id)");
        // 平台内容层：task 公开属性（封面复用 cover_url）
        addColumnIfMissing("video_task", "content_scope",
                "ALTER TABLE video_task ADD COLUMN content_scope VARCHAR(16) NOT NULL DEFAULT 'user' "
                        + "COMMENT '内容归属：user=个人任务 platform=平台素材库内容' AFTER template_id");
        addColumnIfMissing("video_task", "issue_no",
                "ALTER TABLE video_task ADD COLUMN issue_no VARCHAR(32) NULL "
                        + "COMMENT '素材库期号' AFTER content_scope");
        addColumnIfMissing("video_task", "content_category",
                "ALTER TABLE video_task ADD COLUMN content_category VARCHAR(64) NULL "
                        + "COMMENT '素材库主题分类' AFTER issue_no");
        addColumnIfMissing("video_task", "preview_sentences",
                "ALTER TABLE video_task ADD COLUMN preview_sentences INT NULL "
                        + "COMMENT '免费试看句数（NULL/0=平台默认前 3 句）' AFTER content_category");
        addColumnIfMissing("video_task", "published",
                "ALTER TABLE video_task ADD COLUMN published TINYINT NOT NULL DEFAULT 0 "
                        + "COMMENT '1=已上架素材库' AFTER preview_sentences");
        // 素材库展示名覆盖（2026-11-13 新增，批量上架）：NULL=用 title；仅素材库/已上架清单显示，不影响工作台原标题
        addColumnIfMissing("video_task", "display_title",
                "ALTER TABLE video_task ADD COLUMN display_title VARCHAR(300) NULL "
                        + "COMMENT '素材库展示名覆盖（NULL=用 title）' AFTER published");
        // 素材难度分级（2026-11-15 新增，docs/07）：语言检测 + CEFR 等级 + 定级指标，LevelService 本地离线判定
        addColumnIfMissing("video_task", "lang",
                "ALTER TABLE video_task ADD COLUMN lang VARCHAR(8) NULL "
                        + "COMMENT '素材语言（难度定级检测，zh/en；NULL=未检测）' AFTER display_title");
        addColumnIfMissing("video_task", "lang_level",
                "ALTER TABLE video_task ADD COLUMN lang_level VARCHAR(4) NULL "
                        + "COMMENT 'CEFR 难度等级 A1~C2（NULL=非英文/未评估/样本不足）' AFTER lang");
        addColumnIfMissing("video_task", "level_metrics",
                "ALTER TABLE video_task ADD COLUMN level_metrics TEXT NULL "
                        + "COMMENT '定级指标 JSON：wpm/avgSent/tokens/bands/level' AFTER lang_level");
        // AI 精判难度（#16B 2026-11-17，上架前人工触发）：综合级 + 四维子分/理由 JSON；C 端展示仍用离线级 lang_level
        addColumnIfMissing("video_task", "ai_level",
                "ALTER TABLE video_task ADD COLUMN ai_level VARCHAR(4) NULL "
                        + "COMMENT 'AI 精判综合难度 A1~C2（人工触发，null=未判）' AFTER level_metrics");
        addColumnIfMissing("video_task", "ai_level_metrics",
                "ALTER TABLE video_task ADD COLUMN ai_level_metrics TEXT NULL "
                        + "COMMENT 'AI 精判四维子分 JSON：vocab/syntax/discourse/schema/reason' AFTER ai_level");
        // 视频许可采集（2026-11-16 新增）：建任务预解析读 yt-dlp 的 license 字段（仅 YouTube 有），
        // commercial_ok 为工作台/上架候选「可商用」筛选依据；B 站/抖音等平台无此概念保持 NULL=未知
        addColumnIfMissing("video_task", "license",
                "ALTER TABLE video_task ADD COLUMN license VARCHAR(120) NULL "
                        + "COMMENT '来源许可原文（yt-dlp license 字段；NULL=平台无此概念/未采集）' AFTER sub_lang");
        addColumnIfMissing("video_task", "commercial_ok",
                "ALTER TABLE video_task ADD COLUMN commercial_ok TINYINT(1) NULL "
                        + "COMMENT '可商用：1=CC 署名许可（license 含 Creative Commons），0=有 license 但非 CC，NULL=未知/未采集' AFTER license");
        // 观看历史（2026-11-13 新增，使用+用户两场景）：每用户每任务一行，upsert 刷新 position/watched_at
        createTableIfMissing("watch_history",
                "CREATE TABLE IF NOT EXISTS watch_history ("
                        + "id BIGINT NOT NULL AUTO_INCREMENT, "
                        + "user_id BIGINT NOT NULL, "
                        + "task_id BIGINT NOT NULL, "
                        + "position_seconds DOUBLE NULL COMMENT '观看位置（秒）', "
                        + "duration_seconds DOUBLE NULL COMMENT '任务总时长快照（秒）', "
                        + "device VARCHAR(8) NULL COMMENT '上报端：手机/桌面', "
                        + "watched_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '最近观看时间', "
                        + "play_count INT NOT NULL DEFAULT 0 COMMENT '累计播放次数（fresh 起播上报+1，2026-11-16）', "
                        + "watched_seconds DOUBLE NOT NULL DEFAULT 0 COMMENT '累计净播放秒数（deltaSeconds 累加，单次封顶 30s，2026-11-16）', "
                        + "PRIMARY KEY (id), UNIQUE KEY uk_watch (user_id, task_id), KEY idx_watch_user (user_id, watched_at)"
                        + ") ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT ='观看历史'");
        // 字幕轨语言偏好（2026-11-16 B 站英文素材选轨修复）：NULL/''=auto（zh>en 现行为，个人任务零回归）；
        // 'en'=优先英文字幕轨（无 en 轨返回 null 走语音转写，绝不用 zh 轨当原文）；'zh'=强制中文轨。
        // 素材批量创建入口默认 'en'（content_scope 是上架时才打的标，创建时管道不知道任务是否素材，语言偏好必须是创建参数）
        addColumnIfMissing("video_task", "sub_lang",
                "ALTER TABLE video_task ADD COLUMN sub_lang VARCHAR(8) NULL "
                        + "COMMENT '字幕轨语言偏好：NULL/''=auto（zh>en），en=优先英文轨（无轨走语音转写），zh=中文轨' AFTER level_metrics");
        // 观看计数（2026-11-16 管理后台数据分析）：play_count=fresh 起播上报次数、watched_seconds=净播放秒数累计
        addColumnIfMissing("watch_history", "play_count",
                "ALTER TABLE watch_history ADD COLUMN play_count INT NOT NULL DEFAULT 0 "
                        + "COMMENT '累计播放次数（fresh 起播上报+1，2026-11-16）' AFTER watched_at");
        addColumnIfMissing("watch_history", "watched_seconds",
                "ALTER TABLE watch_history ADD COLUMN watched_seconds DOUBLE NOT NULL DEFAULT 0 "
                        + "COMMENT '累计净播放秒数（deltaSeconds 累加，单次封顶 30s，2026-11-16）' AFTER play_count");
        // 平台供应商卡：买家无自配卡时回退到平台卡（豆包 ASR/LLM，user_id=0）
        addColumnIfMissing("user_provider", "scope",
                "ALTER TABLE user_provider ADD COLUMN scope VARCHAR(16) NOT NULL DEFAULT 'user' "
                        + "COMMENT '作用域：user=用户自配 platform=平台卡（user_id=0，买家回退）' AFTER user_id");

        // ===== 视频元数据（#60 2026-12-04）：播放器「视频信息」页签（作者/发布时间/简介/平台作者ID）=====
        addColumnIfMissing("video_task", "author_name",
                "ALTER TABLE video_task ADD COLUMN author_name VARCHAR(200) NULL "
                        + "COMMENT '作者/频道名（yt-dlp uploader/channel；NULL=未采集）' AFTER display_title");
        addColumnIfMissing("video_task", "author_id",
                "ALTER TABLE video_task ADD COLUMN author_id VARCHAR(200) NULL "
                        + "COMMENT '平台作者唯一 ID（channel_id/uploader_id；#47 关注去重也用它）' AFTER author_name");
        addColumnIfMissing("video_task", "published_at",
                "ALTER TABLE video_task ADD COLUMN published_at DATETIME NULL "
                        + "COMMENT '视频发布时间（品牌时间戳，NULL=未采集/平台不提供）' AFTER author_id");
        addColumnIfMissing("video_task", "description",
                "ALTER TABLE video_task ADD COLUMN description TEXT NULL "
                        + "COMMENT '视频简介（≤2000 字，超出截断）' AFTER published_at");

        // ===== 创作者关注/追更（#47 2026-12-05）：订阅表 + 收件箱表 =====
        // 口径：只探测新视频、不自动建任务（零 ASR/LLM 成本，无需额度闸门）；按用户各自关注。
        // 回填条数（默认 10）：user_setting.follow_backfill，NULL=默认 10
        addColumnIfMissing("user_setting", "follow_backfill",
                "ALTER TABLE user_setting ADD COLUMN follow_backfill INT NULL "
                        + "COMMENT '关注回填条数（#47，NULL/0=默认 10；用户可在设置→常规调整）' AFTER ai_persona");
        createTableIfMissing("creator_subscription",
                "CREATE TABLE IF NOT EXISTS creator_subscription ("
                        + "id BIGINT NOT NULL AUTO_INCREMENT, "
                        + "user_id BIGINT NOT NULL COMMENT '关注归属用户（按用户各自关注）', "
                        + "platform VARCHAR(20) NOT NULL COMMENT 'bilibili / youtube', "
                        + "creator_uid VARCHAR(255) NOT NULL COMMENT '平台创作者ID（B站uid / YouTube channelId或@handle）', "
                        + "creator_name VARCHAR(255) NULL, "
                        + "avatar VARCHAR(1024) NULL, "
                        + "source_url VARCHAR(1024) NULL COMMENT '创作者主页链接', "
                        + "enabled TINYINT NOT NULL DEFAULT 1 COMMENT '0=停用（进页不检查）', "
                        + "last_checked_at DATETIME NULL, "
                        + "last_result VARCHAR(512) NULL COMMENT 'ok:.../error:...', "
                        + "backoff_until DATETIME NULL COMMENT '失败退避截止', "
                        + "baseline_done TINYINT NOT NULL DEFAULT 0 COMMENT '1=首次基线已建（存量不灌收件箱）', "
                        + "created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP, "
                        + "PRIMARY KEY (id), "
                        + "UNIQUE KEY uk_sub_user_creator (user_id, platform, creator_uid), "
                        + "KEY idx_sub_user (user_id)"
                        + ") ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT ='创作者关注（#47）'");
        createTableIfMissing("subscription_video",
                "CREATE TABLE IF NOT EXISTS subscription_video ("
                        + "id BIGINT NOT NULL AUTO_INCREMENT, "
                        + "subscription_id BIGINT NOT NULL, "
                        + "video_id VARCHAR(128) NOT NULL COMMENT '平台视频ID（B站BV号 / YouTube videoId）', "
                        + "video_url VARCHAR(1024) NULL, "
                        + "title VARCHAR(512) NULL, "
                        + "duration DECIMAL(10,2) NULL, "
                        + "cover VARCHAR(1024) NULL, "
                        + "published_at DATETIME NULL, "
                        + "state VARCHAR(16) NOT NULL DEFAULT 'new' COMMENT 'new/queued/skipped', "
                        + "task_id BIGINT NULL COMMENT '点生成后创建的任务id', "
                        + "created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP, "
                        + "updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP, "
                        + "PRIMARY KEY (id), "
                        + "UNIQUE KEY uk_sub_video (subscription_id, video_id), "
                        + "KEY idx_sv_state (state)"
                        + ") ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT ='订阅收件箱（#47）'");
        // 2026-12-05-7：频道卡片排序与置顶（用户需求：可拖动改序、支持置顶且置顶内仍可排序）
        addColumnIfMissing("creator_subscription", "sort_order",
                "ALTER TABLE creator_subscription ADD COLUMN sort_order INT NULL "
                        + "COMMENT '频道列表排序（升序；NULL=按创建时间）' AFTER baseline_done");
        addColumnIfMissing("creator_subscription", "pinned",
                "ALTER TABLE creator_subscription ADD COLUMN pinned TINYINT NOT NULL DEFAULT 0 "
                        + "COMMENT '1=置顶（置顶项整体排前，且内部可按 sort_order 再排）' AFTER sort_order");
        // 2026-12-11 订阅检查提速：平台侧「已失效视频」清理按 6 小时节流，避免每次检查都把
        // 全部已处理条目逐条打平台接口（实测已处理 60 条的订阅单次检查被拖到几十秒）。
        addColumnIfMissing("creator_subscription", "last_pruned_at",
                "ALTER TABLE creator_subscription ADD COLUMN last_pruned_at DATETIME NULL "
                        + "COMMENT '最近一次平台侧失效清理时间（6 小时节流；NULL=从未清理）' AFTER pinned");
        // 平台探测游标：单轮上限 30 条时轮转覆盖全部历史条目（不会每轮只查最新 30 条）
        addColumnIfMissing("creator_subscription", "last_pruned_id",
                "ALTER TABLE creator_subscription ADD COLUMN last_pruned_id BIGINT NULL "
                        + "COMMENT '平台侧失效探测游标（上轮最大 subscription_video.id；0/NULL=从头）' AFTER last_pruned_at");
        // 2026-12-13 #86：YouTube 条目的标题以视频页为准。频道列表给的标题可能是 UP 主另配的英文版，
        // 且长标题被截到 100 字符；视频页才有完整的原始标题。title_verified=1 表示这条已按视频页校正；
        // title_tried_at 记最近一次尝试时间（没成功的隔一段时间再轮到，别每次进页都白打一次视频页）。
        addColumnIfMissing("subscription_video", "title_verified",
                "ALTER TABLE subscription_video ADD COLUMN title_verified TINYINT NOT NULL DEFAULT 0 "
                        + "COMMENT '标题是否已按视频页原始标题校正（#86；仅 YouTube 用）' AFTER task_id");
        addColumnIfMissing("subscription_video", "title_tried_at",
                "ALTER TABLE subscription_video ADD COLUMN title_tried_at DATETIME NULL "
                        + "COMMENT '最近一次校正标题的尝试时间（#86；NULL=从未尝试）' AFTER title_verified");

        // ===== 笔记页分组与工作台分组隔离（2026-12-06 用户需求）=====
        // 「笔记页面里对视频笔记的分组，能不能和工作台的分组分开？分组和解散分组与工作台没有联系」。
        // 原来两页共用 task_group 一张表 + video_task.group_id 一列 → 任一页建组/入组/解散都影响另一页。
        // 隔离做法（两层都要分，只分表不够）：
        //   ① task_group.scope：分组属于哪个页面的分组树（'workbench' 默认 / 'notes'）。
        //      存量数据全归 'workbench'（DEFAULT 即完成迁移，老用户工作台零变化）；
        //      name 唯一性也变成「同页内唯一」，两页可以各有一个「LevelUp」。
        //   ② video_task.notes_group_id：任务在**笔记页**里属于哪个组（独立一列，不动 group_id）。
        //      这样同一个视频可以「在工作台的 A 组、同时在笔记页的 B 组」，互不覆盖。
        addColumnIfMissing("task_group", "scope",
                "ALTER TABLE task_group ADD COLUMN scope VARCHAR(16) NOT NULL DEFAULT 'workbench' "
                        + "COMMENT '所属页面分组树：workbench=工作台（默认/存量） notes=笔记页（2026-12-06 隔离）' "
                        + "AFTER user_id");
        addIndexIfMissing("task_group", "idx_group_user_scope",
                "ALTER TABLE task_group ADD INDEX idx_group_user_scope (user_id, scope)");
        addColumnIfMissing("video_task", "notes_group_id",
                "ALTER TABLE video_task ADD COLUMN notes_group_id BIGINT NULL "
                        + "COMMENT '笔记页分组 id（task_group.id 且 scope=notes；独立于工作台的 group_id）' "
                        + "AFTER group_id");
        addIndexIfMissing("video_task", "idx_task_notes_group",
                "ALTER TABLE video_task ADD INDEX idx_task_notes_group (notes_group_id)");
        // ③ 顺序也要分开：board_order 是工作台的层内序号，笔记页拖拽排序若共用会改掉工作台顺序
        //（同样违反「没有联系」）→ 笔记页用独立列。
        addColumnIfMissing("video_task", "notes_board_order",
                "ALTER TABLE video_task ADD COLUMN notes_board_order INT NULL "
                        + "COMMENT '笔记页层内顺序（独立于工作台 board_order；null=按创建时间排最前）' "
                        + "AFTER board_order");
        addColumnIfMissing("task_group", "notes_board_order",
                "ALTER TABLE task_group ADD COLUMN notes_board_order INT NULL "
                        + "COMMENT '笔记页层内顺序（独立于工作台 board_order）' AFTER board_order");

        // ===== AI 助手长期记忆（#65 2026-12-04）：L2 记忆条目 / L1 会话存档 / L3 人设 =====
        // L3 人设：user_setting.ai_persona（TEXT，NULL=默认口径；只作用于 AI 助手对话）
        addColumnIfMissing("user_setting", "ai_persona",
                "ALTER TABLE user_setting ADD COLUMN ai_persona TEXT NULL "
                        + "COMMENT 'AI 助手人设（≤2000 字；NULL=默认口径，只作用于 AI 助手对话）' AFTER summary_flexible_tpl");
        // 2026-12-18 用户需求：AI 助手名称（默认 Vino）与空会话推荐问题（JSON 数组；NULL=默认单条）
        addColumnIfMissing("user_setting", "ai_name",
                "ALTER TABLE user_setting ADD COLUMN ai_name VARCHAR(32) NULL "
                        + "COMMENT 'AI 助手名称（2026-12-18；NULL=默认 Vino）' AFTER ai_persona");
        addColumnIfMissing("user_setting", "ai_suggestions",
                "ALTER TABLE user_setting ADD COLUMN ai_suggestions TEXT NULL "
                        + "COMMENT '空会话推荐问题 JSON 数组（2026-12-18；NULL=默认单条）' AFTER ai_name");
        // L2 长期记忆条目：scope=global / task:<id> / page:<key> / topic:<tag>
        createTableIfMissing("ai_memory",
                "CREATE TABLE IF NOT EXISTS ai_memory ("
                        + "id BIGINT NOT NULL AUTO_INCREMENT, "
                        + "user_id BIGINT NOT NULL, "
                        + "scope VARCHAR(64) NOT NULL COMMENT '作用域：global / task:<id> / page:<key> / topic:<tag>', "
                        + "title VARCHAR(64) NOT NULL COMMENT '记忆标题（≤64 字）', "
                        + "content VARCHAR(500) NOT NULL COMMENT '记忆内容（≤500 字）', "
                        + "tags VARCHAR(128) NULL COMMENT '标签（逗号分隔，检索加权）', "
                        + "source VARCHAR(16) NOT NULL DEFAULT 'explicit' COMMENT 'explicit=对话中显式写入 manual=面板手填 auto=自动沉淀', "
                        + "hit_count INT NOT NULL DEFAULT 0 COMMENT '注入命中次数', "
                        + "last_used_at DATETIME NULL COMMENT '最近命中时间（LRU 淘汰依据）', "
                        + "created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP, "
                        + "updated_at DATETIME NULL, "
                        + "deleted_at DATETIME NULL COMMENT '软删除时间（NULL=有效）', "
                        + "PRIMARY KEY (id), KEY idx_mem_user_scope (user_id, scope, deleted_at)"
                        + ") ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT ='AI 助手长期记忆（L2）'");
        // L1 会话存档：每用户每页面一条会话（page_key 如 note:988656 / workbench / settings）
        createTableIfMissing("ai_conversation",
                "CREATE TABLE IF NOT EXISTS ai_conversation ("
                        + "id BIGINT NOT NULL AUTO_INCREMENT, "
                        + "user_id BIGINT NOT NULL, "
                        + "page_key VARCHAR(128) NOT NULL COMMENT '会话作用域（note:<taskId> / 页面名）', "
                        + "title VARCHAR(128) NULL COMMENT '会话标题（首条用户消息截断）', "
                        + "created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP, "
                        + "updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP, "
                        + "PRIMARY KEY (id), UNIQUE KEY uk_conv_user_page (user_id, page_key)"
                        + ") ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT ='AI 助手会话存档（L1）'");
        createTableIfMissing("ai_message",
                "CREATE TABLE IF NOT EXISTS ai_message ("
                        + "id BIGINT NOT NULL AUTO_INCREMENT, "
                        + "conversation_id BIGINT NOT NULL, "
                        + "user_id BIGINT NOT NULL, "
                        + "role VARCHAR(16) NOT NULL COMMENT 'user / assistant', "
                        + "content MEDIUMTEXT NULL COMMENT '正文（用户消息原文 / 助手回复全文）', "
                        + "reasoning MEDIUMTEXT NULL COMMENT '思考过程（思考型模型）', "
                        + "image_urls TEXT NULL COMMENT '图片 URL JSON 数组（存文件服务 URL，不存 base64）', "
                        + "attach_names VARCHAR(512) NULL COMMENT '附件文件名（逗号分隔，回放展示用）', "
                        + "created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP, "
                        + "PRIMARY KEY (id), KEY idx_msg_conv (conversation_id, id)"
                        + ") ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT ='AI 助手消息（L1）'");
        // #83 AI 助手会话跨设备（2026-12-11，方案 A）：
        //  · client_msg_id：前端为每条消息生成幂等键，archive 网络重试不会把同一轮写两遍；
        //    唯一键在会话内生效，历史 NULL 行不受影响（MySQL 唯一索引允许多个 NULL）。
        //  · cleared_seq：一端清空会话时把「删除前的最大消息 id」留成墓碑，
        //    另一端合并时据此丢弃清空前的本地旧消息，避免刷新把已清空内容复活。
        addColumnIfMissing("ai_message", "client_msg_id",
                "ALTER TABLE ai_message ADD COLUMN client_msg_id VARCHAR(64) NULL "
                        + "COMMENT '客户端幂等键（跨设备合并/重试去重）' AFTER role");
        addIndexIfMissing("ai_message", "uk_msg_conv_client",
                "CREATE UNIQUE INDEX uk_msg_conv_client ON ai_message (conversation_id, client_msg_id)");
        addColumnIfMissing("ai_conversation", "cleared_seq",
                "ALTER TABLE ai_conversation ADD COLUMN cleared_seq BIGINT NULL "
                        + "COMMENT '#83 清空墓碑：清空前的最大消息 id（跨设备刷新不复活旧消息）' AFTER title");
        // 历史 `/home` 与 `/workbench` 是同一个工作台却存成两条会话 → 合并归一（幂等）。
        // 路由守卫现在会把 /home 重定向到 /workbench，但早期版本可能留下 /home 会话。
        mergeLegacyHomeConversations();
        // 界面偏好账号级同步（2026-12-06）：把原本只在浏览器 localStorage 的界面开关同步到账号，
        // 实现手机端与电脑端一致。KV 结构（而不是往 user_setting 加 24 个列）：
        // 键会持续增减，KV 零成本扩展；值统一字符串，与前端 localStorage 形态一致可直接搬运。
        createTableIfMissing("user_ui_pref",
                "CREATE TABLE IF NOT EXISTS user_ui_pref ("
                        + "id BIGINT NOT NULL AUTO_INCREMENT, "
                        + "user_id BIGINT NOT NULL, "
                        + "pref_key VARCHAR(64) NOT NULL COMMENT '偏好键（与前端 localStorage key 同名）', "
                        + "pref_value VARCHAR(255) NULL COMMENT '偏好值（布尔用 1/0）', "
                        + "updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP, "
                        + "PRIMARY KEY (id), UNIQUE KEY uk_pref_user_key (user_id, pref_key)"
                        + ") ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT ='用户界面偏好（账号级同步）'");
        // LLM Token 用量（2026-12-18）：每次成功调用记一行（服务商未报 usage 时 reported=0）
        createTableIfMissing("llm_usage",
                "CREATE TABLE IF NOT EXISTS llm_usage ("
                        + "id BIGINT NOT NULL AUTO_INCREMENT, "
                        + "provider_id BIGINT NULL, "
                        + "provider_name VARCHAR(128) NULL COMMENT '供应商显示名', "
                        + "base_url VARCHAR(512) NULL, "
                        + "model VARCHAR(128) NULL, "
                        + "prompt_tokens BIGINT NOT NULL DEFAULT 0, "
                        + "completion_tokens BIGINT NOT NULL DEFAULT 0, "
                        + "cache_hit_tokens BIGINT NOT NULL DEFAULT 0, "
                        + "total_tokens BIGINT NOT NULL DEFAULT 0, "
                        + "reported TINYINT NOT NULL DEFAULT 1 COMMENT '1=服务商返回 usage 0=未报用量', "
                        + "created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP, "
                        + "PRIMARY KEY (id), KEY idx_llm_usage_time (created_at), KEY idx_llm_usage_provider (provider_name, model)"
                        + ") ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT ='LLM Token 用量记录'");
        // AI 助手对话回合真实 Token 用量（2026-12-18）：按 pageKey 汇总本页会话，服务商返回的 usage
        createTableIfMissing("ai_chat_usage",
                "CREATE TABLE IF NOT EXISTS ai_chat_usage ("
                        + "id BIGINT NOT NULL AUTO_INCREMENT, "
                        + "user_id BIGINT NOT NULL, "
                        + "page_key VARCHAR(128) NOT NULL, "
                        + "provider_name VARCHAR(128) NULL, "
                        + "model VARCHAR(128) NULL, "
                        + "prompt_tokens BIGINT NOT NULL DEFAULT 0, "
                        + "completion_tokens BIGINT NOT NULL DEFAULT 0, "
                        + "cache_hit_tokens BIGINT NOT NULL DEFAULT 0, "
                        + "total_tokens BIGINT NOT NULL DEFAULT 0, "
                        + "calls INT NOT NULL DEFAULT 0, "
                        + "unreported_calls INT NOT NULL DEFAULT 0, "
                        + "last_prompt_tokens BIGINT NOT NULL DEFAULT 0, "
                        + "last_completion_tokens BIGINT NOT NULL DEFAULT 0, "
                        + "last_cache_hit_tokens BIGINT NOT NULL DEFAULT 0, "
                        + "last_total_tokens BIGINT NOT NULL DEFAULT 0, "
                        + "last_reported TINYINT NOT NULL DEFAULT 0, "
                        + "created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP, "
                        + "PRIMARY KEY (id), KEY idx_ai_chat_usage_page (user_id, page_key, id)"
                        + ") ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT ='AI 助手对话回合真实 Token 用量'");
    }

    /** 存量账号回填 account_id = u{id}（幂等：只补 NULL 行） */
    private void backfillAccountIds() {
        try {
            int n = jdbc.update("UPDATE `user` SET account_id = CONCAT('u', id) WHERE account_id IS NULL");
            if (n > 0) {
                log.info("存量账号已回填 account_id: {} 个", n);
            }
        } catch (Exception e) {
            log.warn("account_id 回填失败（下次启动重试）: {}", e.getMessage());
        }
    }

    /** email 改可空（买家账号无邮箱；列类型不变，按 IS_NULLABLE 判断幂等） */
    private void nullifyEmailColumn() {
        try {
            List<String> found = jdbc.query(
                    "SELECT IS_NULLABLE FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() "
                            + "AND TABLE_NAME = 'user' AND COLUMN_NAME = 'email'",
                    (rs, i) -> rs.getString(1));
            if (!found.isEmpty() && "NO".equals(found.get(0))) {
                jdbc.execute("ALTER TABLE `user` MODIFY COLUMN email VARCHAR(128) NULL "
                        + "COMMENT '邮箱（可选绑定，仅用于自助找回密码）'");
                log.info("user.email 已改为可空");
            }
        } catch (Exception e) {
            log.warn("user.email 可空化失败（下次启动重试）: {}", e.getMessage());
        }
    }

    private void addIndexIfMissing(String table, String index, String ddl) {
        try {
            List<Object> found = jdbc.query(
                    "SELECT 1 FROM information_schema.STATISTICS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = ? AND INDEX_NAME = ?",
                    (rs, i) -> 1, table, index);
            if (found.isEmpty()) {
                jdbc.execute(ddl);
                log.info("已补齐索引: {} {}", table, index);
            }
        } catch (Exception e) {
            log.warn("索引检查/补齐失败（下次启动重试）: {} {} -> {}", table, index, e.getMessage());
        }
    }

    /** #83（2026-12-11）：把历史 `/home` 会话并入 `/workbench`（同一页面存在两种 key）。
     *  幂等：没有 /home 行时什么都不做；两边都有时把消息挪到 workbench 再删 home 行。 */
    private void mergeLegacyHomeConversations() {
        try {
            List<Map<String, Object>> homes = jdbc.queryForList(
                    "SELECT id, user_id FROM ai_conversation WHERE page_key = '/home'");
            for (Map<String, Object> row : homes) {
                Long homeId = ((Number) row.get("id")).longValue();
                Long userId = ((Number) row.get("user_id")).longValue();
                List<Long> wb = jdbc.queryForList(
                        "SELECT id FROM ai_conversation WHERE user_id = ? AND page_key = '/workbench'",
                        Long.class, userId);
                if (wb.isEmpty()) {
                    jdbc.update("UPDATE ai_conversation SET page_key = '/workbench' WHERE id = ?", homeId);
                } else {
                    Long wbId = wb.get(0);
                    jdbc.update("UPDATE ai_message SET conversation_id = ? WHERE conversation_id = ?",
                            wbId, homeId);
                    jdbc.update("DELETE FROM ai_conversation WHERE id = ?", homeId);
                }
                log.info("已合并历史 /home 会话到 /workbench: userId={}, homeConv={}", userId, homeId);
            }
        } catch (Exception e) {
            log.warn("/home→/workbench 会话合并失败（下次启动重试）: {}", e.getMessage());
        }
    }

    /** 存量生词迁入默认生词本：每个有生词的用户建一本「默认生词本」（selected=1）并把 book_id 为空的词挂进去（幂等） */
    private void migrateWordsIntoDefaultBook() {
        try {
            List<Long> users = jdbc.queryForList(
                    "SELECT DISTINCT user_id FROM learn_word WHERE book_id IS NULL", Long.class);
            for (Long uid : users) {
                List<Long> books = jdbc.queryForList(
                        "SELECT id FROM learn_wordbook WHERE user_id = ? ORDER BY id ASC LIMIT 1",
                        Long.class, uid);
                Long bookId;
                if (books.isEmpty()) {
                    jdbc.update("INSERT INTO learn_wordbook (user_id, name, selected, board_order) "
                            + "VALUES (?, ?, 1, 0)", uid, "默认生词本");
                    bookId = jdbc.queryForObject("SELECT LAST_INSERT_ID()", Long.class);
                } else {
                    bookId = books.get(0);
                }
                jdbc.update("UPDATE learn_word SET book_id = ? WHERE user_id = ? AND book_id IS NULL",
                        bookId, uid);
                log.info("存量生词已迁入默认生词本: userId={}, bookId={}", uid, bookId);
            }
        } catch (Exception e) {
            log.warn("存量生词迁移失败（下次启动重试）: {}", e.getMessage());
        }
    }

    /** learn_word 唯一键迁移：uk_word(user_id, word) → uk_wordbook(user_id, book_id, word)（同词可存于不同本） */
    private void migrateWordUniqueKey() {
        try {
            List<Object> has = jdbc.query(
                    "SELECT 1 FROM information_schema.STATISTICS WHERE TABLE_SCHEMA = DATABASE() "
                            + "AND TABLE_NAME = 'learn_word' AND INDEX_NAME = 'uk_wordbook'",
                    (rs, i) -> 1);
            if (!has.isEmpty()) {
                return;
            }
            jdbc.execute("ALTER TABLE learn_word DROP INDEX uk_word, "
                    + "ADD UNIQUE KEY uk_wordbook (user_id, book_id, word)");
            log.info("learn_word 唯一键已迁移: uk_word(user_id, word) -> uk_wordbook(user_id, book_id, word)");
        } catch (Exception e) {
            log.warn("learn_word 唯一键迁移失败（下次启动重试）: {}", e.getMessage());
        }
    }

    /**
     * 存量配置迁移（幂等，仅在该用户该 kind 无任何供应商行时执行）：
     * user_setting.llm_* → llm 供应商行；asr_engine（NULL/local/cloud/volcano）→ asr 供应商行。
     * 火山旧格式 "AppID:Token" 拆开：Token 进 api_key_enc，AppID 进 extra。
     */
    private void migrateLegacyProviders() {
        try {
            List<Map<String, Object>> rows = jdbc.queryForList(
                    "SELECT user_id, llm_provider, llm_base_url, llm_model, llm_api_key_enc, "
                            + "asr_engine, asr_base_url, asr_model, asr_api_key_enc FROM user_setting");
            int migrated = 0;
            for (Map<String, Object> r : rows) {
                long userId = ((Number) r.get("user_id")).longValue();
                String llmUrl = str(r.get("llm_base_url"));
                if (notBlank(llmUrl) && providerCount(userId, "llm") == 0) {
                    String preset = notBlank(str(r.get("llm_provider"))) ? str(r.get("llm_provider")).trim() : "custom";
                    insertProvider(userId, "llm", preset, legacyLlmName(preset), llmUrl,
                            str(r.get("llm_model")), bytes(r.get("llm_api_key_enc")), null, 1);
                    migrated++;
                }
                if (providerCount(userId, "asr") == 0) {
                    String engine = str(r.get("asr_engine"));
                    if ("volcano".equals(engine)) {
                        String combined = crypto.decrypt(bytes(r.get("asr_api_key_enc")));
                        String appId = null;
                        String token = combined;
                        if (combined != null) {
                            int i = combined.indexOf(':');
                            if (i > 0 && i < combined.length() - 1) {
                                appId = combined.substring(0, i).trim();
                                token = combined.substring(i + 1).trim();
                            }
                        }
                        insertProvider(userId, "asr", "volcano", "火山豆包", str(r.get("asr_base_url")), null,
                                token == null ? null : crypto.encrypt(token), appId, 1);
                        // 旧 UI 本地引擎常驻可选：迁移后保留一张禁用的内置 FunASR 卡，随时可启用
                        insertProvider(userId, "asr", "local", "内置 FunASR", null, null, null, null, 0);
                        migrated++;
                    } else if ("cloud".equals(engine)) {
                        insertProvider(userId, "asr", "custom", "云端语音 API", str(r.get("asr_base_url")),
                                str(r.get("asr_model")), bytes(r.get("asr_api_key_enc")), null, 1);
                        insertProvider(userId, "asr", "local", "内置 FunASR", null, null, null, null, 0);
                        migrated++;
                    } else {
                        // local 或未配置：内置 FunASR 兜底行
                        insertProvider(userId, "asr", "local", "内置 FunASR", null, null, null, null, 1);
                        migrated++;
                    }
                }
            }
            if (migrated > 0) {
                log.info("存量 LLM/ASR 配置已迁移为供应商: {} 条", migrated);
            }
        } catch (Exception e) {
            log.warn("存量供应商迁移失败（首次启动库未就绪时可忽略，会在下次启动重试）: {}", e.getMessage());
        }
    }

    /**
     * 2026-12-21 存量单模型供应商迁移为「供应商 + 模型 + 用途」：
     * 每行 user_provider 原样保留为供应商账号，补一条 user_provider_model；
     * 原 enabled=1 的行按 kind 写入 user_provider_role（llm/chat/asr），旧 chat 卡归一为 llm 能力模型 + chat 用途。
     * 幂等：已有模型行的供应商跳过补模型；角色写入用 upsert 覆盖。
     */
    private void migrateProvidersToMultiModel() {
        try {
            List<Map<String, Object>> rows = jdbc.queryForList(
                    "SELECT id, user_id, kind, preset, model, enabled FROM user_provider ORDER BY id");
            int migrated = 0;
            for (Map<String, Object> r : rows) {
                long pid = ((Number) r.get("id")).longValue();
                long uid = ((Number) r.get("user_id")).longValue();
                String kind = str(r.get("kind"));
                String preset = str(r.get("preset"));
                String model = str(r.get("model"));
                int enabled = r.get("enabled") == null ? 0 : ((Number) r.get("enabled")).intValue();
                String modelKind = "asr".equals(kind) ? "asr" : "llm";
                Integer existing = jdbc.queryForObject(
                        "SELECT COUNT(*) FROM user_provider_model WHERE provider_id = ?", Integer.class, pid);
                Long modelId;
                if (existing == null || existing == 0) {
                    String m = model;
                    if (notBlank(preset) && "local".equalsIgnoreCase(preset)) m = "FunASR";
                    else if (notBlank(preset) && "volcano".equalsIgnoreCase(preset) && !notBlank(m)) m = "豆包语音识别";
                    jdbc.update("INSERT INTO user_provider_model (user_id, provider_id, kind, model, sort_order, created_at) "
                                    + "VALUES (?, ?, ?, ?, 0, NOW())",
                            uid, pid, modelKind, notBlank(m) ? m.trim() : null);
                    modelId = jdbc.queryForObject("SELECT LAST_INSERT_ID()", Long.class);
                    migrated++;
                } else {
                    List<Long> ids = jdbc.query(
                            "SELECT id FROM user_provider_model WHERE provider_id = ? ORDER BY sort_order, id LIMIT 1",
                            (rs, i) -> rs.getLong(1), pid);
                    modelId = ids.isEmpty() ? null : ids.get(0);
                }
                if ("chat".equals(kind)) {
                    jdbc.update("UPDATE user_provider SET kind = 'llm' WHERE id = ?", pid);
                }
                if (enabled == 1 && modelId != null) {
                    String role = "chat".equals(kind) ? "chat" : ("asr".equals(kind) ? "asr" : "llm");
                    upsertProviderRole(uid, role, modelId);
                }
            }
            if (migrated > 0) {
                log.info("存量供应商已迁移为多模型结构: {} 个模型", migrated);
            }
        } catch (Exception e) {
            log.warn("供应商多模型迁移失败（下次启动重试）: {}", e.getMessage());
        }
    }

    private void upsertProviderRole(long userId, String role, Long modelId) {
        List<Long> ids = jdbc.query(
                "SELECT id FROM user_provider_role WHERE user_id = ? AND role = ?",
                (rs, i) -> rs.getLong(1), userId, role);
        if (ids.isEmpty()) {
            jdbc.update("INSERT INTO user_provider_role (user_id, role, model_id, updated_at) VALUES (?, ?, ?, NOW())",
                    userId, role, modelId);
        } else {
            jdbc.update("UPDATE user_provider_role SET model_id = ?, updated_at = NOW() WHERE id = ?",
                    modelId, ids.get(0));
        }
    }

    private static String legacyLlmName(String preset) {
        return switch (preset) {
            case "deepseek" -> "DeepSeek";
            case "qwen" -> "通义千问";
            case "zhipu" -> "智谱 GLM";
            case "kimi" -> "Kimi";
            case "siliconflow" -> "硅基流动";
            case "openai" -> "OpenAI";
            case "ollama" -> "Ollama（本地）";
            case "ark" -> "火山方舟";
            default -> "自定义供应商";
        };
    }

    private int providerCount(long userId, String kind) {
        Integer n = jdbc.queryForObject(
                "SELECT COUNT(*) FROM user_provider WHERE user_id = ? AND kind = ?", Integer.class, userId, kind);
        return n == null ? 0 : n;
    }

    private void insertProvider(long userId, String kind, String preset, String name, String baseUrl,
                                String model, byte[] apiKeyEnc, String extra, int enabled) {
        jdbc.update("INSERT INTO user_provider (user_id, kind, name, preset, base_url, model, api_key_enc, extra, enabled) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)",
                userId, kind, name, preset, notBlank(baseUrl) ? baseUrl.trim() : null,
                notBlank(model) ? model.trim() : null, apiKeyEnc, notBlank(extra) ? extra.trim() : null, enabled);
    }

    private static String str(Object o) {
        return o == null ? null : o.toString();
    }

    private static byte[] bytes(Object o) {
        return o instanceof byte[] b ? b : null;
    }

    private static boolean notBlank(String s) {
        return s != null && !s.isBlank();
    }

    private void createTableIfMissing(String table, String ddl) {
        try {
            List<Object> found = jdbc.query(
                    "SELECT 1 FROM information_schema.TABLES WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = ?",
                    (rs, i) -> 1, table);
            if (found.isEmpty()) {
                jdbc.execute(ddl);
                log.info("已创建表: {}", table);
            }
        } catch (Exception e) {
            log.warn("表检查/创建失败（首次启动库未就绪时可忽略，会在下次启动重试）: {} -> {}", table, e.getMessage());
        }
    }

    /** 列存在且类型为期望前缀（如 int）时改为目标定义（幂等：非该类型说明已升级，跳过） */
    private void modifyColumnIfType(String table, String column, String fromType, String ddl) {
        try {
            List<String> found = jdbc.query(
                    "SELECT DATA_TYPE FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = ? AND COLUMN_NAME = ?",
                    (rs, i) -> rs.getString(1), table, column);
            if (!found.isEmpty() && fromType.equalsIgnoreCase(String.valueOf(found.get(0)))) {
                jdbc.execute(ddl);
                log.info("已升级列类型: {}.{} -> {}", table, column, ddl.contains("DECIMAL") ? "DECIMAL(4,1)" : fromType);
            }
        } catch (Exception e) {
            log.warn("列类型升级失败（首次启动库未就绪时可忽略，会在下次启动重试）: {} -> {}", table, e.getMessage());
        }
    }

    /**
     * 存量任务模板 id 迁移（幂等）：-2（原内容总结）/ -3（原精简速览）→ NULL（标准总结）。
     * 幂等性：迁移后没有行再命中条件，重复启动不会产生额外影响。
     */
    private void migrateOldTemplateRefs() {
        try {
            int n = jdbc.update("UPDATE video_task SET template_id = NULL WHERE template_id IN (-2, -3)");
            if (n > 0) {
                log.info("已将 {} 个引用已下线模板（-2 内容总结 / -3 精简速览）的任务迁到标准总结", n);
            }
        } catch (Exception e) {
            log.warn("旧模板引用迁移失败（可忽略，下次启动重试）: {}", e.getMessage());
        }
    }

    private void addColumnIfMissing(String table, String column, String ddl) {
        try {
            List<Object> found = jdbc.query(
                    "SELECT 1 FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = ? AND COLUMN_NAME = ?",
                    (rs, i) -> 1, table, column);
            if (found.isEmpty()) {
                jdbc.execute(ddl);
                log.info("已补齐列: {}.{}", table, column);
            }
        } catch (Exception e) {
            log.warn("列检查/补齐失败（首次启动库未就绪时可忽略，会在下次启动重试）: {} -> {}", table, e.getMessage());
        }
    }
}
