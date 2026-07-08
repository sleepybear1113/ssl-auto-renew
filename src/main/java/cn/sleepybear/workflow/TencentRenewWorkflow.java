package cn.sleepybear.workflow;

import cn.sleepybear.cert.CertInstaller;
import cn.sleepybear.cert.CommandExecutor;
import cn.sleepybear.config.AccountConfig;
import cn.sleepybear.config.AppConfig;
import cn.sleepybear.config.CertificateToggleStore;
import cn.sleepybear.scanner.CertLocalInfo;
import cn.sleepybear.scanner.CertScanner;
import cn.sleepybear.tencent.DnsPodService;
import cn.sleepybear.tencent.SslService;
import cn.sleepybear.tencent.TencentApiException;
import cn.sleepybear.tencent.TencentTc3Client;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * 腾讯云免费 DV 证书自动续期端到端工作流。
 * <p>
 * 流程：
 * - 扫描本地证书
 * - 如果证书即将在阈值内过期 -> 尝试在腾讯云 SSL 平台续期/申请
 * - 对于 DNS 验证（DNS）：使用 DNSPod API 创建 TXT 记录
 * - 轮询直到证书签发（最长等待 10 分钟，每 30 秒查询一次）
 * - 下载证书压缩包，提取 Nginx 格式的证书对（crt + key）
 * - 原子化安装并执行重载命令
 */
public final class TencentRenewWorkflow {
    private static final Logger LOG = Logger.getLogger(TencentRenewWorkflow.class.getName());

    private final AppConfig appConfig;
    private final CertificateToggleStore toggleStore;

    /**
     * 创建腾讯云证书续期工作流。
     *
     * @param appConfig   应用配置
     * @param toggleStore 证书续期开关存储
     */
    public TencentRenewWorkflow(AppConfig appConfig, CertificateToggleStore toggleStore) {
        this.appConfig = Objects.requireNonNull(appConfig, "appConfig 不能为空");
        this.toggleStore = Objects.requireNonNull(toggleStore, "toggleStore 不能为空");
    }

    /**
     * 为指定的账号运行一次续期流程。
     *
     * @param account 账号配置
     */
    public void runOnce(AccountConfig account) {
        Objects.requireNonNull(account, "account 不能为空");
        LOG.info("开始处理账号: " + account.name());
        if (account.tencent() == null) {
            LOG.warning("腾讯云配置缺失，跳过账号: " + account.name());
            return;
        }

        Set<CertLocalInfo> locals;
        try {
            LOG.info("正在扫描账号 [" + account.name() + "] 的本地证书...");
            locals = new CertScanner().scan(account);
        } catch (Exception e) {
            LOG.log(Level.WARNING, "账号 [" + account.name() + "] 的本地扫描失败", e);
            return;
        }

        if (locals.isEmpty()) {
            LOG.info("账号 [" + account.name() + "] 未找到本地证书配置");
            return;
        }

        List<CertLocalInfo> certItems = locals.stream()
                .sorted(Comparator.comparing(CertLocalInfo::primaryDomain, String.CASE_INSENSITIVE_ORDER)
                        .thenComparing(local -> local.certPath().toString(), String.CASE_INSENSITIVE_ORDER))
                .toList();

        LOG.info("账号 [" + account.name() + "] 扫描完成，共找到 " + certItems.size() + " 个证书项");

        // 每个账号只创建一组腾讯云 API 客户端，避免在单次扫描中重复初始化 HTTP 资源。
        TencentTc3Client tc3 = new TencentTc3Client(account);
        SslService ssl = new SslService(tc3);
        DnsPodService dnsPod = new DnsPodService(tc3);
        CertInstaller installer = new CertInstaller(appConfig.backupDir());

        boolean installedAny = false;
        try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
            List<Future<Boolean>> futures = new ArrayList<>(certItems.size());
            for (CertLocalInfo local : certItems) {
                futures.add(executor.submit(() -> {
                    try {
                        return handleOne(account, local, ssl, dnsPod, installer);
                    } catch (Exception e) {
                        LOG.log(Level.WARNING, "域名 [" + local.primaryDomain() + "] 的自动续期流程失败", e);
                        return false;
                    }
                }));
            }
            installedAny = waitForCompletion(account.name(), futures);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("等待账号 [" + account.name() + "] 的并行续期任务完成时被中断", e);
        }

        if (installedAny) {
            reload(account);
        }
        LOG.info("账号 [" + account.name() + "] 处理完成");
    }

    /**
     * 处理单个证书项的续期逻辑。
     *
     * @param account   账号配置
     * @param local     本地证书信息
     * @param ssl       SSL 服务
     * @param dnsPod    DNSPod 服务
     * @param installer 证书安装器
     * @throws Exception 处理过程中的异常
     */
    private boolean handleOne(
            AccountConfig account,
            CertLocalInfo local,
            SslService ssl,
            DnsPodService dnsPod,
            CertInstaller installer
    ) throws Exception {
        if (!toggleStore.isEnabled(account.name(), local.certPath())) {
            LOG.info("证书已关闭自动续期，跳过: 账号=" + account.name() + ", 域名=" + local.primaryDomain() + ", 路径=" + local.certPath());
            return false;
        }

        int threshold = appConfig.renewThresholdDays();
        long daysLeft = ChronoUnit.DAYS.between(Instant.now(), local.notAfter());
        if (daysLeft > threshold) {
            LOG.info("域名 [" + local.primaryDomain() + "] 有效期充足 (" + daysLeft + "天 > " + threshold + "天)，无需更新");
            return false;
        }

        String domain = local.primaryDomain();
        LOG.info("域名 [" + domain + "] 即将过期 (" + daysLeft + "天 <= 阈值 " + threshold + "天)，开始续期流程...");

        LOG.info("正在查询腾讯云上域名 [" + domain + "] 已签发的最新证书...");
        Map<String, Object> latestCert = findLatestIssuedCertByDomain(ssl, domain).orElse(null);
        String oldCertId = latestCert == null ? null : extractString(latestCert, "CertificateId");
        if (latestCert != null) {
            String endTimeStr = extractString(latestCert, "CertEndTime");
            Instant endTime = parseTencentTime(endTimeStr);
            long remoteDaysLeft = ChronoUnit.DAYS.between(Instant.now(), endTime);
            if (remoteDaysLeft > threshold) {
                LOG.info("腾讯云上已存在有效的证书: certId=" + oldCertId + " (剩余 " + remoteDaysLeft + "天 > 阈值 " + threshold + "天)，跳过申请，直接下载安装。");
                downloadAndInstall(ssl, oldCertId, local, installer);
                return true;
            }
        }

        String dvAuthMethod = account.tencent().dvAuthMethod();
        if (dvAuthMethod == null || dvAuthMethod.isBlank()) dvAuthMethod = "DNS";

        LOG.info("正在申请新证书: 域名=" + domain + ", 验证方式=" + dvAuthMethod);
        String certId = extractString(extractResponse(ssl.applyCertificate(domain, dvAuthMethod, oldCertId)), "CertificateId");
        if (certId == null || certId.isBlank()) {
            throw new IOException("申请证书失败：域名=" + domain + "，API 返回的 CertificateId 为空");
        }
        LOG.info("证书申请提交成功: 域名=" + domain + ", 证书ID=" + certId);

        if ("DNS".equalsIgnoreCase(dvAuthMethod)) {
            LOG.info("正在处理 DNS 验证...");
            ensureDnsTxtRecord(account, ssl, dnsPod, certId);
        } else if ("DNS_AUTO".equalsIgnoreCase(dvAuthMethod)) {
            LOG.info("使用 DNS_AUTO 验证，等待腾讯云自动处理 DNS 记录...");
        } else {
            throw new IllegalArgumentException("自动模式不支持的验证方式: " + dvAuthMethod + " (域名=" + domain + ")");
        }

        // 某些流程可能需要显式触发验证。
        try {
            ssl.completeCertificate(certId);
        } catch (TencentApiException ignored) {
            // 忽略不支持该操作的错误
        }

        LOG.info("等待证书签发 (预计需要几分钟)...");
        waitUntilIssued(ssl, certId, Duration.ofMinutes(10), Duration.ofSeconds(30));
        LOG.info("证书签发成功: 证书ID=" + certId);

        downloadAndInstall(ssl, certId, local, installer);
        return true;
    }

    /**
     * 下载腾讯云证书并安装到本地目标路径。
     */
    private void downloadAndInstall(
            SslService ssl,
            String certId,
            CertLocalInfo local,
            CertInstaller installer
    ) throws Exception {
        LOG.info("正在下载证书压缩包: certId=" + certId);
        Path zip = downloadZipToTemp(ssl, certId);
        LOG.info("正在从压缩包中提取 Nginx 格式证书对...");
        ExtractedPair pair = extractNginxPair(zip);
        if (pair == null) {
            throw new IOException("在下载的压缩包中找不到证书或私钥文件: " + zip);
        }

        LOG.info("正在安装证书: " + local.certPath() + "，私钥: " + local.keyPath());
        installer.install(pair.certFile, pair.keyFile, local.certPath(), local.keyPath());
        LOG.info("证书安装成功");
    }

    /**
     * 等待账号下所有并行证书任务完成，并汇总是否有证书被更新。
     */
    private boolean waitForCompletion(String accountName, List<Future<Boolean>> futures) throws InterruptedException {
        boolean installedAny = false;
        for (Future<Boolean> future : futures) {
            try {
                installedAny |= future.get();
            } catch (ExecutionException e) {
                LOG.log(Level.WARNING, "账号 [" + accountName + "] 的并行续期任务异常结束", e.getCause());
            }
        }
        return installedAny;
    }

    /**
     * 在腾讯云 SSL 列表中查找指定域名的最新已签发证书。
     */
    private Optional<Map<String, Object>> findLatestIssuedCertByDomain(SslService ssl, String domain) {
        try {
            Map<String, Object> root = ssl.describeCertificates(domain, List.of(1), 0, 50); // 1=已通过
            Map<String, Object> resp = extractResponse(root);
            Object list = resp.get("Certificates");
            if (!(list instanceof List)) {
                return Optional.empty();
            }
            @SuppressWarnings("unchecked")
            List<Map<String, Object>> items = (List<Map<String, Object>>) list;
            return items.stream()
                    .filter(m -> domain.equalsIgnoreCase(extractString(m, "Domain")))
                    .max(Comparator.comparing(m -> extractString(m, "CertEndTime"), Comparator.nullsLast(String::compareTo)));
        } catch (Exception e) {
            LOG.log(Level.WARNING, "查询腾讯云证书列表出错 (域名=" + domain + ")", e);
            return Optional.empty();
        }
    }

    /**
     * 解析腾讯云 API 返回的时间字符串 (北京时间)。
     */
    private Instant parseTencentTime(String s) {
        if (s == null || s.isBlank()) return Instant.MIN;
        try {
            return LocalDateTime.parse(s, DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss"))
                    .atZone(ZoneId.of("Asia/Shanghai"))
                    .toInstant();
        } catch (Exception e) {
            LOG.warning("解析时间字符串失败: " + s);
            return Instant.MIN;
        }
    }

    /**
     * 根据腾讯云返回的验证信息创建或复用 DNS TXT 记录。
     */
    private void ensureDnsTxtRecord(AccountConfig account, SslService ssl, DnsPodService dnsPod, String certId)
            throws IOException, InterruptedException {
        String dnspodDomain = account.tencent().dnspodDomain();
        if (dnspodDomain == null || dnspodDomain.isBlank()) {
            throw new IllegalArgumentException("验证方式为 DNS 时，需要在配置文件中指定账号下的 tencent.dnspod.domain");
        }

        LOG.info("正在获取证书 [" + certId + "] 的 DNS 验证详情...");
        Map<String, Object> resp = extractResponse(ssl.describeCertificate(certId));
        Map<String, Object> dv = asMap(resp.get("DvAuthDetail"));
        if (dv == null) {
            throw new IOException("DescribeCertificate 返回的 DvAuthDetail 为空，证书ID=" + certId);
        }

        String sub = extractString(dv, "DvAuthKeySubDomain");
        if (sub == null || sub.isBlank()) {
            String key = extractString(dv, "DvAuthKey");
            sub = key == null ? null : key.split("\\.", 2)[0];
        }
        String value = extractString(dv, "DvAuthValue");
        if (sub == null || sub.isBlank() || value == null || value.isBlank()) {
            throw new IOException("DNS 验证信息不完整 (子域名或记录值为空)，证书ID=" + certId);
        }

        if (account.tencent().deleteOldTxt()) {
            LOG.info("正在清理旧的 DNS TXT 记录: " + sub + "." + dnspodDomain);
            deleteExistingTxt(dnsPod, dnspodDomain, sub);
        }

        // 如果已存在相同值的记录，则跳过创建。
        if (existsTxtWithValue(dnsPod, dnspodDomain, sub, value)) {
            LOG.info("DNS TXT 记录已存在且值匹配，无需重新创建: " + sub + "." + dnspodDomain);
            return;
        }

        LOG.info("正在创建 DNS TXT 记录: " + sub + "." + dnspodDomain + " -> " + value);
        dnsPod.createRecord(dnspodDomain, sub, "TXT", account.tencent().recordLine(), value, account.tencent().recordTtl());
        LOG.info("DNS TXT 记录创建成功");
    }

    /**
     * 判断目标 TXT 记录是否已经存在且值完全匹配。
     */
    private boolean existsTxtWithValue(DnsPodService dnsPod, String domain, String sub, String expectedValue)
            throws IOException, InterruptedException {
        Map<String, Object> resp = extractResponse(dnsPod.describeRecordList(domain, sub, "TXT", 0, 3000));
        Object list = resp.get("RecordList");
        if (!(list instanceof List)) return false;
        for (Object o : (List<?>) list) {
            Map<String, Object> m = asMap(o);
            if (m == null) continue;
            String v = extractString(m, "Value");
            if (expectedValue.equals(v)) return true;
        }
        return false;
    }

    /**
     * 删除已有的同名 TXT 记录，为新的 DNS 验证记录让位。
     */
    private void deleteExistingTxt(DnsPodService dnsPod, String domain, String sub) throws IOException, InterruptedException {
        Map<String, Object> resp = extractResponse(dnsPod.describeRecordList(domain, sub, "TXT", 0, 3000));
        Object list = resp.get("RecordList");
        if (!(list instanceof List)) return;
        for (Object o : (List<?>) list) {
            Map<String, Object> m = asMap(o);
            if (m == null) continue;
            int id = extractInt(m, "RecordId", -1);
            if (id > 0) {
                dnsPod.deleteRecord(domain, id);
            }
        }
    }

    /**
     * 轮询证书签发状态，直到全部域名验证通过或超时。
     */
    private void waitUntilIssued(SslService ssl, String certId, Duration maxWait, Duration interval)
            throws IOException, InterruptedException {
        long deadline = System.currentTimeMillis() + maxWait.toMillis();
        while (System.currentTimeMillis() < deadline) {
            LOG.info("正在检查证书签发状态...");
            Map<String, Object> resp = extractResponse(ssl.checkDomainVerification(certId));
            Object vr = resp.get("VerificationResults");
            if (vr instanceof List) {
                boolean allIssued = true;
                for (Object o : (List<?>) vr) {
                    Map<String, Object> m = asMap(o);
                    if (m == null) continue;
                    Object issued = m.get("Issued");
                    if (!(issued instanceof Boolean) || !((Boolean) issued)) {
                        allIssued = false;
                        break;
                    }
                }
                if (allIssued) {
                    LOG.info("所有域名验证已通过");
                    return;
                }
            }
            LOG.info("证书尚未签发，等待 " + interval.toSeconds() + " 秒后重试...");
            TimeUnit.MILLISECONDS.sleep(interval.toMillis());
        }
        throw new IOException("等待证书签发超时: 证书ID=" + certId);
    }

    /**
     * 下载腾讯云返回的 base64 编码 ZIP 包并写入临时文件。
     */
    private Path downloadZipToTemp(SslService ssl, String certId) throws IOException, InterruptedException {
        Map<String, Object> resp = extractResponse(ssl.downloadCertificate(certId));
        String content = extractString(resp, "Content");
        if (content == null || content.isBlank()) {
            throw new IOException("下载证书失败：API 返回的 Content 为空，证书ID=" + certId);
        }
        byte[] zip = Base64.getDecoder().decode(content);
        Path dir = Files.createTempDirectory("ssl-auto-renew-" + UUID.randomUUID());
        Path out = dir.resolve("cert.zip");
        Files.write(out, zip);
        return out;
    }

    /**
     * 从 ZIP 包中提取 Nginx 证书和私钥文件。
     */
    private ExtractedPair extractNginxPair(Path zipFile) throws IOException {
        Path dir = zipFile.getParent().resolve("unzipped");
        Files.createDirectories(dir);

        List<Path> extracted = new ArrayList<>();
        try (ZipInputStream zin = new ZipInputStream(Files.newInputStream(zipFile), StandardCharsets.UTF_8)) {
            ZipEntry e;
            while ((e = zin.getNextEntry()) != null) {
                if (e.isDirectory()) continue;
                String name = e.getName().replace('\\', '/');
                Path out = dir.resolve(name).normalize();
                if (!out.startsWith(dir)) continue;
                Files.createDirectories(out.getParent());
                Files.copy(zin, out, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                extracted.add(out);
            }
        }

        // 优先选择 Nginx 文件夹下的文件，避免误选 Apache 或 IIS 版本。
        Path cert = findFirst(extracted, p -> p.toString().toLowerCase().contains("nginx") && p.toString().toLowerCase().endsWith(".crt"));
        Path key = findFirst(extracted, p -> p.toString().toLowerCase().contains("nginx") && p.toString().toLowerCase().endsWith(".key"));
        if (cert == null || key == null) {
            // 退而求其次：任何 crt/pem + key 文件
            cert = findFirst(extracted, p -> p.toString().toLowerCase().endsWith(".crt") || p.toString().toLowerCase().endsWith(".pem"));
            key = findFirst(extracted, p -> p.toString().toLowerCase().endsWith(".key"));
        }
        if (cert == null || key == null) return null;
        return new ExtractedPair(cert, key);
    }

    private interface PathPredicate {
        boolean test(Path p);
    }

    /**
     * 在路径列表中查找首个满足条件的文件。
     */
    private Path findFirst(List<Path> paths, PathPredicate pred) {
        for (Path p : paths) {
            if (pred.test(p)) return p;
        }
        return null;
    }

    /**
     * 重载 Web 服务器配置。
     */
    private void reload(AccountConfig account) {
        LOG.info("正在执行服务重载命令...");
        for (String cmd : account.reloadCommands()) {
            runReload(cmd);
        }
        if (appConfig.globalReloadCommand() != null && !appConfig.globalReloadCommand().isBlank()) {
            runReload(appConfig.globalReloadCommand());
        }
    }

    /**
     * 执行单条服务重载命令。
     */
    private void runReload(String cmd) {
        try {
            LOG.info("执行命令: " + cmd);
            CommandExecutor.Result r = CommandExecutor.run(cmd, Duration.ofSeconds(60));
            if (r.exitCode() != 0) {
                LOG.warning("命令执行失败 (exitCode=" + r.exitCode() + "): " + cmd + "\n" + r.stderr());
            } else {
                LOG.info("命令执行成功: " + cmd);
            }
        } catch (Exception e) {
            LOG.log(Level.WARNING, "执行命令出错: " + cmd, e);
        }
    }

    @SuppressWarnings("unchecked")
    /**
     * 提取腾讯云响应中的 {@code Response} 节点。
     */
    private static Map<String, Object> extractResponse(Map<String, Object> root) {
        Object r = root.get("Response");
        if (r instanceof Map) return (Map<String, Object>) r;
        return root;
    }

    @SuppressWarnings("unchecked")
    /**
     * 将对象安全转换为映射。
     */
    private static Map<String, Object> asMap(Object o) {
        if (o instanceof Map) return (Map<String, Object>) o;
        return null;
    }

    /**
     * 从映射中读取字符串值。
     */
    private static String extractString(Map<String, Object> m, String key) {
        Object v = m.get(key);
        return v == null ? null : String.valueOf(v);
    }

    /**
     * 从映射中读取整型值，失败时返回默认值。
     */
    private static int extractInt(Map<String, Object> m, String key, int def) {
        Object v = m.get(key);
        if (v instanceof Number) return ((Number) v).intValue();
        if (v instanceof String) {
            try {
                return Integer.parseInt((String) v);
            } catch (NumberFormatException ignored) {
            }
        }
        return def;
    }

    /**
     * 解压得到的证书与私钥文件对。
     */
    private record ExtractedPair(Path certFile, Path keyFile) {
    }
}
