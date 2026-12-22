package com.landfall.worker;

/**
 * media-worker 调用后端内部接口/对象存储收到非成功状态码时抛出的异常；{@link #statusCode()} 供调用方识别 404 世代失效。
 */
public class WorkerHttpException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    private final int statusCode;
    private final String responseBody;

    public WorkerHttpException(int statusCode, String responseBody, String message) {
        super(message);
        this.statusCode = statusCode;
        this.responseBody = responseBody == null ? "" : responseBody;
    }

    public WorkerHttpException(int statusCode, String responseBody) {
        this(
                statusCode,
                responseBody,
                "HTTP " + statusCode + (responseBody == null || responseBody.isBlank() ? "" : ": " + responseBody));
    }

    public int statusCode() {
        return statusCode;
    }

    public String responseBody() {
        return responseBody;
    }

    public boolean isNotFound() {
        return statusCode == 404;
    }
}
