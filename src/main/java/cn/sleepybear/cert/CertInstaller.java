package cn.sleepybear.cert;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Instant;
import java.time.format.DateTimeFormatter;
import java.util.Objects;
import java.util.UUID;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * 证书安装器，通过备份和原子操作安全地替换证书文件。
 */
public final class CertInstaller {
    private static final Logger LOG = Logger.getLogger(CertInstaller.class.getName());
    private static final DateTimeFormatter TS = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss");

    private final Path backupDir;

    /**
     * 创建证书安装器。
     *
     * @param backupDir 证书备份目录
     */
    public CertInstaller(Path backupDir) {
        this.backupDir = Objects.requireNonNull(backupDir, "backupDir 不能为空").toAbsolutePath().normalize();
    }

    /**
     * 安装证书和私钥。
     *
     * @param newCert    新证书文件路径
     * @param newKey     新私钥文件路径
     * @param targetCert 目标证书文件路径
     * @param targetKey  目标私钥文件路径
     * @throws IOException 如果安装过程中发生 I/O 错误
     */
    public void install(Path newCert, Path newKey, Path targetCert, Path targetKey) throws IOException {
        Objects.requireNonNull(newCert, "newCert 不能为空");
        Objects.requireNonNull(newKey, "newKey 不能为空");
        Objects.requireNonNull(targetCert, "targetCert 不能为空");
        Objects.requireNonNull(targetKey, "targetKey 不能为空");

        LOG.info("开始安装证书，备份目录: " + backupDir);
        Files.createDirectories(backupDir);

        backupIfExists(targetCert);
        backupIfExists(targetKey);

        LOG.info("正在原子替换证书文件: " + targetCert);
        atomicReplace(newCert, targetCert);
        LOG.info("正在原子替换私钥文件: " + targetKey);
        atomicReplace(newKey, targetKey);
        LOG.info("文件替换完成。");
    }

    /**
     * 若目标文件已存在，则先备份旧版本。
     *
     * @param target 目标文件
     */
    private void backupIfExists(Path target) {
        try {
            if (!Files.exists(target) || !Files.isRegularFile(target)) {
                return;
            }
            String stamp = TS.format(java.time.ZonedDateTime.ofInstant(Instant.now(), java.time.ZoneId.systemDefault()));
            String uniqueSuffix = UUID.randomUUID().toString();
            Path dest = backupDir.resolve(target.getFileName().toString() + "." + stamp + "." + uniqueSuffix + ".bak");
            LOG.info("正在备份旧文件: " + target + " -> " + dest);
            Files.copy(target, dest, StandardCopyOption.COPY_ATTRIBUTES);
        } catch (Exception e) {
            LOG.log(Level.WARNING, "备份失败 (将继续执行): " + target, e);
        }
    }

    /**
     * 使用临时文件替换目标文件，优先采用原子移动。
     *
     * @param source 源文件
     * @param target 目标文件
     * @throws IOException 替换失败时抛出
     */
    private void atomicReplace(Path source, Path target) throws IOException {
        Path absTarget = target.toAbsolutePath().normalize();
        Files.createDirectories(absTarget.getParent());

        // 先写入同目录临时文件，确保后续移动操作尽量在同一文件系统内完成。
        Path tmp = absTarget.resolveSibling(absTarget.getFileName().toString() + "." + UUID.randomUUID() + ".tmp");
        Files.copy(source, tmp, StandardCopyOption.REPLACE_EXISTING);
        try {
            Files.move(tmp, absTarget, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException atomicNotSupported) {
            // 回退：非原子移动。
            Files.move(tmp, absTarget, StandardCopyOption.REPLACE_EXISTING);
        }
    }
}
