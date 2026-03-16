package cn.sleepybear.config;

/**
 * Cloud provider type.
 * <p>
 * Keep this enum stable because it is referenced from configuration.
 * Add new providers here as the project grows (e.g. ALIYUN).
 */
public enum CloudProviderType {
    TENCENT,
    ;

    public static CloudProviderType fromConfig(String raw) {
        if (raw == null || raw.isBlank()) {
            throw new IllegalArgumentException("provider is blank");
        }
        String v = raw.trim().toLowerCase();
        if ("tencent".equals(v) || "tencentcloud".equals(v) || "qcloud".equals(v)) {
            return TENCENT;
        }
        throw new IllegalArgumentException("Unsupported provider: " + raw);
    }
}

