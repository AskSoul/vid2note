-- Vid2Note 数据库结构（SQLite 3，便携版）
-- 与 MySQL 版 sql/schema.sql 保持同一套 25 张表；仅类型/默认值/索引写法本地化。
-- 时间列统一存本地时区 ISO 文本（yyyy-MM-ddTHH:mm:ss），与 Java LocalDateTime 绑定格式一致，
-- 这样跨字段的时间比较（订阅冷却等）与 MySQL 行为等价。
-- 所有语句幂等：便携版每次启动由 spring.sql.init 执行一次。

CREATE TABLE IF NOT EXISTS ai_conversation (
  id INTEGER PRIMARY KEY AUTOINCREMENT,
  user_id INTEGER NOT NULL,
  page_key TEXT NOT NULL,
  title TEXT,
  cleared_seq INTEGER,
  created_at DATETIME NOT NULL DEFAULT (strftime('%Y-%m-%dT%H:%M:%S','now','localtime')),
  updated_at DATETIME NOT NULL DEFAULT (strftime('%Y-%m-%dT%H:%M:%S','now','localtime'))
);
CREATE UNIQUE INDEX IF NOT EXISTS uk_conv_user_page ON ai_conversation (user_id, page_key);

CREATE TABLE IF NOT EXISTS ai_memory (
  id INTEGER PRIMARY KEY AUTOINCREMENT,
  user_id INTEGER NOT NULL,
  scope TEXT NOT NULL,
  title TEXT NOT NULL,
  content TEXT NOT NULL,
  tags TEXT,
  source TEXT NOT NULL DEFAULT 'explicit',
  hit_count INTEGER NOT NULL DEFAULT 0,
  last_used_at DATETIME,
  created_at DATETIME NOT NULL DEFAULT (strftime('%Y-%m-%dT%H:%M:%S','now','localtime')),
  updated_at DATETIME,
  deleted_at DATETIME
);
CREATE INDEX IF NOT EXISTS idx_mem_user_scope ON ai_memory (user_id, scope, deleted_at);

CREATE TABLE IF NOT EXISTS ai_message (
  id INTEGER PRIMARY KEY AUTOINCREMENT,
  conversation_id INTEGER NOT NULL,
  user_id INTEGER NOT NULL,
  role TEXT NOT NULL,
  client_msg_id TEXT,
  content TEXT,
  reasoning TEXT,
  image_urls TEXT,
  attach_names TEXT,
  created_at DATETIME NOT NULL DEFAULT (strftime('%Y-%m-%dT%H:%M:%S','now','localtime'))
);
CREATE UNIQUE INDEX IF NOT EXISTS uk_msg_conv_client ON ai_message (conversation_id, client_msg_id);
CREATE INDEX IF NOT EXISTS idx_msg_conv ON ai_message (conversation_id, id);

CREATE TABLE IF NOT EXISTS creator_subscription (
  id INTEGER PRIMARY KEY AUTOINCREMENT,
  user_id INTEGER NOT NULL,
  platform TEXT NOT NULL,
  creator_uid TEXT NOT NULL,
  creator_name TEXT,
  avatar TEXT,
  source_url TEXT,
  enabled INTEGER NOT NULL DEFAULT 1,
  last_checked_at DATETIME,
  last_result TEXT,
  backoff_until DATETIME,
  baseline_done INTEGER NOT NULL DEFAULT 0,
  sort_order INTEGER,
  pinned INTEGER NOT NULL DEFAULT 0,
  last_pruned_at DATETIME,
  last_pruned_id INTEGER,
  created_at DATETIME NOT NULL DEFAULT (strftime('%Y-%m-%dT%H:%M:%S','now','localtime'))
);
CREATE UNIQUE INDEX IF NOT EXISTS uk_sub_user_creator ON creator_subscription (user_id, platform, creator_uid);
CREATE INDEX IF NOT EXISTS idx_sub_user ON creator_subscription (user_id);

CREATE TABLE IF NOT EXISTS learn_ab_history (
  id INTEGER PRIMARY KEY AUTOINCREMENT,
  user_id INTEGER NOT NULL,
  task_id INTEGER NOT NULL,
  t_start REAL NOT NULL,
  t_end REAL NOT NULL,
  created_at DATETIME NOT NULL DEFAULT (strftime('%Y-%m-%dT%H:%M:%S','now','localtime'))
);
CREATE INDEX IF NOT EXISTS idx_ab_user_task ON learn_ab_history (user_id, task_id);

CREATE TABLE IF NOT EXISTS learn_dict (
  id INTEGER PRIMARY KEY AUTOINCREMENT,
  user_id INTEGER NOT NULL,
  name TEXT NOT NULL,
  kind TEXT NOT NULL,
  db_path TEXT NOT NULL,
  csv_path TEXT,
  word_count INTEGER NOT NULL DEFAULT 0,
  enabled INTEGER NOT NULL DEFAULT 1,
  sort_order INTEGER NOT NULL DEFAULT 0,
  status TEXT NOT NULL DEFAULT 'ready',
  error_msg TEXT,
  created_at DATETIME NOT NULL DEFAULT (strftime('%Y-%m-%dT%H:%M:%S','now','localtime'))
);
CREATE UNIQUE INDEX IF NOT EXISTS uk_dict_name ON learn_dict (user_id, name);

CREATE TABLE IF NOT EXISTS learn_sent_fav (
  id INTEGER PRIMARY KEY AUTOINCREMENT,
  user_id INTEGER NOT NULL,
  task_id INTEGER NOT NULL,
  sent_idx INTEGER NOT NULL,
  created_at DATETIME NOT NULL DEFAULT (strftime('%Y-%m-%dT%H:%M:%S','now','localtime'))
);
CREATE UNIQUE INDEX IF NOT EXISTS uk_fav ON learn_sent_fav (user_id, task_id, sent_idx);

CREATE TABLE IF NOT EXISTS learn_sent_note (
  id INTEGER PRIMARY KEY AUTOINCREMENT,
  user_id INTEGER NOT NULL,
  task_id INTEGER NOT NULL,
  sent_idx INTEGER NOT NULL,
  content TEXT NOT NULL,
  created_at DATETIME NOT NULL DEFAULT (strftime('%Y-%m-%dT%H:%M:%S','now','localtime')),
  updated_at DATETIME
);
CREATE UNIQUE INDEX IF NOT EXISTS uk_sent_note ON learn_sent_note (user_id, task_id, sent_idx);

CREATE TABLE IF NOT EXISTS learn_word (
  id INTEGER PRIMARY KEY AUTOINCREMENT,
  user_id INTEGER NOT NULL,
  book_id INTEGER,
  word TEXT NOT NULL,
  lemma TEXT,
  uk TEXT,
  us TEXT,
  definition TEXT,
  source TEXT,
  from_task_id INTEGER,
  created_at DATETIME NOT NULL DEFAULT (strftime('%Y-%m-%dT%H:%M:%S','now','localtime'))
);
CREATE UNIQUE INDEX IF NOT EXISTS uk_wordbook ON learn_word (user_id, book_id, word);

CREATE TABLE IF NOT EXISTS learn_wordbook (
  id INTEGER PRIMARY KEY AUTOINCREMENT,
  user_id INTEGER NOT NULL,
  name TEXT NOT NULL,
  selected INTEGER NOT NULL DEFAULT 0,
  board_order INTEGER NOT NULL DEFAULT 0,
  created_at DATETIME NOT NULL DEFAULT (strftime('%Y-%m-%dT%H:%M:%S','now','localtime'))
);
CREATE INDEX IF NOT EXISTS idx_wb_user ON learn_wordbook (user_id);

CREATE TABLE IF NOT EXISTS platform_cookie_meta (
  id INTEGER PRIMARY KEY AUTOINCREMENT,
  user_id INTEGER NOT NULL,
  platform TEXT NOT NULL,
  expires_at DATETIME,
  expire_note TEXT,
  saved_at DATETIME,
  checked_at DATETIME,
  check_ok INTEGER,
  check_msg TEXT
);
CREATE UNIQUE INDEX IF NOT EXISTS uk_pcm_user_platform ON platform_cookie_meta (user_id, platform);


CREATE TABLE IF NOT EXISTS subscription_video (
  id INTEGER PRIMARY KEY AUTOINCREMENT,
  subscription_id INTEGER NOT NULL,
  video_id TEXT NOT NULL,
  video_url TEXT,
  title TEXT,
  duration DECIMAL(10,2),
  cover TEXT,
  published_at DATETIME,
  state TEXT NOT NULL DEFAULT 'new',
  task_id INTEGER,
  viewed_at DATETIME,
  title_verified INTEGER NOT NULL DEFAULT 0,
  title_tried_at DATETIME,
  created_at DATETIME NOT NULL DEFAULT (strftime('%Y-%m-%dT%H:%M:%S','now','localtime')),
  updated_at DATETIME NOT NULL DEFAULT (strftime('%Y-%m-%dT%H:%M:%S','now','localtime'))
);
CREATE UNIQUE INDEX IF NOT EXISTS uk_sub_video ON subscription_video (subscription_id, video_id);
CREATE INDEX IF NOT EXISTS idx_sv_state ON subscription_video (state);

CREATE TABLE IF NOT EXISTS collection_subscription (
  id INTEGER PRIMARY KEY AUTOINCREMENT,
  user_id INTEGER NOT NULL,
  platform TEXT NOT NULL,
  collection_type TEXT NOT NULL,
  collection_id TEXT NOT NULL,
  collection_name TEXT,
  owner_uid TEXT,
  owner_name TEXT,
  cover TEXT,
  source_url TEXT,
  enabled INTEGER NOT NULL DEFAULT 1,
  last_checked_at DATETIME,
  last_result TEXT,
  backoff_until DATETIME,
  baseline_done INTEGER NOT NULL DEFAULT 0,
  last_pruned_at DATETIME,
  last_pruned_id INTEGER,
  created_at DATETIME NOT NULL DEFAULT (strftime('%Y-%m-%dT%H:%M:%S','now','localtime')),
  updated_at DATETIME NOT NULL DEFAULT (strftime('%Y-%m-%dT%H:%M:%S','now','localtime'))
);
CREATE UNIQUE INDEX IF NOT EXISTS uk_colsub_user_target ON collection_subscription (user_id, platform, collection_type, collection_id);
CREATE INDEX IF NOT EXISTS idx_colsub_user ON collection_subscription (user_id);

CREATE TABLE IF NOT EXISTS collection_video (
  id INTEGER PRIMARY KEY AUTOINCREMENT,
  collection_subscription_id INTEGER NOT NULL,
  video_id TEXT NOT NULL,
  video_url TEXT,
  title TEXT,
  duration DECIMAL(10,2),
  cover TEXT,
  published_at DATETIME,
  entry_index INTEGER,
  state TEXT NOT NULL DEFAULT 'new',
  task_id INTEGER,
  viewed_at DATETIME,
  created_at DATETIME NOT NULL DEFAULT (strftime('%Y-%m-%dT%H:%M:%S','now','localtime')),
  updated_at DATETIME NOT NULL DEFAULT (strftime('%Y-%m-%dT%H:%M:%S','now','localtime'))
);
CREATE UNIQUE INDEX IF NOT EXISTS uk_colvideo_sub_video ON collection_video (collection_subscription_id, video_id);
CREATE INDEX IF NOT EXISTS idx_colvideo_state ON collection_video (state);
CREATE INDEX IF NOT EXISTS idx_colvideo_sub_state ON collection_video (collection_subscription_id, state);


CREATE TABLE IF NOT EXISTS summary_template (
  id INTEGER PRIMARY KEY AUTOINCREMENT,
  user_id INTEGER NOT NULL,
  name TEXT NOT NULL,
  content TEXT NOT NULL,
  sort_order INTEGER NOT NULL DEFAULT 0,
  created_at DATETIME NOT NULL DEFAULT (strftime('%Y-%m-%dT%H:%M:%S','now','localtime'))
);
CREATE INDEX IF NOT EXISTS idx_tpl_user ON summary_template (user_id);

CREATE TABLE IF NOT EXISTS task_artifact (
  id INTEGER PRIMARY KEY AUTOINCREMENT,
  task_id INTEGER NOT NULL,
  type TEXT NOT NULL,
  path TEXT NOT NULL,
  created_at DATETIME NOT NULL DEFAULT (strftime('%Y-%m-%dT%H:%M:%S','now','localtime'))
);
CREATE UNIQUE INDEX IF NOT EXISTS uk_task_type ON task_artifact (task_id, type);

CREATE TABLE IF NOT EXISTS task_artifact_history (
  id INTEGER PRIMARY KEY AUTOINCREMENT,
  task_id INTEGER NOT NULL,
  type TEXT NOT NULL,
  path TEXT NOT NULL,
  size INTEGER,
  created_at DATETIME NOT NULL DEFAULT (strftime('%Y-%m-%dT%H:%M:%S','now','localtime'))
);
CREATE INDEX IF NOT EXISTS idx_hist_task ON task_artifact_history (task_id);

CREATE TABLE IF NOT EXISTS task_category (
  id INTEGER PRIMARY KEY AUTOINCREMENT,
  user_id INTEGER NOT NULL,
  name TEXT NOT NULL,
  created_at DATETIME NOT NULL DEFAULT (strftime('%Y-%m-%dT%H:%M:%S','now','localtime'))
);
CREATE INDEX IF NOT EXISTS idx_cat_user ON task_category (user_id);

CREATE TABLE IF NOT EXISTS task_group (
  id INTEGER PRIMARY KEY AUTOINCREMENT,
  user_id INTEGER NOT NULL,
  scope TEXT NOT NULL DEFAULT 'workbench',
  name TEXT NOT NULL,
  parent_id INTEGER,
  board_order INTEGER,
  notes_board_order INTEGER,
  created_at DATETIME NOT NULL DEFAULT (strftime('%Y-%m-%dT%H:%M:%S','now','localtime'))
);
CREATE INDEX IF NOT EXISTS idx_group_user ON task_group (user_id);
CREATE INDEX IF NOT EXISTS idx_group_user_scope ON task_group (user_id, scope);

CREATE TABLE IF NOT EXISTS "user" (
  id INTEGER PRIMARY KEY AUTOINCREMENT,
  email TEXT,
  account_id TEXT,
  nickname TEXT,
  status INTEGER NOT NULL DEFAULT 1,
  role TEXT NOT NULL DEFAULT 'USER',
  expires_at DATETIME,
  must_change_password INTEGER NOT NULL DEFAULT 0,
  created_at DATETIME NOT NULL DEFAULT (strftime('%Y-%m-%dT%H:%M:%S','now','localtime')),
  updated_at DATETIME NOT NULL DEFAULT (strftime('%Y-%m-%dT%H:%M:%S','now','localtime'))
);
CREATE UNIQUE INDEX IF NOT EXISTS uk_email ON "user" (email);
CREATE UNIQUE INDEX IF NOT EXISTS uk_account_id ON "user" (account_id);


CREATE TABLE IF NOT EXISTS user_provider (
  id INTEGER PRIMARY KEY AUTOINCREMENT,
  user_id INTEGER NOT NULL,
  scope TEXT NOT NULL DEFAULT 'user',
  kind TEXT NOT NULL,
  name TEXT NOT NULL,
  preset TEXT,
  base_url TEXT,
  model TEXT,
  api_key_enc BLOB,
  extra TEXT,
  enabled INTEGER NOT NULL DEFAULT 0,
  sort_order INTEGER NOT NULL DEFAULT 0,
  created_at DATETIME NOT NULL DEFAULT (strftime('%Y-%m-%dT%H:%M:%S','now','localtime')),
  updated_at DATETIME
);
CREATE INDEX IF NOT EXISTS idx_prov_user ON user_provider (user_id, kind);

CREATE TABLE IF NOT EXISTS user_provider_model (
  id INTEGER PRIMARY KEY AUTOINCREMENT,
  user_id INTEGER NOT NULL,
  provider_id INTEGER NOT NULL,
  kind TEXT NOT NULL,
  model TEXT,
  sort_order INTEGER NOT NULL DEFAULT 0,
  health_ok INTEGER,
  health_msg TEXT,
  health_checked_at DATETIME,
  health_retry_at DATETIME,
  created_at DATETIME NOT NULL DEFAULT (strftime('%Y-%m-%dT%H:%M:%S','now','localtime')),
  updated_at DATETIME
);
CREATE INDEX IF NOT EXISTS idx_pm_provider ON user_provider_model (provider_id);
CREATE INDEX IF NOT EXISTS idx_pm_user_kind ON user_provider_model (user_id, kind);

CREATE TABLE IF NOT EXISTS user_provider_role (
  id INTEGER PRIMARY KEY AUTOINCREMENT,
  user_id INTEGER NOT NULL,
  role TEXT NOT NULL,
  model_id INTEGER,
  updated_at DATETIME
);
CREATE UNIQUE INDEX IF NOT EXISTS uk_user_role ON user_provider_role (user_id, role);

CREATE TABLE IF NOT EXISTS user_setting (
  user_id INTEGER PRIMARY KEY,
  llm_provider TEXT,
  llm_base_url TEXT,
  llm_model TEXT,
  llm_api_key_enc BLOB,
  llm_no_thinking INTEGER NOT NULL DEFAULT 0,
  asr_engine TEXT,
  asr_base_url TEXT,
  asr_api_key_enc BLOB,
  asr_model TEXT,
  bilibili_cookie_enc BLOB,
  douyin_cookie_enc BLOB,
  youtube_cookie_enc BLOB,
  twitter_cookie_enc BLOB,
  instagram_cookie_enc BLOB,
  facebook_cookie_enc BLOB,
  baidu_pan_cookie_enc BLOB,
  no_summary INTEGER NOT NULL DEFAULT 0,
  regen_old_hint_off INTEGER NOT NULL DEFAULT 0,
  bilingual_sub_auto INTEGER NOT NULL DEFAULT 0,
  summary_ts_mode TEXT,
  summary_mode TEXT,
  learn_second_lang TEXT,
  summary_video_language_default INTEGER,
  translation_auto_sync INTEGER,
  regen_clear_learn INTEGER,
  regen_clear_prompt INTEGER,
  local_media_roots TEXT,
  sub_bilingual_link INTEGER NOT NULL DEFAULT 1,
  speaker_diarization INTEGER NOT NULL DEFAULT 0,
  chunk_annotation INTEGER NOT NULL DEFAULT 1,
  punct_prefer_asr INTEGER NOT NULL DEFAULT 0,
  summary_default_tpl TEXT,
  summary_flexible_tpl TEXT,
  ai_persona TEXT,
  ai_name TEXT,
  ai_suggestions TEXT,
  follow_backfill INTEGER,
  dict_provider TEXT,
  dict_youdao_key TEXT,
  dict_youdao_secret_enc BLOB,
  dict_baidu_appid TEXT,
  dict_baidu_secret_enc BLOB,
  learn_native_lang TEXT,
  learn_repeat_count INTEGER,
  learn_repeat_pause_sec DECIMAL(4,1),
  learn_pause_hidden INTEGER NOT NULL DEFAULT 0,
  learn_pron_voice TEXT,
  learn_list_dual_sub INTEGER NOT NULL DEFAULT 0,
  learn_chunk_hints INTEGER,
  learn_sent_ipa INTEGER,
  learn_vocab_auto_pron INTEGER,
  updated_at DATETIME NOT NULL DEFAULT (strftime('%Y-%m-%dT%H:%M:%S','now','localtime'))
);

CREATE TABLE IF NOT EXISTS user_ui_pref (
  id INTEGER PRIMARY KEY AUTOINCREMENT,
  user_id INTEGER NOT NULL,
  pref_key TEXT NOT NULL,
  pref_value TEXT,
  updated_at DATETIME NOT NULL DEFAULT (strftime('%Y-%m-%dT%H:%M:%S','now','localtime'))
);
CREATE UNIQUE INDEX IF NOT EXISTS uk_pref_user_key ON user_ui_pref (user_id, pref_key);

CREATE TABLE IF NOT EXISTS video_task (
  id INTEGER PRIMARY KEY AUTOINCREMENT,
  user_id INTEGER NOT NULL,
  task_type INTEGER NOT NULL DEFAULT 1,
  platform TEXT,
  source_url TEXT,
  title TEXT,
  cover_url TEXT,
  duration DECIMAL(10,2),
  status TEXT NOT NULL DEFAULT 'PENDING',
  progress INTEGER NOT NULL DEFAULT 0,
  step_detail TEXT,
  error_code TEXT,
  error_msg TEXT,
  retry_count INTEGER NOT NULL DEFAULT 0,
  file_dir TEXT,
  archived INTEGER NOT NULL DEFAULT 0,
  category_id INTEGER,
  group_id INTEGER,
  notes_group_id INTEGER,
  board_order INTEGER,
  notes_board_order INTEGER,
  template_id INTEGER,
  skip_summary INTEGER NOT NULL DEFAULT 0,
  task_origin TEXT NOT NULL DEFAULT 'manual',
  regen_flags TEXT,
  content_scope TEXT NOT NULL DEFAULT 'user',
  issue_no TEXT,
  content_category TEXT,
  preview_sentences INTEGER,
  published INTEGER NOT NULL DEFAULT 0,
  display_title TEXT,
  author_name TEXT,
  author_id TEXT,
  published_at DATETIME,
  description TEXT,
  lang TEXT,
  lang_level TEXT,
  level_metrics TEXT,
  sub_lang TEXT,
  license TEXT,
  commercial_ok INTEGER,
  ai_level TEXT,
  ai_level_metrics TEXT,
  created_at DATETIME NOT NULL DEFAULT (strftime('%Y-%m-%dT%H:%M:%S','now','localtime')),
  updated_at DATETIME NOT NULL DEFAULT (strftime('%Y-%m-%dT%H:%M:%S','now','localtime'))
);
CREATE INDEX IF NOT EXISTS idx_user ON video_task (user_id);
CREATE INDEX IF NOT EXISTS idx_user_status ON video_task (user_id, status);
CREATE INDEX IF NOT EXISTS idx_task_notes_group ON video_task (notes_group_id);

CREATE TABLE IF NOT EXISTS watch_history (
  id INTEGER PRIMARY KEY AUTOINCREMENT,
  user_id INTEGER NOT NULL,
  task_id INTEGER NOT NULL,
  position_seconds REAL,
  duration_seconds REAL,
  device TEXT,
  watched_at DATETIME NOT NULL DEFAULT (strftime('%Y-%m-%dT%H:%M:%S','now','localtime')),
  play_count INTEGER NOT NULL DEFAULT 0,
  watched_seconds REAL NOT NULL DEFAULT 0
);
CREATE UNIQUE INDEX IF NOT EXISTS uk_watch ON watch_history (user_id, task_id);
CREATE INDEX IF NOT EXISTS idx_watch_user ON watch_history (user_id, watched_at);

-- 开源单用户：固定本地用户 id=1（与 LocalUserFilter.LOCAL_USER_ID 一致）
INSERT OR IGNORE INTO "user" (id, account_id, nickname, status, role, must_change_password)
VALUES (1, 'local', '本地用户', 1, 'ADMIN', 0);

CREATE TABLE IF NOT EXISTS llm_usage (
  id INTEGER PRIMARY KEY AUTOINCREMENT,
  provider_id INTEGER,
  provider_name TEXT,
  base_url TEXT,
  model TEXT,
  prompt_tokens INTEGER NOT NULL DEFAULT 0,
  completion_tokens INTEGER NOT NULL DEFAULT 0,
  cache_hit_tokens INTEGER NOT NULL DEFAULT 0,
  total_tokens INTEGER NOT NULL DEFAULT 0,
  reported INTEGER NOT NULL DEFAULT 1,
  created_at DATETIME NOT NULL DEFAULT (strftime('%Y-%m-%dT%H:%M:%S','now','localtime'))
);
CREATE INDEX IF NOT EXISTS idx_llm_usage_time ON llm_usage (created_at);
CREATE INDEX IF NOT EXISTS idx_llm_usage_provider ON llm_usage (provider_name, model);

CREATE TABLE IF NOT EXISTS ai_chat_usage (
  id INTEGER PRIMARY KEY AUTOINCREMENT,
  user_id INTEGER NOT NULL,
  page_key TEXT NOT NULL,
  provider_name TEXT,
  model TEXT,
  prompt_tokens INTEGER NOT NULL DEFAULT 0,
  completion_tokens INTEGER NOT NULL DEFAULT 0,
  cache_hit_tokens INTEGER NOT NULL DEFAULT 0,
  total_tokens INTEGER NOT NULL DEFAULT 0,
  calls INTEGER NOT NULL DEFAULT 0,
  unreported_calls INTEGER NOT NULL DEFAULT 0,
  last_prompt_tokens INTEGER NOT NULL DEFAULT 0,
  last_completion_tokens INTEGER NOT NULL DEFAULT 0,
  last_cache_hit_tokens INTEGER NOT NULL DEFAULT 0,
  last_total_tokens INTEGER NOT NULL DEFAULT 0,
  last_reported INTEGER NOT NULL DEFAULT 0,
  created_at DATETIME NOT NULL DEFAULT (strftime('%Y-%m-%dT%H:%M:%S','now','localtime'))
);
CREATE INDEX IF NOT EXISTS idx_ai_chat_usage_page ON ai_chat_usage (user_id, page_key, id);
