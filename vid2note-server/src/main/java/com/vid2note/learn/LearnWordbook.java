package com.vid2note.learn;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

import java.time.LocalDateTime;

/** 生词本：多本管理，selected=1 为「当前收词本」（查词收藏的生词进这本），board_order 为封面拖拽顺序 */
@TableName("learn_wordbook")
public class LearnWordbook {

    @TableId(value = "id", type = IdType.AUTO)
    private Long id;
    private Long userId;
    /** 生词本名称 */
    private String name;
    /** 1=当前收词本（每用户至多一本） */
    private Integer selected;
    /** 封面排序（拖拽调整，越小越靠前） */
    private Integer boardOrder;
    private LocalDateTime createdAt;

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }
    public Long getUserId() { return userId; }
    public void setUserId(Long userId) { this.userId = userId; }
    public String getName() { return name; }
    public void setName(String name) { this.name = name; }
    public Integer getSelected() { return selected; }
    public void setSelected(Integer selected) { this.selected = selected; }
    public Integer getBoardOrder() { return boardOrder; }
    public void setBoardOrder(Integer boardOrder) { this.boardOrder = boardOrder; }
    public LocalDateTime getCreatedAt() { return createdAt; }
    public void setCreatedAt(LocalDateTime createdAt) { this.createdAt = createdAt; }
}
