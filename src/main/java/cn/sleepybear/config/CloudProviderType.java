package cn.sleepybear.config;

/**
 * 云服务商类型。
 * <p>
 * 该枚举会直接出现在配置文件中，因此需要保持兼容性。
 */
public enum CloudProviderType {
    TENCENT,
    ;

    /**
     * 将配置文件中的字符串映射为云服务商枚举值。
     *
     * @param raw 配置中的原始字符串
     * @return 解析得到的服务商类型
     */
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

