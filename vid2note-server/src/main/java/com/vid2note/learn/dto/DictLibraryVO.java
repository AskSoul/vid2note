package com.vid2note.learn.dto;

/** 词典库条目（设置页）：isDefault=启用中排序最前（查词时最先检索的默认词典） */
public record DictLibraryVO(long id, String name, String kind, long wordCount, boolean enabled,
                            boolean isDefault, String status, String errorMsg) {
}
