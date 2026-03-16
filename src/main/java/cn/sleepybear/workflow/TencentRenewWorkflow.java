package cn.sleepybear.workflow;

import cn.sleepybear.cert.CertInstaller;
import cn.sleepybear.cert.CommandExecutor;
import cn.sleepybear.config.AccountConfig;
import cn.sleepybear.config.AppConfig;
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
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * End-to-end workflow for Tencent Cloud free DV certificates.
 *
 * Flow:
 * - scan local certs
 * - if expiring within threshold -> try renew/apply on Tencent SSL
 * - for DNS validation (DNS): use DNSPod API to create TXT record
 * - poll until issued (10 minutes, every 30 seconds)
 * - download certificate zip, extract Nginx pair
 * - atomic install + reload commands
 */
public final class TencentRenewWorkflow {
    private static final Logger LOG = Logger.getLogger(TencentRenewWorkflow.class.getName());

    private final AppConfig appConfig;

    public TencentRenewWorkflow(AppConfig appConfig) {
        this.appConfig = Objects.requireNonNull(appConfig, "appConfig");
    }

    public void runOnce(AccountConfig account) {
        Objects.requireNonNull(account, "account");
        if (account.tencent() == null) {
            LOG.warning("Tencent config missing, skip account: " + account.name());
            return;
        }

        Set<CertLocalInfo> locals;
        try {
            locals = new CertScanner().scan(account);
        } catch (Exception e) {
            LOG.log(Level.WARNING, "Local scan failed for account: " + account.name(), e);
            return;
        }

        if (locals.isEmpty()) {
            LOG.info("No local certificates found for account: " + account.name());
            return;
        }

        TencentTc3Client tc3 = new TencentTc3Client(account);
        SslService ssl = new SslService(tc3);
        DnsPodService dnsPod = new DnsPodService(tc3);
        CertInstaller installer = new CertInstaller(appConfig.backupDir());

        for (CertLocalInfo local : locals) {
            try {
                handleOne(account, local, ssl, dnsPod, installer);
            } catch (Exception e) {
                LOG.log(Level.WARNING, "Workflow failed for domain=" + local.primaryDomain(), e);
            }
        }
    }

    private void handleOne(
            AccountConfig account,
            CertLocalInfo local,
            SslService ssl,
            DnsPodService dnsPod,
            CertInstaller installer
    ) throws Exception {
        int threshold = appConfig.renewThresholdDays();
        long daysLeft = ChronoUnit.DAYS.between(Instant.now(), local.notAfter());
        if (daysLeft > threshold) {
            return;
        }

        String domain = local.primaryDomain();
        LOG.info("Domain expiring soon (" + daysLeft + "d <= " + threshold + "d), start renew: " + domain);

        String oldCertId = findLatestIssuedCertIdByDomain(ssl, domain).orElse(null);

        String dvAuthMethod = account.tencent().dvAuthMethod();
        if (dvAuthMethod == null || dvAuthMethod.isBlank()) dvAuthMethod = "DNS";

        String certId = extractString(extractResponse(ssl.applyCertificate(domain, dvAuthMethod, oldCertId)), "CertificateId");
        if (certId == null || certId.isBlank()) {
            throw new IOException("ApplyCertificate returned empty CertificateId for domain=" + domain);
        }
        LOG.info("ApplyCertificate ok: domain=" + domain + " certId=" + certId);

        if ("DNS".equalsIgnoreCase(dvAuthMethod)) {
            ensureDnsTxtRecord(account, ssl, dnsPod, certId);
        } else if ("DNS_AUTO".equalsIgnoreCase(dvAuthMethod)) {
            // Tencent will attempt to create records automatically (domain must be hosted in Tencent DNS).
        } else {
            throw new IllegalArgumentException("Unsupported dvAuthMethod for auto mode: " + dvAuthMethod + " (domain=" + domain + ")");
        }

        // Some flows require explicit trigger. Ignore unsupported errors.
        try {
            ssl.completeCertificate(certId);
        } catch (TencentApiException ignored) {
        }

        waitUntilIssued(ssl, certId, Duration.ofMinutes(10), Duration.ofSeconds(30));
        LOG.info("Certificate issued: certId=" + certId);

        Path zip = downloadZipToTemp(ssl, certId);
        ExtractedPair pair = extractNginxPair(zip);
        if (pair == null) {
            throw new IOException("Cannot find cert/key in downloaded zip: " + zip);
        }

        installer.install(pair.certFile, pair.keyFile, local.certPath(), local.keyPath());
        LOG.info("Installed new cert: " + local.certPath() + " / " + local.keyPath());

        reload(account);
    }

    private Optional<String> findLatestIssuedCertIdByDomain(SslService ssl, String domain) {
        try {
            Map<String, Object> root = ssl.describeCertificates(domain, List.of(1), 0, 50); // 1=已通过
            Map<String, Object> resp = extractResponse(root);
            Object list = resp.get("Certificates");
            if (!(list instanceof List)) {
                // Some accounts may return "Certificates" or "Certificates" absent; fall back to empty.
                return Optional.empty();
            }
            @SuppressWarnings("unchecked")
            List<Map<String, Object>> items = (List<Map<String, Object>>) list;
            return items.stream()
                    .filter(m -> domain.equalsIgnoreCase(extractString(m, "Domain")))
                    .max(Comparator.comparing(m -> extractString(m, "CertEndTime"), Comparator.nullsLast(String::compareTo)))
                    .map(m -> extractString(m, "CertificateId"));
        } catch (Exception e) {
            return Optional.empty();
        }
    }

    private void ensureDnsTxtRecord(AccountConfig account, SslService ssl, DnsPodService dnsPod, String certId)
            throws IOException, InterruptedException {
        String dnspodDomain = account.tencent().dnspodDomain();
        if (dnspodDomain == null || dnspodDomain.isBlank()) {
            throw new IllegalArgumentException("dvAuthMethod=DNS requires account.<name>.tencent.dnspod.domain");
        }

        Map<String, Object> resp = extractResponse(ssl.describeCertificate(certId));
        Map<String, Object> dv = asMap(resp.get("DvAuthDetail"));
        if (dv == null) {
            throw new IOException("DescribeCertificate missing DvAuthDetail for certId=" + certId);
        }

        String sub = extractString(dv, "DvAuthKeySubDomain");
        if (sub == null || sub.isBlank()) {
            String key = extractString(dv, "DvAuthKey");
            sub = key == null ? null : key.split("\\.", 2)[0];
        }
        String value = extractString(dv, "DvAuthValue");
        if (sub == null || sub.isBlank() || value == null || value.isBlank()) {
            throw new IOException("Invalid DvAuthDetail (sub/value empty) for certId=" + certId);
        }

        if (account.tencent().deleteOldTxt()) {
            deleteExistingTxt(dnsPod, dnspodDomain, sub);
        }

        // If already exists with same value, skip creation.
        if (existsTxtWithValue(dnsPod, dnspodDomain, sub, value)) {
            LOG.info("DNS TXT already exists, skip create: " + sub + "." + dnspodDomain);
            return;
        }

        dnsPod.createRecord(dnspodDomain, sub, "TXT", account.tencent().recordLine(), value, account.tencent().recordTtl());
        LOG.info("DNS TXT created: " + sub + "." + dnspodDomain);
    }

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

    private void waitUntilIssued(SslService ssl, String certId, Duration maxWait, Duration interval)
            throws IOException, InterruptedException {
        long deadline = System.currentTimeMillis() + maxWait.toMillis();
        while (System.currentTimeMillis() < deadline) {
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
                if (allIssued) return;
            }
            Thread.sleep(interval.toMillis());
        }
        throw new IOException("Timeout waiting for certificate issuance: " + certId);
    }

    private Path downloadZipToTemp(SslService ssl, String certId) throws IOException, InterruptedException {
        Map<String, Object> resp = extractResponse(ssl.downloadCertificate(certId));
        String content = extractString(resp, "Content");
        if (content == null || content.isBlank()) {
            throw new IOException("DownloadCertificate returned empty Content for certId=" + certId);
        }
        byte[] zip = Base64.getDecoder().decode(content);
        Path dir = Files.createTempDirectory("ssl-auto-renew-" + UUID.randomUUID());
        Path out = dir.resolve("cert.zip");
        Files.write(out, zip);
        return out;
    }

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

        // Prefer Nginx folder.
        Path cert = findFirst(extracted, p -> p.toString().toLowerCase().contains("nginx") && p.toString().toLowerCase().endsWith(".crt"));
        Path key = findFirst(extracted, p -> p.toString().toLowerCase().contains("nginx") && p.toString().toLowerCase().endsWith(".key"));
        if (cert == null || key == null) {
            // Fallback: any crt + key.
            cert = findFirst(extracted, p -> p.toString().toLowerCase().endsWith(".crt") || p.toString().toLowerCase().endsWith(".pem"));
            key = findFirst(extracted, p -> p.toString().toLowerCase().endsWith(".key"));
        }
        if (cert == null || key == null) return null;
        return new ExtractedPair(cert, key);
    }

    private interface PathPredicate {
        boolean test(Path p);
    }

    private Path findFirst(List<Path> paths, PathPredicate pred) {
        for (Path p : paths) {
            if (pred.test(p)) return p;
        }
        return null;
    }

    private void reload(AccountConfig account) {
        for (String cmd : account.reloadCommands()) {
            runReload(cmd);
        }
        if (appConfig.globalReloadCommand() != null && !appConfig.globalReloadCommand().isBlank()) {
            runReload(appConfig.globalReloadCommand());
        }
    }

    private void runReload(String cmd) {
        try {
            CommandExecutor.Result r = CommandExecutor.run(cmd, Duration.ofSeconds(60));
            if (r.exitCode != 0) {
                LOG.warning("Reload command failed (exitCode=" + r.exitCode + "): " + cmd + "\n" + r.stderr);
            } else {
                LOG.info("Reload command ok: " + cmd);
            }
        } catch (Exception e) {
            LOG.log(Level.WARNING, "Reload command error: " + cmd, e);
        }
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> extractResponse(Map<String, Object> root) {
        Object r = root.get("Response");
        if (r instanceof Map) return (Map<String, Object>) r;
        return root;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> asMap(Object o) {
        if (o instanceof Map) return (Map<String, Object>) o;
        return null;
    }

    private static String extractString(Map<String, Object> m, String key) {
        Object v = m.get(key);
        return v == null ? null : String.valueOf(v);
    }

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

    private static final class ExtractedPair {
        final Path certFile;
        final Path keyFile;

        ExtractedPair(Path certFile, Path keyFile) {
            this.certFile = certFile;
            this.keyFile = keyFile;
        }
    }
}

