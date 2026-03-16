# ssl-auto-renew

一个不依赖 Spring 的教学级 SSL 证书自动续期工具（当前实现：腾讯云免费 DV 证书 + DNSPod TXT 自动验证）。

## 功能

- 本地扫描：递归扫描证书文件，按文件名配对 `.crt/.key`
- 到期阈值：证书剩余天数 <= `app.renew.thresholdDays` 时触发续期/申请
- 腾讯云 SSL：`ApplyCertificate` → `DescribeCertificate`(取 `DvAuthDetail`) → `CompleteCertificate`(可选) → `CheckCertificateDomainVerification` 轮询 → `DownloadCertificate`
- DNSPod：自动写入/清理 TXT 验证记录（`DescribeRecordList`/`CreateRecord`/`DeleteRecord`）
- 安装：备份 + 原子替换（失败不回滚证书，只记录 reload 失败）
- 管理后台：`/` 静态页面 + `/api/logs`（BasicAuth + IP 白名单 + 防爆破封禁）

## 运行

1) 配置 `config.properties`（不要把真实 Secret 提交到仓库）

2) 运行：

```bash
java -jar target/ssl-auto-renew-1.0-SNAPSHOT-shaded.jar
```

或指定配置文件：

```bash
java -jar target/ssl-auto-renew-1.0-SNAPSHOT-shaded.jar D:\path\to\config.properties
```

## 构建说明（Windows）

你当前环境里 `mvn` 命令不可用（PATH 未配置或未安装 Maven）。建议二选一：

- 安装 Maven 并把 `mvn` 加入 PATH
- 或添加 Maven Wrapper（`mvn -N wrapper:wrapper`）后使用 `.\mvnw.cmd package`

