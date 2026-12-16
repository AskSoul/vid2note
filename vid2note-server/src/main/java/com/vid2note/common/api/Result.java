package com.vid2note.common.api;

/**
 * 统一响应包装：{code, msg, data}
 * code=0 成功；40101 未登录；40301 越权；42901 限流；40001 参数错误；40401 不存在；40901 冲突；50000 服务错误
 */
public record Result<T>(int code, String msg, T data) {

    public static <T> Result<T> ok(T data) {
        return new Result<>(0, "ok", data);
    }

    public static Result<Void> ok() {
        return new Result<>(0, "ok", null);
    }

    public static <T> Result<T> fail(int code, String msg) {
        return new Result<>(code, msg, null);
    }
}
