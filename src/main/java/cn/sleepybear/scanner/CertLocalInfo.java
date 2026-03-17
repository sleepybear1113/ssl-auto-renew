package cn.sleepybear.scanner;

import java.nio.file.Path;
import java.time.Instant;
import java.util.Objects;

/**
 * Local certificate + key pair information discovered from filesystem.
 */
public record CertLocalInfo(String primaryDomain, Instant notAfter, Path certPath, Path keyPath) {
    public CertLocalInfo(String primaryDomain, Instant notAfter, Path certPath, Path keyPath) {
        this.primaryDomain = Objects.requireNonNull(primaryDomain, "primaryDomain");
        this.notAfter = Objects.requireNonNull(notAfter, "notAfter");
        this.certPath = Objects.requireNonNull(certPath, "certPath");
        this.keyPath = Objects.requireNonNull(keyPath, "keyPath");
    }

    @Override
    public String toString() {
        return "CertLocalInfo{" +
                "primaryDomain='" + primaryDomain + '\'' +
                ", notAfter=" + notAfter +
                ", certPath=" + certPath +
                ", keyPath=" + keyPath +
                '}';
    }
}

