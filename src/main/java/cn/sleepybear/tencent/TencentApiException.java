package cn.sleepybear.tencent;

import java.io.Serial;

/**
 * Tencent Cloud API error (Response.Error).
 */
public final class TencentApiException extends RuntimeException {
    @Serial
    private static final long serialVersionUID = 1296282972164454134L;

    private final String code;
    private final String requestId;

    public TencentApiException(String code, String message, String requestId) {
        super((code == null ? "TencentApiError" : code) + ": " + (message == null ? "" : message)
                + (requestId == null ? "" : " (RequestId=" + requestId + ")"));
        this.code = code;
        this.requestId = requestId;
    }

    public String code() {
        return code;
    }

    public String requestId() {
        return requestId;
    }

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

