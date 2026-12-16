package com.vid2note.task;

import com.baomidou.mybatisplus.annotation.FieldStrategy;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

import java.time.LocalDateTime;

/** 笔记分组（用户级；工作台与笔记页各自独立的分组树，与笔记卡片混排） */
@TableName("task_group")
public class TaskGroup {

    /** 作用域=工作台（默认；存量数据全部归此，2026-12-06 分组隔离） */
    public static final String SCOPE_WORKBENCH = "workbench";
    /** 作用域=笔记页（与工作台完全独立：各自的组、各自的任务归属） */
    public static final String SCOPE_NOTES = "notes";

    @TableId(type = IdType.AUTO)
    private Long id;
    private Long userId;
    /** 所属页面分组树（2026-12-06 隔离）：workbench / notes；同 scope 内 name 唯一 */
    private String scope;
    private String name;
    /** 父分组 id（null = 顶级分组，工作台直接显示；嵌套分组）。detach 置 null 需 IGNORED 才能写进库 */
    @com.baomidou.mybatisplus.annotation.TableField(updateStrategy = com.baomidou.mybatisplus.annotation.FieldStrategy.IGNORED)
    private Long parentId;
    /** 工作台混排顺序（与未分组笔记卡片共用一个序列，null = 排最前） */
    private Integer boardOrder;
    /** 笔记页层内顺序（2026-12-06 分组隔离）：独立于 boardOrder，两页拖拽互不影响 */
    @com.baomidou.mybatisplus.annotation.TableField(updateStrategy = com.baomidou.mybatisplus.annotation.FieldStrategy.IGNORED)
    private Integer notesBoardOrder;
    private LocalDateTime createdAt;

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }
    public Long getUserId() { return userId; }
    public void setUserId(Long userId) { this.userId = userId; }
    public String getScope() { return scope; }
    public void setScope(String scope) { this.scope = scope; }
    public String getName() { return name; }
    public void setName(String name) { this.name = name; }
    public Long getParentId() { return parentId; }
    public void setParentId(Long parentId) { this.parentId = parentId; }
    public Integer getBoardOrder() { return boardOrder; }
    public void setBoardOrder(Integer boardOrder) { this.boardOrder = boardOrder; }
    public Integer getNotesBoardOrder() { return notesBoardOrder; }
    public void setNotesBoardOrder(Integer notesBoardOrder) { this.notesBoardOrder = notesBoardOrder; }
    public LocalDateTime getCreatedAt() { return createdAt; }
    public void setCreatedAt(LocalDateTime createdAt) { this.createdAt = createdAt; }
}
