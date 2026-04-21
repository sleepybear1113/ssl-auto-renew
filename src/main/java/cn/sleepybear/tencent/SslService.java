package cn.sleepybear.tencent;

import java.io.IOException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 腾讯云 SSL 证书服务 (ssl.tencentcloudapi.com) API 包装类。
 * 基于 {@link TencentTc3Client} 实现。
 * <p>
 * API 版本: 2019-12-05
 */
public final class SslService {
    public static final String SERVICE = "ssl";
    public static final String HOST = "ssl.tencentcloudapi.com";
    public static final String VERSION = "2019-12-05";

    private final TencentTc3Client client;

    /**
     * 创建 SSL 服务客户端。
     *
     * @param client 通用 TC3 客户端
     */
    public SslService(TencentTc3Client client) {
        this.client = Objects.requireNonNull(client, "client 不能为空");
    }

    /**
     * 查询证书列表。
     *
     * @param searchKey  搜索关键字
     * @param statusList 证书状态列表
     * @param offset     偏移量
     * @param limit      返回条数上限
     * @return 腾讯云原始响应对象
     */
    public Map<String, Object> describeCertificates(String searchKey, List<Integer> statusList, int offset, int limit)
            throws IOException, InterruptedException {
        Map<String, Object> payload = new HashMap<>();
        if (searchKey != null && !searchKey.isBlank()) payload.put("SearchKey", searchKey);
        if (statusList != null && !statusList.isEmpty()) payload.put("CertificateStatus", statusList);
        if (offset > 0) payload.put("Offset", offset);
        if (limit > 0) payload.put("Limit", Math.min(limit, 1000));
        return client.requestJson(SERVICE, HOST, "DescribeCertificates", VERSION, payload);
    }

    /**
     * 获取单个证书详情。
     *
     * @param certificateId 证书 ID
     * @return 腾讯云原始响应对象
     */
    public Map<String, Object> describeCertificate(String certificateId) throws IOException, InterruptedException {
        return client.requestJson(SERVICE, HOST, "DescribeCertificate", VERSION, TencentTc3Client.obj(
                "CertificateId", certificateId
        ));
    }

    /**
     * 申请免费 DV 证书。
     *
     * @param domainName       域名
     * @param dvAuthMethod     域名验证方式
     * @param oldCertificateId 老证书 ID，可选
     * @return 腾讯云原始响应对象
     */
    public Map<String, Object> applyCertificate(String domainName, String dvAuthMethod, String oldCertificateId)
            throws IOException, InterruptedException {
        Map<String, Object> payload = new HashMap<>();
        payload.put("DomainName", domainName);
        payload.put("DvAuthMethod", dvAuthMethod);
        // 免费 DV 证书类型: 83
        payload.put("PackageType", "83");
        payload.put("ValidityPeriod", "3");
        if (oldCertificateId != null && !oldCertificateId.isBlank()) {
            payload.put("OldCertificateId", oldCertificateId);
        }
        return client.requestJson(SERVICE, HOST, "ApplyCertificate", VERSION, payload);
    }

    /**
     * 提交证书验证。
     *
     * @param certificateId 证书 ID
     * @return 腾讯云原始响应对象
     */
    public Map<String, Object> completeCertificate(String certificateId) throws IOException, InterruptedException {
        return client.requestJson(SERVICE, HOST, "CompleteCertificate", VERSION, TencentTc3Client.obj(
                "CertificateId", certificateId
        ));
    }

    /**
     * 检查域名验证结果。
     *
     * @param certificateId 证书 ID
     * @return 腾讯云原始响应对象
     */
    public Map<String, Object> checkDomainVerification(String certificateId) throws IOException, InterruptedException {
        return client.requestJson(SERVICE, HOST, "CheckCertificateDomainVerification", VERSION, TencentTc3Client.obj(
                "CertificateId", certificateId
        ));
    }

    /**
     * 下载证书。
     *
     * @param certificateId 证书 ID
     * @return 腾讯云原始响应对象
     */
    public Map<String, Object> downloadCertificate(String certificateId) throws IOException, InterruptedException {
        return client.requestJson(SERVICE, HOST, "DownloadCertificate", VERSION, TencentTc3Client.obj(
                "CertificateId", certificateId
        ));
    }
}

