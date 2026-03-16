package cn.sleepybear.cert;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Instant;
import java.time.format.DateTimeFormatter;
import java.util.Objects;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Installs (replaces) certificates atomically with backup.
 * <p>
 * Sequence (teach.md):
 * 1) backup old files
 * 2) write temp file(s)
 * 3) atomic move to target
 */
public final class CertInstaller {
    private static final Logger LOG = Logger.getLogger(CertInstaller.class.getName());
    private static final DateTimeFormatter TS = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss");

    private final Path backupDir;

    public CertInstaller(Path backupDir) {
        this.backupDir = Objects.requireNonNull(backupDir, "backupDir").toAbsolutePath().normalize();
    }

    public void install(Path newCert, Path newKey, Path targetCert, Path targetKey) throws IOException {
        Objects.requireNonNull(newCert, "newCert");
        Objects.requireNonNull(newKey, "newKey");
        Objects.requireNonNull(targetCert, "targetCert");
        Objects.requireNonNull(targetKey, "targetKey");

        Files.createDirectories(backupDir);

        backupIfExists(targetCert);
        backupIfExists(targetKey);

        atomicReplace(newCert, targetCert);
        atomicReplace(newKey, targetKey);
    }

    private void backupIfExists(Path target) {
        try {
            if (!Files.exists(target) || !Files.isRegularFile(target)) {
                return;
            }
            String stamp = TS.format(java.time.ZonedDateTime.ofInstant(Instant.now(), java.time.ZoneId.systemDefault()));
            Path dest = backupDir.resolve(target.getFileName().toString() + "." + stamp + ".bak");
            Files.copy(target, dest, StandardCopyOption.COPY_ATTRIBUTES);
        } catch (Exception e) {
            LOG.log(Level.WARNING, "Backup failed (continue): " + target, e);
        }
    }

    private void atomicReplace(Path source, Path target) throws IOException {
        Path absTarget = target.toAbsolutePath().normalize();
        Files.createDirectories(absTarget.getParent());

        Path tmp = absTarget.resolveSibling(absTarget.getFileName().toString() + ".tmp");
        Files.copy(source, tmp, StandardCopyOption.REPLACE_EXISTING);
        try {
            Files.move(tmp, absTarget, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException atomicNotSupported) {
            // Fallback: still replace, but may not be atomic on some FS.
            Files.move(tmp, absTarget, StandardCopyOption.REPLACE_EXISTING);
        }
    }
}

