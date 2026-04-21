package cn.sleepybear.scanner;

import cn.sleepybear.config.AccountConfig;

import javax.security.auth.x500.X500Principal;
import java.io.BufferedInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.cert.CertificateException;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.time.Instant;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * 证书扫描器，负责递归扫描本地文件系统中的证书文件，并将其与私钥文件配对。
 */
public final class CertScanner {
    private static final Logger LOG = Logger.getLogger(CertScanner.class.getName());

    /**
     * 扫描账号配置中指定的路径。
     *
     * @param account 账号配置
     * @return 扫描到的证书信息集合
     * @throws IOException 如果扫描过程中发生 I/O 错误
     */
    public Set<CertLocalInfo> scan(AccountConfig account) throws IOException {
        Objects.requireNonNull(account, "account 不能为空");
        Set<Path> certFiles = new HashSet<>();
        Set<Path> keyFiles = new HashSet<>();

        for (Path root : account.scanPaths()) {
            if (root == null) continue;
            if (!Files.exists(root)) {
                LOG.warning("扫描路径不存在: " + root);
                continue;
            }
            if (!Files.isReadable(root)) {
                LOG.warning("扫描路径不可读: " + root);
                continue;
            }
            LOG.info("正在扫描目录: " + root);
            Files.walkFileTree(root, new SimpleFileVisitor<>() {
                @Override
                public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
                    String name = file.getFileName().toString().toLowerCase(Locale.ROOT);
                    if (name.endsWith(".crt") || name.endsWith(".pem") || name.endsWith(".cer")) {
                        certFiles.add(file);
                    } else if (name.endsWith(".key")) {
                        keyFiles.add(file);
                    }
                    return FileVisitResult.CONTINUE;
                }
            });
        }

        LOG.info("扫描完成。共找到 " + certFiles.size() + " 个证书文件和 " + keyFiles.size() + " 个私钥文件。");

        Map<String, Path> keysByBase = new HashMap<>();
        Map<String, Path> keysByNormalized = new HashMap<>();
        for (Path k : keyFiles) {
            // 同时保留原始文件名前缀与归一化前缀，兼容 bundle/nginx 等后缀形式。
            String base = baseName(k);
            keysByBase.put(base, k);
            String norm = normalizeBase(base);
            keysByNormalized.putIfAbsent(norm, k);
        }

        Set<CertLocalInfo> out = new HashSet<>();
        for (Path certPath : certFiles) {
            String base = baseName(certPath);
            Path keyPath = keysByBase.get(base);
            if (keyPath == null) {
                String norm = normalizeBase(base);
                keyPath = keysByNormalized.get(norm);
            }
            if (keyPath == null) {
                LOG.warning("未找到与证书匹配的 .key 文件: " + certPath);
                continue;
            }

            if (!Files.isReadable(certPath)) {
                LOG.warning("证书文件不可读: " + certPath);
                continue;
            }
            if (!Files.isReadable(keyPath)) {
                LOG.warning("私钥文件不可读: " + keyPath);
                continue;
            }

            try {
                X509Certificate cert = readX509(certPath);
                String commonName = extractRfc2253Cn(cert.getSubjectX500Principal() == null
                        ? ""
                        : cert.getSubjectX500Principal().getName(X500Principal.RFC2253));
                List<String> sanDomains = extractSubjectAlternativeDomains(cert);
                String domain = commonName;
                if (domain == null || domain.isBlank()) {
                    domain = sanDomains.isEmpty() ? null : sanDomains.getFirst();
                }
                if (domain == null || domain.isBlank()) {
                    LOG.warning("无法从证书中提取域名: " + certPath);
                    continue;
                }
                Instant notBefore = cert.getNotBefore().toInstant();
                Instant notAfter = cert.getNotAfter().toInstant();
                String subjectDn = cert.getSubjectX500Principal() == null ? "" : cert.getSubjectX500Principal().getName(X500Principal.RFC2253);
                String issuerDn = cert.getIssuerX500Principal() == null ? "" : cert.getIssuerX500Principal().getName(X500Principal.RFC2253);
                CertLocalInfo info = new CertLocalInfo(
                        account.name(),
                        certPath.getFileName().toString(),
                        domain,
                        commonName,
                        sanDomains,
                        subjectDn,
                        issuerDn,
                        notBefore,
                        notAfter,
                        certPath.toAbsolutePath().normalize(),
                        keyPath.toAbsolutePath().normalize()
                );
                out.add(info);
                LOG.info("已成功配对证书: 域名=" + domain + ", 到期时间=" + notAfter + ", 证书=" + certPath + ", 私钥=" + keyPath);
            } catch (CertificateException ce) {
                LOG.log(Level.WARNING, "无效的证书文件，已跳过: " + certPath, ce);
            } catch (Exception e) {
                LOG.log(Level.WARNING, "读取证书文件失败，已跳过: " + certPath, e);
            }
        }

        return out;
    }

    /**
     * 获取不带扩展名的文件基础名称。
     */
    private static String baseName(Path p) {
        String name = p.getFileName().toString();
        int dot = name.lastIndexOf('.');
        return dot > 0 ? name.substring(0, dot) : name;
    }

    /**
     * Normalize file base name for pairing.
     * <p>
     * Examples:
     * - a.b.com_bundle -> a.b.com
     * - a.b.com-nginx  -> a.b.com
     * - a.b.com        -> a.b.com
     */
    private static String normalizeBase(String base) {
        if (base == null || base.isEmpty()) return base;
        int idxUnderscore = base.indexOf('_');
        int idxDash = base.indexOf('-');
        int cut = base.length();
        if (idxUnderscore >= 0) {
            cut = idxUnderscore;
        }
        if (idxDash >= 0) {
            cut = Math.min(cut, idxDash);
        }
        if (cut == 0 || cut == base.length()) {
            return base;
        }
        return base.substring(0, cut);
    }

    /**
     * 从证书文件中读取 X.509 证书对象。
     */
    private static X509Certificate readX509(Path certPath) throws IOException, CertificateException {
        CertificateFactory cf = CertificateFactory.getInstance("X.509");
        try (InputStream in = new BufferedInputStream(Files.newInputStream(certPath))) {
            return (X509Certificate) cf.generateCertificate(in);
        }
    }

    /**
     * 提取证书 SAN 列表中的 DNS 域名。
     */
    private static List<String> extractSubjectAlternativeDomains(X509Certificate cert) {
        LinkedHashSet<String> out = new LinkedHashSet<>();
        try {
            Collection<List<?>> san = cert.getSubjectAlternativeNames();
            if (san == null) return List.of();
            for (List<?> item : san) {
                if (item == null || item.size() < 2) continue;
                Object type = item.get(0);
                Object value = item.get(1);
                if (!(type instanceof Integer)) continue;
                int t = (Integer) type;
                if (t == 2 && value instanceof String) { // 2 == dNSName
                    String domain = ((String) value).trim();
                    if (!domain.isEmpty()) {
                        out.add(domain);
                    }
                }
            }
        } catch (Exception ignored) {
        }
        return List.copyOf(out);
    }

    /**
     * 从 RFC2253 主题字符串中提取 CN。
     */
    private static String extractRfc2253Cn(String rfc2253Dn) {
        // Very small extractor: look for "CN=" segment, stop at unescaped comma.
        if (rfc2253Dn == null || rfc2253Dn.isBlank()) return null;
        int idx = rfc2253Dn.toLowerCase(Locale.ROOT).indexOf("cn=");
        if (idx < 0) return null;
        int start = idx + 3;
        StringBuilder sb = new StringBuilder();
        boolean escaped = false;
        for (int i = start; i < rfc2253Dn.length(); i++) {
            char c = rfc2253Dn.charAt(i);
            if (escaped) {
                sb.append(c);
                escaped = false;
                continue;
            }
            if (c == '\\') {
                escaped = true;
                continue;
            }
            if (c == ',') break;
            sb.append(c);
        }
        String cn = sb.toString().trim();
        return cn.isEmpty() ? null : cn;
    }
}

