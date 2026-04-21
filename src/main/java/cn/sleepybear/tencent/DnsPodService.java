package cn.sleepybear.tencent;

import java.io.IOException;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;

/**
 * 腾讯云 DNSPod (dnspod.tencentcloudapi.com) API 包装类。
 * 基于 {@link TencentTc3Client} 实现。
 * <p>
 * API 版本: 2021-03-23
 */
public final class DnsPodService {
    public static final String SERVICE = "dnspod";
    public static final String HOST = "dnspod.tencentcloudapi.com";
    public static final String VERSION = "2021-03-23";

    private final TencentTc3Client client;

    /**
     * 创建 DNSPod 服务客户端。
     *
     * @param client 通用 TC3 客户端
     */
    public DnsPodService(TencentTc3Client client) {
        this.client = Objects.requireNonNull(client, "client 不能为空");
    }

    /**
     * 查询记录列表。
     *
     * @param domain     主域名
     * @param subdomain  子域名
     * @param recordType 记录类型
     * @param offset     偏移量
     * @param limit      返回条数上限
     * @return 腾讯云原始响应对象
     */
    public Map<String, Object> describeRecordList(String domain, String subdomain, String recordType, int offset, int limit)
            throws IOException, InterruptedException {
        Map<String, Object> payload = new HashMap<>();
        payload.put("Domain", domain);
        if (subdomain != null && !subdomain.isBlank()) payload.put("Subdomain", subdomain);
        if (recordType != null && !recordType.isBlank()) payload.put("RecordType", recordType);
        if (offset > 0) payload.put("Offset", offset);
        if (limit > 0) payload.put("Limit", Math.min(limit, 3000));
        return client.requestJson(SERVICE, HOST, "DescribeRecordList", VERSION, payload);
    }

    /**
     * 创建 DNS 记录。
     *
     * @param domain     主域名
     * @param subDomain  子域名
     * @param recordType 记录类型
     * @param recordLine 线路类型
     * @param value      记录值
     * @param ttl        TTL
     * @return 腾讯云原始响应对象
     */
    public Map<String, Object> createRecord(String domain, String subDomain, String recordType, String recordLine, String value, int ttl)
            throws IOException, InterruptedException {
        Map<String, Object> payload = new HashMap<>();
        payload.put("Domain", domain);
        payload.put("SubDomain", (subDomain == null || subDomain.isBlank()) ? "@" : subDomain);
        payload.put("RecordType", recordType);
        payload.put("RecordLine", recordLine);
        payload.put("Value", value);
        if (ttl > 0) payload.put("TTL", ttl);
        return client.requestJson(SERVICE, HOST, "CreateRecord", VERSION, payload);
    }

    /**
     * 删除 DNS 记录。
     *
     * @param domain   主域名
     * @param recordId 记录 ID
     * @return 腾讯云原始响应对象
     */
    public Map<String, Object> deleteRecord(String domain, int recordId) throws IOException, InterruptedException {
        return client.requestJson(SERVICE, HOST, "DeleteRecord", VERSION, TencentTc3Client.obj(
                "Domain", domain,
                "RecordId", recordId
        ));
    }
}

