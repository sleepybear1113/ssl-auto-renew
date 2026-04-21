package cn.sleepybear.scanner;

import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Objects;

/**
 * 本地扫描得到的证书与私钥配对信息。
 */
public record CertLocalInfo(
        String accountName,
        String fileName,
        String primaryDomain,
        String commonName,
        List<String> subjectAlternativeNames,
        String subjectDn,
        String issuerDn,
        Instant notBefore,
        Instant notAfter,
        Path certPath,
        Path keyPath
) {
    /**
     * 创建本地证书信息对象。
     */
    public CertLocalInfo(
            String accountName,
            String fileName,
            String primaryDomain,
            String commonName,
            List<String> subjectAlternativeNames,
            String subjectDn,
            String issuerDn,
            Instant notBefore,
            Instant notAfter,
            Path certPath,
            Path keyPath
    ) {
        this.accountName = Objects.requireNonNull(accountName, "accountName");
        this.fileName = Objects.requireNonNull(fileName, "fileName");
        this.primaryDomain = Objects.requireNonNull(primaryDomain, "primaryDomain");
        this.commonName = commonName;
        this.subjectAlternativeNames = subjectAlternativeNames == null ? List.of() : List.copyOf(subjectAlternativeNames);
        this.subjectDn = subjectDn;
        this.issuerDn = issuerDn;
        this.notBefore = Objects.requireNonNull(notBefore, "notBefore");
        this.notAfter = Objects.requireNonNull(notAfter, "notAfter");
        this.certPath = Objects.requireNonNull(certPath, "certPath");
        this.keyPath = Objects.requireNonNull(keyPath, "keyPath");
    }

    @Override
    public String toString() {
        return "CertLocalInfo{" +
                "accountName='" + accountName + '\'' +
                ", fileName='" + fileName + '\'' +
                "primaryDomain='" + primaryDomain + '\'' +
                ", commonName='" + commonName + '\'' +
                ", subjectAlternativeNames=" + subjectAlternativeNames +
                ", subjectDn='" + subjectDn + '\'' +
                ", issuerDn='" + issuerDn + '\'' +
                ", notBefore=" + notBefore +
                ", notAfter=" + notAfter +
                ", certPath=" + certPath +
                ", keyPath=" + keyPath +
                '}';
    }
}

