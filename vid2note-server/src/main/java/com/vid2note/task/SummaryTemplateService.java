package com.vid2note.task;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.vid2note.auth.LoginUser;
import com.vid2note.common.exception.BizException;
import com.vid2note.pipeline.SummaryPrompts;
import com.vid2note.task.dto.TemplateVO;
import com.vid2note.user.UserSetting;
import com.vid2note.user.UserSettingMapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

/**
 * 自定义总结模板：CRUD + 任务侧模板 id 校验归一。
 * 模板选择约定：null/0=默认五段模板，-1=内置灵活总结，-2=内置内容总结，>0=自定义模板 id。
 * 内置三种模板可在设置→总结模板中查看修改：结构文案覆盖存 user_setting
 * （summary_default_tpl / summary_flexible_tpl / summary_content_tpl，NULL=内置文案），
 * 名称固定、不可删除，删除接口=恢复内置文案。
 *
 * ★2026-12-08 用户指令：删除内置「标准阅读」(-2) 与「精简速览」(-3)，
 * 把原本是自定义模板的「内容总结」提为内置（占用 -2 号位，排在默认模板之后、灵活总结之前）。
 * 存量引用 -2/-3 的任务由 SchemaMigration 迁到 NULL（=默认模板）。
 */
@Service
public class SummaryTemplateService {

    /** 内置默认模板在模板列表中的虚拟 id（与任务 templateId 约定一致） */
    public static final long BUILTIN_DEFAULT_ID = 0L;
    /** 内置灵活总结在模板列表中的虚拟 id */
    public static final long BUILTIN_FLEX_ID = -1L;
    /** 内置内容总结模板 id（2026-12-08 由自定义模板提升；原「标准阅读」占同一号位，存量已迁走） */
    public static final long BUILTIN_CONTENT_ID = -2L;
    /** 内置模板名称固定（创建任务/重新生成的下拉与各处文案都按此名显示，不开放改名） */
    public static final String BUILTIN_DEFAULT_NAME = "默认模板";
    public static final String BUILTIN_FLEX_NAME = "灵活总结";
    public static final String BUILTIN_CONTENT_NAME = "内容总结";

    private final SummaryTemplateMapper templateMapper;
    private final UserSettingMapper settingMapper;

    public SummaryTemplateService(SummaryTemplateMapper templateMapper, UserSettingMapper settingMapper) {
        this.templateMapper = templateMapper;
        this.settingMapper = settingMapper;
    }

    public List<TemplateVO> list(LoginUser user, boolean includeBuiltin) {
        List<TemplateVO> out = new ArrayList<>();
        if (includeBuiltin) {
            UserSetting s = settingMapper.selectById(user.id());
            // 顺序（2026-12-08 用户指定）：默认模板 → 内容总结 → 灵活总结
            out.add(builtinVO(BUILTIN_DEFAULT_ID, BUILTIN_DEFAULT_NAME,
                    SummaryPrompts.DEFAULT_STRUCTURE, s == null ? null : s.getSummaryDefaultTpl()));
            out.add(builtinVO(BUILTIN_CONTENT_ID, BUILTIN_CONTENT_NAME,
                    SummaryPrompts.CONTENT_STRUCTURE, s == null ? null : s.getSummaryContentTpl()));
            out.add(builtinVO(BUILTIN_FLEX_ID, BUILTIN_FLEX_NAME,
                    SummaryPrompts.FLEXIBLE_STRUCTURE, s == null ? null : s.getSummaryFlexibleTpl()));
        }
        templateMapper.selectList(new LambdaQueryWrapper<SummaryTemplate>()
                        .eq(SummaryTemplate::getUserId, user.id())
                        .orderByAsc(SummaryTemplate::getSortOrder)
                        .orderByAsc(SummaryTemplate::getId))
                .forEach(t -> out.add(new TemplateVO(t.getId(), t.getName(), t.getContent(), false, false)));
        return out;
    }

    private TemplateVO builtinVO(long id, String name, String builtinContent, String override) {
        boolean modified = override != null && !override.isBlank();
        return new TemplateVO(id, name, modified ? override : builtinContent, true, modified);
    }

    public TemplateVO create(LoginUser user, String name, String content) {
        String n = checkedName(user, name, null);
        SummaryTemplate t = new SummaryTemplate();
        t.setUserId(user.id());
        t.setName(n);
        t.setContent(normalizeContent(content));
        long count = templateMapper.selectCount(new LambdaQueryWrapper<SummaryTemplate>()
                .eq(SummaryTemplate::getUserId, user.id()));
        t.setSortOrder((int) count); // 新模板排末尾
        t.setCreatedAt(LocalDateTime.now());
        templateMapper.insert(t);
        return new TemplateVO(t.getId(), t.getName(), t.getContent(), false, false);
    }

    /** 模板卡片拖拽排序：按前端给定的 id 顺序落 sort_order=0..n-1（未包含的行保留原值；内置模板固定在前不参与） */
    @Transactional
    public void reorder(LoginUser user, List<Long> ids) {
        for (int i = 0; i < ids.size(); i++) {
            SummaryTemplate t = mustOwned(user, ids.get(i));
            t.setSortOrder(i);
            templateMapper.updateById(t);
        }
    }

    public TemplateVO update(LoginUser user, long id, String name, String content) {
        if (isBuiltin(id)) {
            String c = normalizeContent(content);
            saveBuiltinOverride(user, id, c);
            return new TemplateVO(id, builtinName(id), c, true, true);
        }
        SummaryTemplate t = mustOwned(user, id);
        t.setName(checkedName(user, name, id));
        t.setContent(normalizeContent(content));
        templateMapper.updateById(t);
        return new TemplateVO(t.getId(), t.getName(), t.getContent(), false, false);
    }

    /** 删除：自定义模板真删（引用任务回退默认模板）；内置模板=清除覆盖、恢复内置文案 */
    public void delete(LoginUser user, long id) {
        if (isBuiltin(id)) {
            clearBuiltinOverride(user, id);
            return;
        }
        mustOwned(user, id);
        templateMapper.deleteById(id);
        // 引用该模板的既有任务回退默认模板
        templateMapper.clearTemplateRef(id);
    }

    private boolean isBuiltin(long id) {
        return id == BUILTIN_DEFAULT_ID || id == BUILTIN_FLEX_ID || id == BUILTIN_CONTENT_ID;
    }

    private String builtinName(long id) {
        if (id == BUILTIN_DEFAULT_ID) return BUILTIN_DEFAULT_NAME;
        if (id == BUILTIN_CONTENT_ID) return BUILTIN_CONTENT_NAME;
        return BUILTIN_FLEX_NAME;
    }

    /** 内置模板结构文案覆盖写入 user_setting（无设置行时先建） */
    private void saveBuiltinOverride(LoginUser user, long id, String content) {
        UserSetting s = settingMapper.selectById(user.id());
        boolean isNew = s == null;
        if (isNew) {
            s = new UserSetting();
            s.setUserId(user.id());
        }
        if (id == BUILTIN_DEFAULT_ID) {
            s.setSummaryDefaultTpl(content);
        } else if (id == BUILTIN_CONTENT_ID) {
            s.setSummaryContentTpl(content);
        } else {
            s.setSummaryFlexibleTpl(content);
        }
        if (isNew) {
            settingMapper.insert(s);
        } else {
            settingMapper.updateById(s);
        }
    }

    /** 清除内置模板覆盖（恢复内置文案）：实体字段 IGNORED 策略允许写 null；无设置行=本就没覆盖 */
    private void clearBuiltinOverride(LoginUser user, long id) {
        UserSetting s = settingMapper.selectById(user.id());
        if (s == null) {
            return;
        }
        if (id == BUILTIN_DEFAULT_ID) {
            s.setSummaryDefaultTpl(null);
        } else if (id == BUILTIN_CONTENT_ID) {
            s.setSummaryContentTpl(null);
        } else {
            s.setSummaryFlexibleTpl(null);
        }
        settingMapper.updateById(s);
    }

    /**
     * 任务创建/重新生成时的模板 id 归一校验：
     * null/0 → null（默认模板）；-1/-2 → 原值（内置模板）；其他必须为当前用户已有模板。
     * ★2026-12-08：-3（原精简速览）已下线，传入时按默认模板处理（不回错，避免老客户端/旧书签报错）。
     */
    public Long resolveTemplateId(LoginUser user, Long templateId) {
        if (templateId == null || templateId == 0 || templateId == -3) {
            return null;
        }
        if (templateId == -1 || templateId == BUILTIN_CONTENT_ID) {
            return templateId;
        }
        mustOwned(user, templateId);
        return templateId;
    }

    private SummaryTemplate mustOwned(LoginUser user, long id) {
        SummaryTemplate t = templateMapper.selectById(id);
        if (t == null || !t.getUserId().equals(user.id())) {
            throw BizException.notFound("模板不存在");
        }
        return t;
    }

    private String checkedName(LoginUser user, String name, Long excludeId) {
        String n = name == null ? "" : name.trim();
        if (n.isEmpty()) {
            throw new BizException("模板名不能为空");
        }
        Long dup = templateMapper.selectCount(new LambdaQueryWrapper<SummaryTemplate>()
                .eq(SummaryTemplate::getUserId, user.id())
                .eq(SummaryTemplate::getName, n)
                .ne(excludeId != null, SummaryTemplate::getId, excludeId));
        if (dup > 0) {
            throw new BizException("模板「" + n + "」已存在");
        }
        return n;
    }

    private String normalizeContent(String content) {
        String c = content == null ? "" : content.strip();
        if (c.isEmpty()) {
            throw new BizException("模板内容不能为空");
        }
        return c;
    }
}
