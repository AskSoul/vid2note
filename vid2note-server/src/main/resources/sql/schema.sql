-- Vid2Note 数据库结构（MySQL 8.0, utf8mb4）
-- docker-compose 部署时该文件会被挂载到 /docker-entrypoint-initdb.d/ 自动执行
-- 手动部署：mysql -u root -p < schema.sql
-- 2026-12-16：从迁移完成的库导出全量结构（25 张表），新库首次启动不再依赖增量迁移补齐

CREATE DATABASE IF NOT EXISTS vid2note DEFAULT CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;
USE vid2note;

CREATE TABLE IF NOT EXISTS `ai_conversation` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `user_id` bigint NOT NULL,
  `page_key` varchar(128) NOT NULL COMMENT '会话作用域（note:<taskId> / 页面名）',
  `title` varchar(128) DEFAULT NULL COMMENT '会话标题（首条用户消息截断）',
  `cleared_seq` bigint DEFAULT NULL COMMENT '#83 清空墓碑：清空前的最大消息 id（跨设备刷新不复活旧消息）',
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `updated_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_conv_user_page` (`user_id`,`page_key`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='AI 助手会话存档（L1）';
CREATE TABLE IF NOT EXISTS `ai_memory` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `user_id` bigint NOT NULL,
  `scope` varchar(64) NOT NULL COMMENT '作用域：global / task:<id> / page:<key> / topic:<tag>',
  `title` varchar(64) NOT NULL COMMENT '记忆标题（≤64 字）',
  `content` varchar(500) NOT NULL COMMENT '记忆内容（≤500 字）',
  `tags` varchar(128) DEFAULT NULL COMMENT '标签（逗号分隔，检索加权）',
  `source` varchar(16) NOT NULL DEFAULT 'explicit' COMMENT 'explicit=对话中显式写入 manual=面板手填 auto=自动沉淀',
  `hit_count` int NOT NULL DEFAULT '0' COMMENT '注入命中次数',
  `last_used_at` datetime DEFAULT NULL COMMENT '最近命中时间（LRU 淘汰依据）',
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `updated_at` datetime DEFAULT NULL,
  `deleted_at` datetime DEFAULT NULL COMMENT '软删除时间（NULL=有效）',
  PRIMARY KEY (`id`),
  KEY `idx_mem_user_scope` (`user_id`,`scope`,`deleted_at`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='AI 助手长期记忆（L2）';
CREATE TABLE IF NOT EXISTS `ai_message` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `conversation_id` bigint NOT NULL,
  `user_id` bigint NOT NULL,
  `role` varchar(16) NOT NULL COMMENT 'user / assistant',
  `client_msg_id` varchar(64) DEFAULT NULL COMMENT '客户端幂等键（跨设备合并/重试去重）',
  `content` mediumtext COMMENT '正文（用户消息原文 / 助手回复全文）',
  `reasoning` mediumtext COMMENT '思考过程（思考型模型）',
  `image_urls` text COMMENT '图片 URL JSON 数组（存文件服务 URL，不存 base64）',
  `attach_names` varchar(512) DEFAULT NULL COMMENT '附件文件名（逗号分隔，回放展示用）',
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_msg_conv_client` (`conversation_id`,`client_msg_id`),
  KEY `idx_msg_conv` (`conversation_id`,`id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='AI 助手消息（L1）';
CREATE TABLE IF NOT EXISTS `creator_subscription` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `user_id` bigint NOT NULL COMMENT '关注归属用户（按用户各自关注）',
  `platform` varchar(20) NOT NULL COMMENT 'bilibili / youtube',
  `creator_uid` varchar(255) NOT NULL COMMENT '平台创作者ID（B站uid / YouTube channelId或@handle）',
  `creator_name` varchar(255) DEFAULT NULL,
  `avatar` varchar(1024) DEFAULT NULL,
  `source_url` varchar(1024) DEFAULT NULL COMMENT '创作者主页链接',
  `enabled` tinyint NOT NULL DEFAULT '1' COMMENT '0=停用（进页不检查）',
  `last_checked_at` datetime DEFAULT NULL,
  `last_result` varchar(512) DEFAULT NULL COMMENT 'ok:.../error:...',
  `backoff_until` datetime DEFAULT NULL COMMENT '失败退避截止',
  `baseline_done` tinyint NOT NULL DEFAULT '0' COMMENT '1=首次基线已建（存量不灌收件箱）',
  `sort_order` int DEFAULT NULL COMMENT '频道列表排序（升序；NULL=按创建时间）',
  `pinned` tinyint NOT NULL DEFAULT '0' COMMENT '1=置顶（置顶项整体排前，且内部可按 sort_order 再排）',
  `last_pruned_at` datetime DEFAULT NULL COMMENT '最近一次平台侧失效清理时间（6 小时节流；NULL=从未清理）',
  `last_pruned_id` bigint DEFAULT NULL COMMENT '平台侧失效探测游标（上轮最大 subscription_video.id；0/NULL=从头）',
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_sub_user_creator` (`user_id`,`platform`,`creator_uid`),
  KEY `idx_sub_user` (`user_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='创作者关注（#47）';
CREATE TABLE IF NOT EXISTS `learn_ab_history` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `user_id` bigint NOT NULL,
  `task_id` bigint NOT NULL,
  `t_start` double NOT NULL COMMENT 'A ç‚¹ï¼ˆç§’ï¼‰',
  `t_end` double NOT NULL COMMENT 'B ç‚¹ï¼ˆç§’ï¼‰',
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  KEY `idx_ab_user_task` (`user_id`,`task_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='AB å¤è¯»åŽ†å²';
CREATE TABLE IF NOT EXISTS `learn_dict` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `user_id` bigint NOT NULL,
  `name` varchar(64) NOT NULL COMMENT 'è¯å…¸åï¼ˆç”Ÿè¯æœ¬/æŸ¥è¯çª—æ˜¾ç¤ºé‡Šä¹‰æ¥æºï¼‰',
  `kind` varchar(16) NOT NULL COMMENT 'builtin=å†…ç½® ECDICT custom=ç”¨æˆ·ä¸Šä¼ ',
  `db_path` varchar(512) NOT NULL COMMENT 'SQLite ç´¢å¼•æ–‡ä»¶è·¯å¾„',
  `csv_path` varchar(512) DEFAULT NULL COMMENT 'è‡ªå®šä¹‰è¯å…¸æº CSVï¼ˆbuiltin ä¸ºç©ºï¼‰',
  `word_count` int NOT NULL DEFAULT '0',
  `enabled` tinyint NOT NULL DEFAULT '1' COMMENT '1=å¯ç”¨ï¼ˆå‚ä¸ŽæŸ¥è¯ï¼‰',
  `sort_order` int NOT NULL DEFAULT '0' COMMENT 'è¶Šå°è¶Šå…ˆæŸ¥ï¼Œå¯ç”¨ä¸­æœ€å°è€…ä¸ºé»˜è®¤è¯å…¸',
  `status` varchar(16) NOT NULL DEFAULT 'ready' COMMENT 'building/ready/error',
  `error_msg` varchar(255) DEFAULT NULL,
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_dict_name` (`user_id`,`name`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='è¯å…¸åº“';
CREATE TABLE IF NOT EXISTS `learn_sent_fav` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `user_id` bigint NOT NULL,
  `task_id` bigint NOT NULL,
  `sent_idx` int NOT NULL COMMENT 'å¥å­ä¸‹æ ‡ï¼ˆåˆ†å¥åŽå¥å­é¦–æ¡ cue ä¸‹æ ‡ï¼‰',
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_fav` (`user_id`,`task_id`,`sent_idx`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='å­—å¹•å¥æ”¶è—';
CREATE TABLE IF NOT EXISTS `learn_sent_note` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `user_id` bigint NOT NULL,
  `task_id` bigint NOT NULL,
  `sent_idx` int NOT NULL COMMENT 'å¥å­ä¸‹æ ‡ï¼ˆåˆ†å¥åŽå¥å­é¦–æ¡ cue ä¸‹æ ‡ï¼‰',
  `content` mediumtext NOT NULL COMMENT 'ç¬”è®°å†…å®¹ï¼ˆå¤šè¡Œæ–‡æœ¬ï¼‰',
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `updated_at` datetime DEFAULT NULL,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_sent_note` (`user_id`,`task_id`,`sent_idx`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='å­—å¹•å¥ç¬”è®°';
CREATE TABLE IF NOT EXISTS `learn_word` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `user_id` bigint NOT NULL,
  `book_id` bigint DEFAULT NULL COMMENT '所属生词本 learn_wordbook.id',
  `word` varchar(64) NOT NULL COMMENT 'æ”¶è—çš„è¯å¤´ï¼ˆåŽŸæ ·å±•ç¤ºï¼‰',
  `lemma` varchar(64) DEFAULT NULL COMMENT 'è¿˜åŽŸåŽŸå½¢',
  `uk` varchar(64) DEFAULT NULL COMMENT 'è‹±å¼éŸ³æ ‡',
  `us` varchar(64) DEFAULT NULL COMMENT 'ç¾Žå¼éŸ³æ ‡',
  `definition` text COMMENT 'é‡Šä¹‰å¿«ç…§ï¼ˆæŸ¥è¯å½“æ—¶ï¼‰',
  `source` varchar(128) DEFAULT NULL COMMENT 'é‡Šä¹‰æ¥æºï¼šè¯å…¸åæˆ–å¤§æ¨¡åž‹æ¨¡åž‹å',
  `from_task_id` bigint DEFAULT NULL COMMENT 'æ¥æºè§†é¢‘ä»»åŠ¡ï¼ˆå¯ç©ºï¼‰',
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_wordbook` (`user_id`,`book_id`,`word`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='é»˜è®¤ç”Ÿè¯æœ¬';
CREATE TABLE IF NOT EXISTS `learn_wordbook` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `user_id` bigint NOT NULL,
  `name` varchar(64) NOT NULL COMMENT '生词本名称',
  `selected` tinyint NOT NULL DEFAULT '0' COMMENT '1=当前收词本（查词收藏的生词进这本）',
  `board_order` int NOT NULL DEFAULT '0' COMMENT '封面排序（拖拽调整，越小越靠前）',
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  KEY `idx_wb_user` (`user_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='生词本';
CREATE TABLE IF NOT EXISTS `platform_cookie_meta` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `user_id` bigint NOT NULL,
  `platform` varchar(32) NOT NULL COMMENT '平台标识（bilibili/douyin/youtube/twitter/instagram/facebook）',
  `expires_at` datetime DEFAULT NULL COMMENT '有效期至（用户填写，天起始）',
  `expire_note` varchar(255) DEFAULT NULL COMMENT '过期提示（用户备注）',
  `saved_at` datetime DEFAULT NULL COMMENT '最近保存时间（粘贴导入/扫码成功刷新）',
  `checked_at` datetime DEFAULT NULL COMMENT '最近自检时间',
  `check_ok` tinyint DEFAULT NULL COMMENT '自检结果：1=正常 0=失效/异常 NULL=未检查',
  `check_msg` varchar(255) DEFAULT NULL COMMENT '自检结果描述',
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_pcm_user_platform` (`user_id`,`platform`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='平台Cookie卡片元数据';
CREATE TABLE IF NOT EXISTS `redeem_code` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `code` varchar(32) NOT NULL COMMENT 'å…‘æ¢ç ',
  `days` int NOT NULL COMMENT 'å…‘æ¢å¤©æ•°',
  `status` tinyint NOT NULL DEFAULT '0' COMMENT '0æœªç”¨ 1å·²ç”¨ 2ä½œåºŸ',
  `used_by` bigint DEFAULT NULL COMMENT 'ä½¿ç”¨ç”¨æˆ· user.id',
  `used_at` datetime DEFAULT NULL,
  `created_by` bigint DEFAULT NULL COMMENT 'ç”Ÿæˆäºº user.id',
  `note` varchar(128) DEFAULT NULL COMMENT 'æ‰¹æ¬¡å¤‡æ³¨',
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_redeem_code` (`code`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='å…‘æ¢ç ';
CREATE TABLE IF NOT EXISTS `subscription_video` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `subscription_id` bigint NOT NULL,
  `video_id` varchar(128) NOT NULL COMMENT '平台视频ID（B站BV号 / YouTube videoId）',
  `video_url` varchar(1024) DEFAULT NULL,
  `title` varchar(512) DEFAULT NULL,
  `duration` decimal(10,2) DEFAULT NULL,
  `cover` varchar(1024) DEFAULT NULL,
  `published_at` datetime DEFAULT NULL,
  `state` varchar(16) NOT NULL DEFAULT 'new' COMMENT 'new/queued/skipped',
  `task_id` bigint DEFAULT NULL COMMENT '点生成后创建的任务id',
  `title_verified` tinyint NOT NULL DEFAULT '0' COMMENT '标题是否已按视频页原始标题校正（#86；仅 YouTube 用）',
  `title_tried_at` datetime DEFAULT NULL COMMENT '最近一次校正标题的尝试时间（#86；NULL=从未尝试）',
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `updated_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_sub_video` (`subscription_id`,`video_id`),
  KEY `idx_sv_state` (`state`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='订阅收件箱（#47）';
CREATE TABLE IF NOT EXISTS `summary_template` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `user_id` bigint NOT NULL,
  `name` varchar(32) NOT NULL COMMENT '模板名',
  `content` text NOT NULL COMMENT '结构要求文本（拼入总结系统提示词）',
  `sort_order` int NOT NULL DEFAULT '0' COMMENT '模板显示顺序（拖拽调整，越小越靠前；并列时按 id）',
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  KEY `idx_tpl_user` (`user_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='自定义总结模板';
CREATE TABLE IF NOT EXISTS `task_artifact` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `task_id` bigint NOT NULL,
  `type` varchar(20) NOT NULL COMMENT 'source/audio/srt/cues/summary/map',
  `path` varchar(512) NOT NULL,
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_task_type` (`task_id`,`type`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='ä»»åŠ¡äº§ç‰©';
CREATE TABLE IF NOT EXISTS `task_artifact_history` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `task_id` bigint NOT NULL,
  `type` varchar(20) NOT NULL COMMENT 'cues/summary/map/vocab',
  `path` varchar(512) NOT NULL COMMENT 'å¿«ç…§æ–‡ä»¶è·¯å¾„ï¼ˆä»»åŠ¡ç›®å½• history/ ä¸‹ï¼‰',
  `size` bigint DEFAULT NULL COMMENT 'å¿«ç…§å­—èŠ‚æ•°',
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT 'åŽŸäº§ç‰©ç”Ÿæˆæ—¶é—´',
  PRIMARY KEY (`id`),
  KEY `idx_hist_task` (`task_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='ä»»åŠ¡äº§ç‰©åŽ†å²ç‰ˆæœ¬';
CREATE TABLE IF NOT EXISTS `task_category` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `user_id` bigint NOT NULL,
  `name` varchar(32) NOT NULL COMMENT 'è‡ªå®šä¹‰åˆ†ç±»å',
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  KEY `idx_cat_user` (`user_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='ä»»åŠ¡è‡ªå®šä¹‰åˆ†ç±»';
CREATE TABLE IF NOT EXISTS `task_group` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `user_id` bigint NOT NULL,
  `scope` varchar(16) NOT NULL DEFAULT 'workbench' COMMENT '所属页面分组树：workbench=工作台（默认/存量） notes=笔记页（2026-12-06 隔离）',
  `name` varchar(32) NOT NULL COMMENT 'åˆ†ç»„å',
  `parent_id` bigint DEFAULT NULL COMMENT '父分组 id（null=顶级分组，工作台直接显示）',
  `board_order` int DEFAULT NULL COMMENT 'å·¥ä½œå°æ··æŽ’é¡ºåº',
  `notes_board_order` int DEFAULT NULL COMMENT '笔记页层内顺序（独立于工作台 board_order）',
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  KEY `idx_group_user` (`user_id`),
  KEY `idx_group_user_scope` (`user_id`,`scope`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='ç¬”è®°åˆ†ç»„';
CREATE TABLE IF NOT EXISTS `user` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `email` varchar(128) DEFAULT NULL COMMENT 'é‚®ç®±ï¼ˆå¯é€‰ç»‘å®šï¼Œä»…ç”¨äºŽè‡ªåŠ©æ‰¾å›žå¯†ç ï¼‰',
  `account_id` varchar(32) DEFAULT NULL COMMENT 'è´¦å· IDï¼ˆç™»å½•åï¼ŒåŽå°æ‰¹é‡ç”Ÿæˆï¼›å­˜é‡=u{id}ï¼‰',
  `password_hash` varchar(128) NOT NULL COMMENT 'Argon2id å“ˆå¸Œ',
  `nickname` varchar(64) DEFAULT NULL,
  `status` tinyint NOT NULL DEFAULT '1' COMMENT '1æ­£å¸¸ 0ç¦ç”¨',
  `role` varchar(20) NOT NULL DEFAULT 'USER' COMMENT 'USER/ADMIN=å‘˜å·¥ï¼ˆå…¨åŠŸèƒ½ï¼‰ BUYER=ä¹°å®¶ TOOL=é¢„ç•™',
  `expires_at` datetime DEFAULT NULL COMMENT 'ä¼šå‘˜åˆ°æœŸæ—¶é—´ï¼ˆNULL=ä¸é™æ—¶ï¼Œå‘˜å·¥è´¦å·å³ NULLï¼‰',
  `tier` varchar(20) DEFAULT NULL COMMENT 'æ¡£ä½é¢„ç•™ï¼ˆæœŸæ•°é˜¶æ¢¯ï¼Œæœ¬æœŸä¸å®žçŽ°ï¼‰',
  `must_change_password` tinyint NOT NULL DEFAULT '0' COMMENT '1=ä¸‹æ¬¡ç™»å½•é¡»å¼ºåˆ¶æ”¹å¯†ï¼ˆåŽå°åˆ›å»ºè´¦å·/é‡ç½®å¯†ç åŽç½®ä½ï¼‰',
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `updated_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_email` (`email`),
  UNIQUE KEY `uk_account_id` (`account_id`)
) ENGINE=InnoDB AUTO_INCREMENT=2 DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='ç”¨æˆ·';
CREATE TABLE IF NOT EXISTS `user_bind` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `user_id` bigint NOT NULL,
  `provider` varchar(20) NOT NULL COMMENT 'qq/wechat/google',
  `openid` varchar(128) NOT NULL,
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_provider_openid` (`provider`,`openid`),
  KEY `idx_user` (`user_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='ç¬¬ä¸‰æ–¹è´¦å·ç»‘å®š';
CREATE TABLE IF NOT EXISTS `user_provider` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `user_id` bigint NOT NULL,
  `scope` varchar(16) NOT NULL DEFAULT 'user' COMMENT '作用域：user=用户自配 platform=平台卡（user_id=0，买家回退）',
  `kind` varchar(8) NOT NULL COMMENT 'llm=大模型 asr=语音识别',
  `name` varchar(32) NOT NULL COMMENT '供应商显示名',
  `preset` varchar(32) DEFAULT NULL COMMENT '前端预设 key（custom=自定义）',
  `base_url` varchar(255) DEFAULT NULL COMMENT 'Base URL / 服务端点',
  `model` varchar(128) DEFAULT NULL COMMENT '模型名',
  `api_key_enc` blob COMMENT 'AES-256-GCM 密文（API Key）',
  `extra` varchar(64) DEFAULT NULL COMMENT '扩展配置（火山 ASR AppID 等非密字段）',
  `enabled` tinyint NOT NULL DEFAULT '0' COMMENT '1=当前使用（同用户同 kind 唯一）',
  `sort_order` int NOT NULL DEFAULT '0' COMMENT '卡片显示顺序（拖拽调整，越小越靠前；并列时按 id）',
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `updated_at` datetime DEFAULT NULL,
  PRIMARY KEY (`id`),
  KEY `idx_prov_user` (`user_id`,`kind`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='大模型/语音识别供应商';
CREATE TABLE IF NOT EXISTS `user_setting` (
  `user_id` bigint NOT NULL,
  `llm_provider` varchar(32) DEFAULT NULL COMMENT 'deepseek/qwen/zhipu/kimi/siliconflow/openai/ollama/custom',
  `llm_base_url` varchar(256) DEFAULT NULL,
  `llm_model` varchar(64) DEFAULT NULL,
  `llm_api_key_enc` varbinary(512) DEFAULT NULL COMMENT 'AES-256-GCM å¯†æ–‡',
  `llm_no_thinking` tinyint NOT NULL DEFAULT '0' COMMENT '1=调用 LLM 时禁用深度思考（火山 doubao-seed 系列提效）',
  `asr_engine` varchar(16) DEFAULT NULL COMMENT '语音识别引擎：NULL/local=内置 FunASR，cloud=云端 API',
  `asr_base_url` varchar(255) DEFAULT NULL COMMENT '云端 ASR Base URL（OpenAI 兼容）',
  `asr_api_key_enc` blob COMMENT 'AES-256-GCM 密文（云端 ASR API Key）',
  `asr_model` varchar(64) DEFAULT NULL COMMENT '云端 ASR 模型名（如 whisper-large-v3）',
  `bilibili_cookie_enc` blob COMMENT 'AES-256-GCM å¯†æ–‡ï¼ˆNetscape cookies.txt æˆ– Cookie å¤´ï¼‰',
  `douyin_cookie_enc` blob COMMENT 'AES-256-GCM å¯†æ–‡ï¼ˆæŠ–éŸ³å¹³å° Cookieï¼Œéœ€çœŸå®žæµè§ˆå™¨å¯¼å‡ºï¼‰',
  `youtube_cookie_enc` blob COMMENT 'AES-256-GCM 密文（YouTube Cookie，过风控需登录态）',
  `twitter_cookie_enc` blob COMMENT 'AES-256-GCM 密文（Twitter/X Cookie，取流需登录态）',
  `instagram_cookie_enc` blob COMMENT 'AES-256-GCM 密文（Instagram Cookie，取流需登录态）',
  `facebook_cookie_enc` blob COMMENT 'AES-256-GCM 密文（Facebook Cookie，取流需登录态）',
  `baidu_pan_cookie_enc` blob COMMENT 'AES-256-GCM 密文（百度网盘 Cookie，扫码/粘贴登录）',
  `no_summary` tinyint NOT NULL DEFAULT '0' COMMENT '1=ä»…è½¬å†™ä¸ç”Ÿæˆæ€»ç»“',
  `regen_old_hint_off` tinyint NOT NULL DEFAULT '0' COMMENT '1=æ’­æ”¾å™¨ä¸æ˜¾ç¤ºã€Œé‡æ–°ç”ŸæˆæœŸé—´æ—§å†…å®¹ã€æç¤ºæ¡ï¼ˆæ—§å†…å®¹ä»å›žæ˜¾ï¼‰',
  `bilingual_sub_auto` tinyint NOT NULL DEFAULT '0' COMMENT '1=任务完成后自动预生成另一语言的字幕译文（双语字幕秒开）',
  `summary_ts_mode` varchar(16) DEFAULT NULL COMMENT '总结定位时间戳格式：NULL/point=单点 [12:34]，range=时间段 [12:34-13:20]',
  `regen_clear_learn` tinyint DEFAULT NULL COMMENT '重新生成文稿时清空该视频的句子收藏与笔记：NULL/1=清空（默认），0=保留',
  `regen_clear_prompt` tinyint DEFAULT NULL COMMENT '清空收藏/笔记前弹确认提示：NULL/1=提示（默认），0=不提示',
  `local_media_roots` varchar(2000) DEFAULT NULL COMMENT '本地媒体库根目录（换行分隔 Windows 路径，NULL=D:\\Videos）',
  `sub_bilingual_link` tinyint NOT NULL DEFAULT '1' COMMENT '双语字幕关联：1=视频画面字幕与文稿/全屏板块双语开关联动（默认），0=分开',
  `speaker_diarization` tinyint NOT NULL DEFAULT '0' COMMENT '转写说话人分离：1=豆包转写启用说话人聚类（默认0）',
  `chunk_annotation` tinyint NOT NULL DEFAULT '1' COMMENT '词块标注生成：1=流水线自动标注（默认）0=不标注',
  `punct_prefer_asr` tinyint NOT NULL DEFAULT '0' COMMENT '文稿标点优先：1=平台字幕无标点时改走语音识别（默认0）',
  `summary_default_tpl` mediumtext COMMENT '默认模板结构文案覆盖（NULL=内置文案）',
  `summary_flexible_tpl` mediumtext COMMENT '灵活总结结构文案覆盖（NULL=内置文案）',
  `summary_content_tpl` mediumtext COMMENT '内容总结模板结构文案覆盖（NULL=内置文案）',
  `ai_persona` text COMMENT 'AI 助手人设（≤2000 字；NULL=默认口径，只作用于 AI 助手对话）',
  `follow_backfill` int DEFAULT NULL COMMENT '关注回填条数（#47，NULL/0=默认 10；用户可在设置→常规调整）',
  `dict_provider` varchar(16) DEFAULT NULL COMMENT 'æŸ¥è¯æ¥æºï¼šNULL/llm=å¤§æ¨¡åž‹ youdao=æœ‰é“æ™ºäº‘ baidu=ç™¾åº¦ç¿»è¯‘',
  `dict_youdao_key` varchar(64) DEFAULT NULL COMMENT 'æœ‰é“æ™ºäº‘åº”ç”¨ IDï¼ˆappKeyï¼‰',
  `dict_youdao_secret_enc` blob COMMENT 'AES-256-GCM å¯†æ–‡ï¼ˆæœ‰é“æ™ºäº‘åº”ç”¨å¯†é’¥ï¼‰',
  `dict_baidu_appid` varchar(64) DEFAULT NULL COMMENT 'ç™¾åº¦ç¿»è¯‘å¼€æ”¾å¹³å° APP ID',
  `dict_baidu_secret_enc` blob COMMENT 'AES-256-GCM å¯†æ–‡ï¼ˆç™¾åº¦ç¿»è¯‘å¯†é’¥ï¼‰',
  `learn_native_lang` varchar(16) DEFAULT NULL COMMENT 'å­¦ä¹ æ¨¡å¼æ¯è¯­ï¼šzh/en/ja/koï¼ˆNULL=zh ä¸­æ–‡ï¼‰',
  `learn_repeat_count` int DEFAULT NULL COMMENT 'å•å¥å¤è¯»éæ•°ï¼ˆNULL/0=æ‰‹åŠ¨åœæ­¢ï¼Œ1-9=å¤è¯»NéåŽè‡ªåŠ¨ä¸‹ä¸€å¥ï¼‰',
  `learn_repeat_pause_sec` decimal(4,1) DEFAULT NULL COMMENT 'å•å¥å¤è¯»å®ŒåŽçš„åœé¡¿ç§’æ•°ï¼ˆNULL/0=æ— åœé¡¿ï¼Œ0.5 æ­¥è¿›ï¼Œä¸Šé™ 30ï¼‰',
  `learn_pause_hidden` tinyint NOT NULL DEFAULT '0' COMMENT '1=æ’­æ”¾å™¨åˆ‡åˆ°åŽå°è‡ªåŠ¨æš‚åœï¼ˆå­¦ä¹ æ¨¡å¼ï¼‰',
  `learn_pron_voice` varchar(8) DEFAULT NULL COMMENT 'æŸ¥è¯è‡ªåŠ¨å‘éŸ³ï¼šNULL/us=ç¾ŽéŸ³ uk=è‹±éŸ³ off=å…³é—­',
  `learn_list_dual_sub` tinyint NOT NULL DEFAULT '0' COMMENT '1=双语字幕开启时文稿字幕/全屏字幕板块同步显示副字幕行（默认关闭）',
  `learn_chunk_hints` tinyint DEFAULT NULL COMMENT '词块级高亮：NULL/1=显示短语 chunk 分色（默认开），0=隐藏',
  `learn_sent_ipa` tinyint DEFAULT NULL COMMENT '整句 IPA：1=句卡下方显示音标行，NULL/0=不显示（默认关）',
  `learn_vocab_auto_pron` tinyint DEFAULT NULL COMMENT '词汇表展开自动发音：1=展开词条时读一次（口音跟随 learn_pron_voice，off 按美音兜底），NULL/0=不自动读（默认关）',
  `quote_config` text COMMENT 'æ‰¹é‡æŠ¥ä»·é…ç½® JSONï¼ˆ2026-11-09ï¼‰ï¼šenabled/mode/minutePrice/tiers/overHourPrice/discountsï¼ŒNULL=æœªé…ç½®ï¼ˆé»˜è®¤å…³é—­ï¼‰',
  `updated_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (`user_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='ç”¨æˆ·è®¾ç½®';
CREATE TABLE IF NOT EXISTS `user_ui_pref` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `user_id` bigint NOT NULL,
  `pref_key` varchar(64) NOT NULL COMMENT '偏好键（与前端 localStorage key 同名）',
  `pref_value` varchar(255) DEFAULT NULL COMMENT '偏好值（布尔用 1/0）',
  `updated_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_pref_user_key` (`user_id`,`pref_key`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='用户界面偏好（账号级同步）';
CREATE TABLE IF NOT EXISTS `video_task` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `user_id` bigint NOT NULL,
  `task_type` tinyint NOT NULL DEFAULT '1' COMMENT '1é“¾æŽ¥ 2ä¸Šä¼ ',
  `platform` varchar(20) DEFAULT NULL COMMENT 'bilibili/douyin/xhs/local',
  `source_url` varchar(1024) DEFAULT NULL,
  `title` varchar(512) DEFAULT NULL,
  `cover_url` varchar(1024) DEFAULT NULL,
  `duration` decimal(10,2) DEFAULT NULL COMMENT 'ç§’',
  `status` varchar(20) NOT NULL DEFAULT 'PENDING' COMMENT 'PENDING/DOWNLOADING/TRANSCRIBING/SUMMARIZING/MINDMAPPING/DONE/FAILED/DELETED',
  `progress` tinyint NOT NULL DEFAULT '0',
  `step_detail` varchar(256) DEFAULT NULL,
  `error_code` varchar(64) DEFAULT NULL,
  `error_msg` varchar(512) DEFAULT NULL,
  `retry_count` tinyint NOT NULL DEFAULT '0',
  `file_dir` varchar(512) DEFAULT NULL,
  `archived` tinyint NOT NULL DEFAULT '0' COMMENT '1=å·²å½’æ¡£ï¼ˆåˆ—è¡¨é»˜è®¤éšè—ï¼‰',
  `category_id` bigint DEFAULT NULL COMMENT 'æ‰€å±žè‡ªå®šä¹‰åˆ†ç±» task_category.id',
  `group_id` bigint DEFAULT NULL COMMENT 'æ‰€å±žç¬”è®°åˆ†ç»„ task_group.id',
  `notes_group_id` bigint DEFAULT NULL COMMENT '笔记页分组 id（task_group.id 且 scope=notes；独立于工作台的 group_id）',
  `board_order` int DEFAULT NULL COMMENT 'å·¥ä½œå°å¡ç‰‡é¡ºåºï¼ˆæœªåˆ†ç»„=ä¸»é¡µæ··æŽ’åºï¼Œåˆ†ç»„=ç»„å†…åºï¼‰',
  `notes_board_order` int DEFAULT NULL COMMENT '笔记页层内顺序（独立于工作台 board_order；null=按创建时间排最前）',
  `template_id` bigint DEFAULT NULL COMMENT 'æ€»ç»“æ¨¡æ¿ï¼šnull=é»˜è®¤äº”æ®µæ¨¡æ¿ï¼Œ-1=å†…ç½®çµæ´»æ€»ç»“ï¼Œ>0=è‡ªå®šä¹‰æ¨¡æ¿',
  `content_scope` varchar(16) NOT NULL DEFAULT 'user' COMMENT 'å†…å®¹å½’å±žï¼šuser=ä¸ªäººä»»åŠ¡ platform=å¹³å°ç´ æåº“å†…å®¹',
  `issue_no` varchar(32) DEFAULT NULL COMMENT 'ç´ æåº“æœŸå·',
  `content_category` varchar(64) DEFAULT NULL COMMENT 'ç´ æåº“ä¸»é¢˜åˆ†ç±»',
  `preview_sentences` int DEFAULT NULL COMMENT 'å…è´¹è¯•çœ‹å¥æ•°ï¼ˆNULL/0=å¹³å°é»˜è®¤å‰ 3 å¥ï¼‰',
  `published` tinyint NOT NULL DEFAULT '0' COMMENT '1=å·²ä¸Šæž¶ç´ æåº“',
  `display_title` varchar(300) DEFAULT NULL COMMENT 'ç´ æåº“å±•ç¤ºåè¦†ç›–ï¼ˆNULL=ç”¨ titleï¼‰',
  `author_name` varchar(200) DEFAULT NULL COMMENT '作者/频道名（yt-dlp uploader/channel；NULL=未采集）',
  `author_id` varchar(200) DEFAULT NULL COMMENT '平台作者唯一 ID（channel_id/uploader_id；#47 关注去重也用它）',
  `published_at` datetime DEFAULT NULL COMMENT '视频发布时间（品牌时间戳，NULL=未采集/平台不提供）',
  `description` text COMMENT '视频简介（≤2000 字，超出截断）',
  `lang` varchar(8) DEFAULT NULL COMMENT '素材语言（难度定级检测，zh/en；NULL=未检测）',
  `lang_level` varchar(4) DEFAULT NULL COMMENT 'CEFR 难度等级 A1~C2（NULL=非英文/未评估/样本不足）',
  `level_metrics` text COMMENT '定级指标 JSON：wpm/avgSent/tokens/bands/level',
  `sub_lang` varchar(8) DEFAULT NULL COMMENT '字幕轨语言偏好：NULL/''=auto（zh>en），en=优先英文轨（无轨走语音转写），zh=中文轨',
  `license` varchar(120) DEFAULT NULL COMMENT '来源许可原文（yt-dlp license 字段；NULL=平台无此概念/未采集）',
  `commercial_ok` tinyint(1) DEFAULT NULL COMMENT '可商用：1=CC 署名许可（license 含 Creative Commons），0=有 license 但非 CC，NULL=未知/未采集',
  `ai_level` varchar(4) DEFAULT NULL COMMENT 'AI 精判综合难度 A1~C2（人工触发，null=未判）',
  `ai_level_metrics` text COMMENT 'AI 精判四维子分 JSON：vocab/syntax/discourse/schema/reason',
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `updated_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  KEY `idx_user` (`user_id`),
  KEY `idx_user_status` (`user_id`,`status`),
  KEY `idx_task_notes_group` (`notes_group_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='è§†é¢‘ä»»åŠ¡';
CREATE TABLE IF NOT EXISTS `watch_history` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `user_id` bigint NOT NULL,
  `task_id` bigint NOT NULL,
  `position_seconds` double DEFAULT NULL COMMENT 'è§‚çœ‹ä½ç½®ï¼ˆç§’ï¼‰',
  `duration_seconds` double DEFAULT NULL COMMENT 'ä»»åŠ¡æ€»æ—¶é•¿å¿«ç…§ï¼ˆç§’ï¼‰',
  `device` varchar(8) DEFAULT NULL COMMENT 'ä¸ŠæŠ¥ç«¯ï¼šæ‰‹æœº/æ¡Œé¢',
  `watched_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT 'æœ€è¿‘è§‚çœ‹æ—¶é—´',
  `play_count` int NOT NULL DEFAULT '0' COMMENT '累计播放次数（fresh 起播上报+1，2026-11-16）',
  `watched_seconds` double NOT NULL DEFAULT '0' COMMENT '累计净播放秒数（deltaSeconds 累加，单次封顶 30s，2026-11-16）',
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_watch` (`user_id`,`task_id`),
  KEY `idx_watch_user` (`user_id`,`watched_at`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='è§‚çœ‹åŽ†å²';
