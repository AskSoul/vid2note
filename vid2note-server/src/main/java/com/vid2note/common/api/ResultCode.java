package com.vid2note.common.api;

public final class ResultCode {

    private ResultCode() {
    }

    public static final int OK = 0;
    public static final int BAD_REQUEST = 40001;
    public static final int UNAUTHORIZED = 40101;
    public static final int FORBIDDEN = 40301;
    public static final int NOT_FOUND = 40401;
    public static final int CONFLICT = 40901;
    public static final int RATE_LIMITED = 42901;
    public static final int SERVER_ERROR = 50000;
}
