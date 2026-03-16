
---

# SSL 证书全自动管理系统：教学级开发指南 (Java 25 & Maven)

## 1. 项目愿景与技术栈

**目标**：构建一个能够自动发现本地 Nginx 证书、比对腾讯云状态、自动申请/更新、原子替换并重载服务的生产级工具。

* **核心环境**：Java 25 (使用虚拟线程提高并发性能)。
* **构建工具**：Maven 3.9+。
* **无框架依赖**：为了教学纯粹性，我们不使用 Spring Boot，而是使用原生的 `com.sun.net.httpserver` 和 `java.util.logging`。同时可以打包为jar直接运行。

---

## 2. 推荐项目目录结构

初级程序员应严格遵循此结构，以保持代码的清晰度。

```text
ssl-auto-renew/
├── pom.xml
├── config.properties          # 运行时配置文件
├── logs/                      # 日志存储目录
├── backup/                    # 证书备份目录
└── src/
    └── main/
        ├── java/
        │   └── cn/sleepybear/
        │       ├── Main.java             // 入口：初始化与定时任务
        │       ├── config/
        │       │   ├── ConfigManager.java // 配置解析与默认值
        │       │   └── AccountConfig.java // 账号配置模型
        │       ├── scanner/
        │       │   ├── CertScanner.java   // 递归扫描与去重
        │       │   └── CertLocalInfo.java // 证书信息封装
        │       ├── tencent/
        │       │   ├── TencentClient.java // API 请求与签名计算
        │       │   └── DnsService.java    // DNS 记录管理
        │       ├── cert/
        │       │   ├── CertInstaller.java // 原子替换与备份逻辑
        │       │   └── CommandExecutor.java // 系统命令(reload)执行
        │       ├── web/
        │       │   ├── WebServer.java     // HTTP 服务与白名单拦截
        │       │   └── ApiHandler.java    // 后端接口逻辑
        │       └── util/
        │           ├── LogManager.java    // 日志滚动与清理
        │           └── TimeUtil.java      // 时间转换工具
        └── resources/
            └── static/
                └── index.html         // 管理后台 UI

```

---

## 3. 核心功能模块详细设计

### 3.1 配置管理 (`ConfigManager`)

* **职责**：解析 `.properties` 文件，处理复杂的“多账号、多路径”映射。
* **核心逻辑**：
* 使用 `Properties` 类加载文件。
* **冗余处理**：若 `web.admin.user` 不存在，硬编码默认 `admin`；若 `web.admin.password` 不存在，默认 `ssl123456`。
* **IP 白名单**：将 `192.168.1.0/24` 解析为 CIDR 范围，在 Web 拦截器中校验 `exchange.getRemoteAddress()`。



### 3.2 智能扫描引擎 (`CertScanner`)

* **核心方法**：`public Set<CertLocalInfo> scan(AccountConfig account)`
* **教学要点**：
* **多路径支持**：一个账号对应多个路径，需循环调用 `Files.walkFileTree`。
* **1:1 精确匹配**：通过 `X509Certificate.getSubjectX500Principal()` 提取域名。如果证书文件包含多个域名（SAN），仅提取主域名。
* **异常处理**：遇到 `.key` 与 `.crt` 文件名不匹配时，记录 `WARN` 日志并跳过，不要抛出异常中断整个扫描。



### 3.3 腾讯云通讯 (`TencentClient`)

* **职责**：处理 TC3-HMAC-SHA256 签名。
* **关键处理**：
* **API 限流处理**：腾讯云对 API 调用频率有限制。在循环请求中加入 `Thread.sleep(200)`（冗余处理）。
* **返回值冗余**：当 `DescribeCertificates` 返回空时，表示云端无证书，逻辑应自动流转至“新证书申请”。



### 3.4 证书安装与重载 (`CertInstaller` & `CommandExecutor`)

* **原子性保证**：这是系统最脆弱的地方。
1. **备份**：`Files.copy(oldFile, backupPath)`。
2. **暂存**：将新内容写入 `target.crt.tmp`。
3. **替换**：使用 `Files.move(tmp, target, ATOMIC_MOVE)`。


* **Reload 序列**：
* 执行该账号特有的命令（如：`docker restart nginx_1`）。
* 执行全局命令（如：`nginx -s reload`）。
* **异常处理**：若命令执行返回 `exitCode != 0`，捕获 `stderr` 并写入日志，但不回滚证书（证书已更新，只是服务没重载）。



---

## 4. 异常处理与防御策略

| 场景 | 预期风险 | 程序员的冗余/防御策略 |
| --- | --- | --- |
| **本地文件扫描** | 证书文件损坏或权限不足 | 使用 `Files.isReadable()` 预检，捕获 `CertificateException` 并跳过该文件。 |
| **云端 API 请求** | 网络波动或 SecretId 错误 | 实现重试机制（Max 3次）。Secret 错误时直接在 UI 提示“配置失效”。 |
| **域名验证** | DNS 生效缓慢 | 在提交验证后，进入 10 分钟轮询期，每 30 秒检查一次状态。 |
| **Web 访问** | 暴力破解后台密码 | 在拦截器中记录错误次数，同一 IP 连续 5 次错误后封禁 1 小时。 |

---

## 5. 日志滚动策略 (`LogManager`)

* **实现方式**：自定义 `java.util.logging.FileHandler`。
* **命名规范**：`logs/ssl-2026-03-16.log`。
* **清理逻辑**：程序启动时，获取当前时间，删除所有 `lastModified` 早于 `(System.currentTimeMillis() - days * 86400000L)` 的文件。

---

## 6. 管理后台预览 (HTML/CSS)

这是一个集成在 JAR 包内的静态页面，通过 API 获取实时数据。

```html

<div class="container">
    <header>
        <h1>SSL 自动续期监控</h1>
        <div id="ip-warning" style="display:none; color: red;">您的 IP 不在白名单内！</div>
    </header>

    <section class="account-grid">
        <div class="card">
            <h3>账号: AKID...XXXX</h3>
            <p>扫描路径: /etc/nginx/certs</p>
            <div class="status-badge success">运行中</div>
        </div>
    </section>

    <section class="log-viewer">
        <h3>实时运行日志 (最后 100 行)</h3>
        <pre id="log-content">加载中...</pre>
    </section>
</div>

<script>
    // 教学要点：使用 fetch API 异步获取日志内容
    async function updateLogs() {
        const response = await fetch('/api/logs');
        document.getElementById('log-content').innerText = await response.text();
        // 自动滚动到底部
        const console = document.getElementById('log-content');
        console.scrollTop = console.scrollHeight;
    }

    setInterval(updateLogs, 3000); // 3秒刷新一次日志
</script>

```
