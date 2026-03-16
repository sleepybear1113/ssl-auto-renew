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
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Recursively scan local filesystem for certificate files and pair them with key files.
 * <p>
 * Teaching rules from teach.md:
 * - Multiple scan paths per account
 * - When .key & .crt name mismatch => warn and skip; never fail whole scan
 * - If SAN has multiple domains, only pick a primary domain for 1:1 matching (CN first, then first DNS SAN)
 */
public final class CertScanner {
    private static final Logger LOG = Logger.getLogger(CertScanner.class.getName());

    public Set<CertLocalInfo> scan(AccountConfig account) throws IOException {
        Objects.requireNonNull(account, "account");
        Set<Path> certFiles = new HashSet<>();
        Set<Path> keyFiles = new HashSet<>();

        for (Path root : account.scanPaths()) {
            if (root == null) continue;
            if (!Files.exists(root)) {
                LOG.warning("Scan path does not exist: " + root);
                continue;
            }
            if (!Files.isReadable(root)) {
                LOG.warning("Scan path not readable: " + root);
                continue;
            }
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

        Map<String, Path> keysByBase = new HashMap<>();
        Map<String, Path> keysByNormalized = new HashMap<>();
        for (Path k : keyFiles) {
            String base = baseName(k);
            keysByBase.put(base, k);
            String norm = normalizeBase(base);
            // Prefer first seen; if多个 key 归一到一个 norm，后续在匹配阶段会检测并告警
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
                LOG.warning("No matching .key for cert: " + certPath);
                continue;
            }

            if (!Files.isReadable(certPath)) {
                LOG.warning("Cert not readable: " + certPath);
                continue;
            }
            if (!Files.isReadable(keyPath)) {
                LOG.warning("Key not readable: " + keyPath);
                continue;
            }

            try {
                X509Certificate cert = readX509(certPath);
                String domain = extractPrimaryDomain(cert).orElse(null);
                if (domain == null || domain.isBlank()) {
                    LOG.warning("Cannot extract domain from cert: " + certPath);
                    continue;
                }
                Instant notAfter = cert.getNotAfter().toInstant();
                out.add(new CertLocalInfo(domain, notAfter, certPath.toAbsolutePath().normalize(), keyPath.toAbsolutePath().normalize()));
            } catch (CertificateException ce) {
                LOG.log(Level.WARNING, "Invalid certificate, skipped: " + certPath, ce);
            } catch (Exception e) {
                LOG.log(Level.WARNING, "Failed reading certificate, skipped: " + certPath, e);
            }
        }

        return out;
    }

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
        int cut = base.length();
        int idxUnderscore = base.indexOf('_');
        int idxDash = base.indexOf('-');
        if (idxUnderscore >= 0 && idxUnderscore < cut) cut = idxUnderscore;
        if (idxDash >= 0 && idxDash < cut) cut = idxDash;
        if (cut <= 0 || cut == base.length()) {
            return base;
        }
        return base.substring(0, cut);
    }

    private static X509Certificate readX509(Path certPath) throws IOException, CertificateException {
        CertificateFactory cf = CertificateFactory.getInstance("X.509");
        try (InputStream in = new BufferedInputStream(Files.newInputStream(certPath))) {
            return (X509Certificate) cf.generateCertificate(in);
        }
    }

    private static Optional<String> extractPrimaryDomain(X509Certificate cert) {
        // Prefer CN from subject DN.
        X500Principal subject = cert.getSubjectX500Principal();
        String dn = subject == null ? "" : subject.getName(X500Principal.RFC2253);
        String cn = extractRfc2253Cn(dn);
        if (cn != null && !cn.isBlank()) {
            return Optional.of(cn);
        }

        // Otherwise pick first dNSName from SAN.
        try {
            Collection<List<?>> san = cert.getSubjectAlternativeNames();
            if (san == null) return Optional.empty();
            for (List<?> item : san) {
                if (item == null || item.size() < 2) continue;
                Object type = item.get(0);
                Object value = item.get(1);
                if (!(type instanceof Integer)) continue;
                int t = (Integer) type;
                if (t == 2 && value instanceof String) { // 2 == dNSName
                    return Optional.of((String) value);
                }
            }
        } catch (Exception ignored) {
        }
        return Optional.empty();
    }

    private static String extractRfc2253Cn(String rfc2253Dn) {
        // Very small extractor: look for "CN=" segment, stop at unescaped comma.
        if (rfc2253Dn == null || rfc2253Dn.isBlank()) return null;
        int idx = indexOfIgnoreCase(rfc2253Dn, "CN=");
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

    private static int indexOfIgnoreCase(String s, String needle) {
        String a = s.toLowerCase(Locale.ROOT);
        String b = needle.toLowerCase(Locale.ROOT);
        return a.indexOf(b);
    }
}

