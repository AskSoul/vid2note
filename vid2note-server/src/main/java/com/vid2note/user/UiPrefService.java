package com.vid2note.user;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 界面偏好账号级同步（2026-12-06）。
 *
 * 背景：界面开关（主题、界面模式、文字大小、卡片显示项、工作台视图、拖动提示等 24 项）
 * 原来只存浏览器 localStorage —— 手机和电脑各自独立，换设备就要重设一遍。
 * 现在同步到账号：登录/进页时拉一次覆盖 localStorage，本地改动时写回服务端。
 *
 * **以服务端为准**（last-write-wins）：读取时服务端有值就用服务端的；
 * 只同步「白名单键」，避免把设备专属状态（如 AI 悬浮球位置、播放进度）也一并带过去。
 */
@Service
public class UiPrefService {

    private static final Logger log = LoggerFactory.getLogger(UiPrefService.class);

    private final UserUiPrefMapper mapper;

    public UiPrefService(UserUiPrefMapper mapper) {
        this.mapper = mapper;
    }

    /**
     * 允许同步的键白名单（= uiPrefs store 里的全部 PERSIST 键）。
     *
     * 为什么要有白名单：前端 localStorage 里还存着大量「设备/会话专属」状态
     * （AI 悬浮球坐标 v2n_ai_ball_pos、播放进度 v2n-play-pos-*、AI 会话 v2n_ai_sessions、
     *  快捷键 v2n-shortcuts-v1 等），这些同步过去反而制造困惑。白名单只放「期望两端一致的界面偏好」。
     */
    private static final java.util.Set<String> ALLOWED = java.util.Set.of(
            "v2n_show_level",
            "v2n_level_display",
            "v2n_show_cat_tag",
            "v2n_cat_counts",
            "v2n_compact_mode",
            "v2n_compact_card",
            "v2n_status_tag",
            "v2n_show_archived",
            "v2n_show_groups",
            "v2n_speaker_hints",
            "v2n_text_scale_sub",
            "v2n_text_scale_summary",
            "v2n_text_scale_transcript",
            "v2n_group_disband_confirm",
            "v2n_group_delete_confirm",
            "v2n_drag_hint",
            "v2n_drag_group_prompt",
            "v2n_dlg_remember",
            "v2n_ai_assistant",
            "v2n_ai_pause_video",
            // 2026-12-11：AI 回复生成中继续发送消息（queue/guide）
            "v2n_ai_stream_send_mode",
            // 2026-12-13：AI 回复生成中是否显示输入区上方那行提示（默认开）
            "v2n_ai_stream_hint",
            // 2026-12-15：打开 AI 助手是否自动聚焦输入框（电脑端默认开 / 手机端默认关，两端独立）
            "v2n_ai_focus_input_desktop",
            "v2n_ai_focus_input_mobile",
            // 2026-12-11：进入工作台自动后台检查订阅动态（默认开）
            "v2n_auto_check_follow",
            "v2n_continue_default_open",
            "v2n_workbench_view",
            "v2n_show_subscribed_tasks",
            // 2026-12-09 补齐：这三项早已在前端 PERSIST 白名单里（uiPrefs store），但后端 ALLOWED 漏登记，
            // 导致「显示筛选器 / 生成时选择总结模板 / 卡片时间」三项在手机上设置后电脑端不生效（且写入被静默跳过）
            "v2n_show_filters",
            "v2n_follow_tpl_pick",
            "v2n_card_time_mode",
            // 2026-12-11：订阅页/创作者视频页卡片时间（与工作台卡片时间独立）
            "v2n_card_time_mode_follow",
            // 2026-12-14：点击链接输入框是否自动粘贴剪贴板链接（工作台 + 订阅页统一，默认开）
            "v2n_auto_paste_link",
            // 2026-12-14：难度双开关合并的一次性迁移标记（内部键，不渲染设置行）
            "v2n_level_unified",
            // 2026-12-15：工作台顶栏「订阅」是否显示动态数量角标（默认开）
            "v2n_show_follow_badge",
            // 主题（2026-12-06）：由 theme store 单独持久化，key 是 v2n-theme（注意是连字符不是下划线），
            // 值为 system/light/dark，一并纳入同步
            "v2n-theme"
    );

    /** 拉取该用户的全部界面偏好（键 → 值）；无记录返回空 Map */
    public Map<String, String> getAll(long userId) {
        List<UserUiPref> rows = mapper.selectList(Wrappers.<UserUiPref>lambdaQuery()
                .eq(UserUiPref::getUserId, userId));
        Map<String, String> out = new LinkedHashMap<>();
        for (UserUiPref r : rows) {
            if (r.getPrefKey() != null) out.put(r.getPrefKey(), r.getPrefValue());
        }
        return out;
    }

    /**
     * 批量写入（前端「本地改了一项就上报」用）。
     * 只接受白名单键；空值表示删除该键（回落到前端默认）。
     */
    @Transactional
    public int save(long userId, Map<String, String> prefs) {
        if (prefs == null || prefs.isEmpty()) return 0;
        int n = 0;
        for (Map.Entry<String, String> e : prefs.entrySet()) {
            String key = e.getKey();
            if (key == null || !ALLOWED.contains(key)) {
                log.debug("跳过非白名单界面偏好: {}", key);
                continue;
            }
            String val = e.getValue();
            if (val == null) {
                mapper.delete(Wrappers.<UserUiPref>lambdaQuery()
                        .eq(UserUiPref::getUserId, userId)
                        .eq(UserUiPref::getPrefKey, key));
            } else {
                // 长度兜底：pref_value 是 VARCHAR(255)，超长截断避免写库报错
                if (val.length() > 255) val = val.substring(0, 255);
                mapper.upsert(userId, key, val);
            }
            n++;
        }
        return n;
    }
}