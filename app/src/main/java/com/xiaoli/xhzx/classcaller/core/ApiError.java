package com.xiaoli.xhzx.classcaller.core;

/**
 * 业务错误：与 v3 的 {@code ApiError} 对齐。
 *
 * <p>浏览器端数据通道收到的 {@code {ok:false, error, code}} 就由这里翻译出来，
 * {@code code} 用来做特殊处理（例如 {@code duplicate} 会弹「继续叫号」确认框）。
 */
public class ApiError extends RuntimeException {

    public final String code;
    public final int status;

    public ApiError(String message) {
        this(message, "bad_request", 400);
    }

    public ApiError(String message, String code, int status) {
        super(message);
        this.code = code;
        this.status = status;
    }
}
