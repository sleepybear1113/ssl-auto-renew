package cn.sleepybear.tencent;

import cn.sleepybear.cloud.CloudClient;
import cn.sleepybear.config.AccountConfig;
import cn.sleepybear.util.json.Json;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * 腾讯云 TC3-HMAC-SHA256 通用客户端。
 * <p>
 * 该客户端设计为通用的，不硬编码特定服务（如 SSL、DNSPod 等）。
 * 调用者通过 {@link #requestJson(String, String, String, String, Map)} 指定服务名、域名、操作、版本和载荷。
 */
public final class TencentTc3Client implements CloudClient {
    private static final Logger LOG = Logger.getLogger(TencentTc3Client.class.getName());
    private static final DateTimeFormatter DATE_UTC = DateTimeFormatter.ofPattern("yyyy-MM-dd").withZone(ZoneOffset.UTC);

    private final AccountConfig account;
    private final HttpClient http;
    private final int sleepMs;
    private final int maxRetries;

    /**
     * 创建腾讯云 TC3 客户端。
     *
     * @param account 账号配置
     */
    public TencentTc3Client(AccountConfig account) {
        this.account = Objects.requireNonNull(account, "account 不能为空");
        this.http = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(10))
                .build();
        if (account.tencent() == null) {
            throw new IllegalArgumentException("账号 [" + account.name() + "] 缺少腾讯云配置");
        }
        this.sleepMs = Math.max(0, account.tencent().apiSleepMs());
        this.maxRetries = Math.max(0, account.tencent().apiMaxRetries());
    }

    /**
     * 返回当前客户端绑定的账号配置。
     */
    @Override
    public AccountConfig account() {
        return account;
    }

    /**
     * 发送 JSON 格式的腾讯云 TC3 请求。
     *
     * @param service 服务名
     * @param host    请求主机名
     * @param action  API 动作名
     * @param version API 版本
     * @param payload JSON 载荷
     * @return 解析后的响应对象
     * @throws IOException          网络或反序列化失败时抛出
     * @throws InterruptedException 线程中断时抛出
     */
    @SuppressWarnings("unchecked")
    public Map<String, Object> requestJson(String service, String host, String action, String version, Map<String, Object> payload)
            throws IOException, InterruptedException {
        Objects.requireNonNull(service, "service 不能为空");
        Objects.requireNonNull(host, "host 不能为空");
        Objects.requireNonNull(action, "action 不能为空");
        Objects.requireNonNull(version, "version 不能为空");

        Map<String, Object> bodyObj = payload == null ? Map.of() : payload;
        String body = Json.stringify(bodyObj);

        LOG.info("发送腾讯云 API 请求: Service=" + service + ", Action=" + action + ", Payload=" + body);

        long ts = Instant.now().getEpochSecond();
        String date = DATE_UTC.format(Instant.ofEpochSecond(ts));
        String region = account.tencent().region();

        // 构造 TC3 签名规范中要求的 canonical request 与 string to sign。
        String canonicalUri = "/";
        String canonicalQueryString = "";
        String canonicalHeaders = "content-type:application/json; charset=utf-8\n" +
                "host:" + host + "\n";
        String signedHeaders = "content-type;host";
        String hashedRequestPayload = sha256Hex(body);
        String canonicalRequest = "POST\n" +
                canonicalUri + "\n" +
                canonicalQueryString + "\n" +
                canonicalHeaders + "\n" +
                signedHeaders + "\n" +
                hashedRequestPayload;

        String algorithm = "TC3-HMAC-SHA256";
        String credentialScope = date + "/" + service + "/tc3_request";
        String stringToSign = algorithm + "\n" +
                ts + "\n" +
                credentialScope + "\n" +
                sha256Hex(canonicalRequest);

        byte[] secretDate = hmacSha256(("TC3" + account.tencent().secretKey()).getBytes(StandardCharsets.UTF_8), date);
        byte[] secretService = hmacSha256(secretDate, service);
        byte[] secretSigning = hmacSha256(secretService, "tc3_request");
        String signature = HexFormat.of().formatHex(hmacSha256(secretSigning, stringToSign));

        String authorization = algorithm + " " +
                "Credential=" + account.tencent().secretId() + "/" + credentialScope + ", " +
                "SignedHeaders=" + signedHeaders + ", " +
                "Signature=" + signature;

        HttpRequest req = HttpRequest.newBuilder()
                .uri(URI.create("https://" + host))
                .timeout(Duration.ofSeconds(30))
                .header("Content-Type", "application/json; charset=utf-8")
                .header("X-TC-Action", action)
                .header("X-TC-Version", version)
                .header("X-TC-Region", region)
                .header("X-TC-Timestamp", Long.toString(ts))
                .header("Authorization", authorization)
                .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8))
                .build();

        IOException lastIo = null;
        InterruptedException lastInterrupted = null;
        for (int attempt = 0; attempt <= maxRetries; attempt++) {
            if (attempt > 0) {
                LOG.info("正在进行第 " + attempt + " 次重试 (API=" + action + ")...");
            }
            if (sleepMs > 0) {
                // 简单限速，降低突发调用触发限流的概率。
                Thread.sleep(sleepMs);
            }
            try {
                HttpResponse<String> resp = http.send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
                if (resp.statusCode() / 100 != 2) {
                    throw new IOException("腾讯云 API HTTP 错误 " + resp.statusCode() + ": " + resp.body());
                }
                LOG.info("收到腾讯云 API 响应: Action=" + action + ", Body=" + resp.body());
                Object parsed = Json.parse(resp.body());
                if (!(parsed instanceof Map)) {
                    throw new IOException("腾讯云 API 返回的 JSON 格式异常：非对象类型");
                }
                Map<String, Object> root = (Map<String, Object>) parsed;
                Object rsp = root.get("Response");
                if (rsp instanceof Map) {
                    Map<String, Object> response = (Map<String, Object>) rsp;
                    Object err = response.get("Error");
                    if (err instanceof Map) {
                        Map<String, Object> e = (Map<String, Object>) err;
                        String code = String.valueOf(e.get("Code"));
                        String msg = String.valueOf(e.get("Message"));
                        String requestId = String.valueOf(response.get("RequestId"));
                        LOG.warning("腾讯云 API 返回业务错误: Code=" + code + ", Message=" + msg + ", RequestId=" + requestId);
                        TencentApiException tae = new TencentApiException(code, msg, requestId);
                        if (attempt < maxRetries && tae.isRetryable()) {
                            continue;
                        }
                        throw tae;
                    }
                }
                return root;
            } catch (TencentApiException tae) {
                if (attempt < maxRetries && tae.isRetryable()) {
                    continue;
                }
                throw tae;
            } catch (IOException ioe) {
                lastIo = ioe;
                LOG.log(Level.WARNING, "腾讯云 API I/O 错误 (Action=" + action + ")", ioe);
            } catch (InterruptedException ie) {
                lastInterrupted = ie;
                LOG.log(Level.WARNING, "腾讯云 API 请求被中断 (Action=" + action + ")", ie);
            }
        }
        if (lastInterrupted != null) throw lastInterrupted;
        throw Objects.requireNonNullElseGet(lastIo, () -> new IOException("请求腾讯云 API 失败: " + action));
    }

    /**
     * 快速构造键值对对象映射。
     */
    public static Map<String, Object> obj(Object... kv) {
        if (kv == null || kv.length == 0) return Map.of();
        if (kv.length % 2 != 0) throw new IllegalArgumentException("kv length must be even");
        Map<String, Object> m = new LinkedHashMap<>();
        for (int i = 0; i < kv.length; i += 2) {
            Object k = kv[i];
            Object v = kv[i + 1];
            if (!(k instanceof String)) throw new IllegalArgumentException("key must be String");
            m.put((String) k, v);
        }
        return m;
    }

    /**
     * 计算字符串的 SHA-256 十六进制摘要。
     */
    private static String sha256Hex(String s) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] digest = md.digest(s.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (Exception e) {
            throw new IllegalStateException("SHA-256 not available", e);
        }
    }

    /**
     * 计算 HMAC-SHA256 摘要。
     */
    private static byte[] hmacSha256(byte[] key, String msg) {
        return hmacSha256(key, msg.getBytes(StandardCharsets.UTF_8));
    }

    /**
     * 计算二进制消息的 HMAC-SHA256 摘要。
     */
    private static byte[] hmacSha256(byte[] key, byte[] msg) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(key, "HmacSHA256"));
            return mac.doFinal(msg);
        } catch (Exception e) {
            throw new IllegalStateException("HmacSHA256 not available", e);
        }
    }
}

