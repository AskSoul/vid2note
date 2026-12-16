package com.vid2note.common.exception;

import com.vid2note.common.api.ResultCode;

public class BizException extends RuntimeException {

    private final int code;

    public BizException(int code, String msg) {
        super(msg);
        this.code = code;
    }

    public BizException(String msg) {
        this(ResultCode.BAD_REQUEST, msg);
    }

    public static BizException unauthorized(String msg) {
        return new BizException(ResultCode.UNAUTHORIZED, msg);
    }

    public static BizException forbidden(String msg) {
        return new BizException(ResultCode.FORBIDDEN, msg);
    }

    public static BizException notFound(String msg) {
        return new BizException(ResultCode.NOT_FOUND, msg);
    }

    public static BizException rateLimited(String msg) {
        return new BizException(ResultCode.RATE_LIMITED, msg);
    }

    public static BizException badRequest(String msg) {
        return new BizException(ResultCode.BAD_REQUEST, msg);
    }

    public int getCode() {
        return code;
    }
}
