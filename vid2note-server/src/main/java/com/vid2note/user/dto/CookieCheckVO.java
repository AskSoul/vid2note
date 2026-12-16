package com.vid2note.user.dto;

import java.time.LocalDateTime;

/** Cookie 自检结果：ok=是否有效，msg=结果描述（含失效原因），checkedAt=本次检查时间 */
public record CookieCheckVO(boolean ok, String msg, LocalDateTime checkedAt) {
}
