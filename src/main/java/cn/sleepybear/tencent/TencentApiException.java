package cn.sleepybear.tencent;

import java.io.Serial;

/**
 * 腾讯云 API 返回的业务异常（对应 {@code Response.Error}）。
 */
public final class TencentApiException extends RuntimeException {
    @Serial
    private static final long serialVersionUID = 1296282972164454134L;

    private final String code;
    private final String requestId;

    /**
     * 创建腾讯云 API 异常。
     *
     * @param code      错误码
     * @param message   错误消息
     * @param requestId 请求 ID
     */
    public TencentApiException(String code, String message, String requestId) {
        super((code == null ? "TencentApiError" : code) + ": " + (message == null ? "" : message)
                + (requestId == null ? "" : " (RequestId=" + requestId + ")"));
        this.code = code;
        this.requestId = requestId;
    }

    /**
     * @return 腾讯云返回的错误码
     */
    public String code() {
        return code;
    }

    /**
     * @return 腾讯云返回的请求 ID
     */
    //noinspection unused
    @SuppressWarnings("unused")
    public String requestId() {
        return requestId;
    }

    /**
     * 判断当前错误是否适合自动重试。
     *
     * @return 网络抖动、内部错误、限流等场景返回 {@code true}
     */
    public boolean isRetryable() {
        if (code == null) return true;
        // Conservative retry set. Add more as needed.
        return code.contains("InternalError")
                || code.contains("RequestLimitExceeded")
                || code.contains("RateLimitExceeded")
                || code.contains("NetworkError")
                || code.contains("FailedOperation.NetworkError");
    }
}

