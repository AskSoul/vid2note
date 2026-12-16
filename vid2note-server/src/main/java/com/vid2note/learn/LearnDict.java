package com.vid2note.learn;

import com.baomidou.mybatisplus.annotation.FieldStrategy;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

import java.time.LocalDateTime;

/** 词典库：内置（ECDICT，全局文件+每用户登记）与用户上传的自定义词典（SQLite 索引） */
@TableName("learn_dict")
public class LearnDict {

    public static final String KIND_BUILTIN = "builtin";
    public static final String KIND_CUSTOM = "custom";
    /** LLM 生成的词典（全局共享库文件，kind=llm，如「LLM 英汉词典」） */
    public static final String KIND_LLM = "llm";
    /** building=导入中 ready=可用 error=失败 */
    public static final String STATUS_BUILDING = "building";
    public static final String STATUS_READY = "ready";
    public static final String STATUS_ERROR = "error";

    @TableId(value = "id", type = IdType.AUTO)
    private Long id;
    private Long userId;
    private String name;
    private String kind;
    /** SQLite 索引文件路径 */
    private String dbPath;
    /** 自定义词典源 CSV（builtin 为空，便于重导） */
    private String csvPath;
    private Integer wordCount;
    private Integer enabled;
    /** 越小越先查；启用中 sort_order 最小者为默认词典 */
    private Integer sortOrder;
    private String status;
    /** ALWAYS：error_msg 要能被 updateById 置回 NULL（默认 NOT_NULL 策略会跳过 null 字段，错误信息清不掉） */
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String errorMsg;
    private LocalDateTime createdAt;

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }
    public Long getUserId() { return userId; }
    public void setUserId(Long userId) { this.userId = userId; }
    public String getName() { return name; }
    public void setName(String name) { this.name = name; }
    public String getKind() { return kind; }
    public void setKind(String kind) { this.kind = kind; }
    public String getDbPath() { return dbPath; }
    public void setDbPath(String dbPath) { this.dbPath = dbPath; }
    public String getCsvPath() { return csvPath; }
    public void setCsvPath(String csvPath) { this.csvPath = csvPath; }
    public Integer getWordCount() { return wordCount; }
    public void setWordCount(Integer wordCount) { this.wordCount = wordCount; }
    public Integer getEnabled() { return enabled; }
    public void setEnabled(Integer enabled) { this.enabled = enabled; }
    public Integer getSortOrder() { return sortOrder; }
    public void setSortOrder(Integer sortOrder) { this.sortOrder = sortOrder; }
    public String getStatus() { return status; }
    public void setStatus(String status) { this.status = status; }
    public String getErrorMsg() { return errorMsg; }
    public void setErrorMsg(String errorMsg) { this.errorMsg = errorMsg; }
    public LocalDateTime getCreatedAt() { return createdAt; }
    public void setCreatedAt(LocalDateTime createdAt) { this.createdAt = createdAt; }
}
