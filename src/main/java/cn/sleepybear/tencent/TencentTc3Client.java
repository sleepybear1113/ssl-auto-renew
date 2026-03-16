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

/**
 * Tencent Cloud TC3-HMAC-SHA256 generic client.
 * <p>
 * This client is intentionally "generic": it does not hardcode a specific service (SSL/DNSPod/etc).
 * You call {@link #requestJson(String, String, String, String, Map)} with:
 * - service: e.g. "ssl", "dnspod"
 * - host: e.g. "ssl.tencentcloudapi.com"
 * - action: API Action
 * - version: API Version
 * - payload: request body object (will be serialized into JSON)
 * <p>
 * Upgrade route:
 * - Add typed wrappers (e.g. SslService, DnsPodService) on top of this generic client.
 */
public final class TencentTc3Client implements CloudClient {
    private static final DateTimeFormatter DATE_UTC = DateTimeFormatter.ofPattern("yyyy-MM-dd").withZone(ZoneOffset.UTC);

    private final AccountConfig account;
    private final HttpClient http;
    private final int sleepMs;
    private final int maxRetries;

    public TencentTc3Client(AccountConfig account) {
        this.account = Objects.requireNonNull(account, "account");
        this.http = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(10))
                .build();
        if (account.tencent() == null) {
            throw new IllegalArgumentException("Tencent config missing for account: " + account.name());
        }
        this.sleepMs = Math.max(0, account.tencent().apiSleepMs());
        this.maxRetries = Math.max(0, account.tencent().apiMaxRetries());
    }

    @Override
    public AccountConfig account() {
        return account;
    }

    @SuppressWarnings("unchecked")
    public Map<String, Object> requestJson(String service, String host, String action, String version, Map<String, Object> payload)
            throws IOException, InterruptedException {
        Objects.requireNonNull(service, "service");
        Objects.requireNonNull(host, "host");
        Objects.requireNonNull(action, "action");
        Objects.requireNonNull(version, "version");

        Map<String, Object> bodyObj = payload == null ? Map.of() : payload;
        String body = Json.stringify(bodyObj);

        long ts = Instant.now().getEpochSecond();
        String date = DATE_UTC.format(Instant.ofEpochSecond(ts));
        String region = account.tencent().region();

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
                .header("Host", host)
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
            if (sleepMs > 0) {
                Thread.sleep(sleepMs);
            }
            try {
                HttpResponse<String> resp = http.send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
                if (resp.statusCode() / 100 != 2) {
                    throw new IOException("Tencent API HTTP " + resp.statusCode() + ": " + resp.body());
                }
                Object parsed = Json.parse(resp.body());
                if (!(parsed instanceof Map)) {
                    throw new IOException("Unexpected Tencent API JSON: not an object");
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
                if (attempt < maxRetries) continue;
            } catch (InterruptedException ie) {
                lastInterrupted = ie;
                if (attempt < maxRetries) continue;
            }
        }
        if (lastInterrupted != null) throw lastInterrupted;
        throw Objects.requireNonNullElseGet(lastIo, () -> new IOException("Tencent API request failed"));
    }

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

    private static String sha256Hex(String s) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] digest = md.digest(s.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (Exception e) {
            throw new IllegalStateException("SHA-256 not available", e);
        }
    }

    private static byte[] hmacSha256(byte[] key, String msg) {
        return hmacSha256(key, msg.getBytes(StandardCharsets.UTF_8));
    }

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

