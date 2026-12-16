package com.vid2note.task;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

import java.time.LocalDateTime;

/** 用户自定义总结模板（content 为结构要求文本，拼入总结系统提示词；id=-1 为内置灵活总结，null=默认五段模板） */
@TableName("summary_template")
public class SummaryTemplate {

    @TableId(type = IdType.AUTO)
    private Long id;
    private Long userId;
    private String name;
    private String content;
    /** 模板显示顺序（拖拽调整，越小越靠前；并列时按 id） */
    private Integer sortOrder;
    private LocalDateTime createdAt;

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }
    public Long getUserId() { return userId; }
    public void setUserId(Long userId) { this.userId = userId; }
    public String getName() { return name; }
    public void setName(String name) { this.name = name; }
    public String getContent() { return content; }
    public void setContent(String content) { this.content = content; }
    public Integer getSortOrder() { return sortOrder; }
    public void setSortOrder(Integer sortOrder) { this.sortOrder = sortOrder; }
    public LocalDateTime getCreatedAt() { return createdAt; }
    public void setCreatedAt(LocalDateTime createdAt) { this.createdAt = createdAt; }
}
