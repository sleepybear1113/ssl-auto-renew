# SSL 证书自动续期工具（ssl-auto-renew）

一个基于 **Java + Maven** 的轻量级 SSL 证书自动续期工具，面向 **腾讯云免费 DV 证书** 场景，支持：

- 扫描本地证书目录
- 判断证书剩余有效期
- 调用腾讯云 SSL API 申请/续期证书
- 按需使用 DNSPod 完成 DNS 验证
- 下载并替换本地证书文件
- 执行服务重载命令
- 提供内置 Web 管理界面查看日志和编辑配置

> 当前实现**不依赖 Spring / Spring Boot**，使用 JDK 自带 HTTP Server、`java.net.http.HttpClient` 和 `java.util.logging`。

---

## 功能特性

- **多账户支持**：通过 `accounts=...` 声明多个账户配置
- **本地证书扫描**：递归扫描指定目录下的 `.crt` / `.pem` / `.cer` 文件，并尝试匹配对应 `.key`
- **到期阈值控制**：仅在证书剩余天数低于阈值时触发续期流程
- **腾讯云自动化申请**：支持腾讯云 SSL 免费 DV 证书申请
- **DNS 验证支持**
  - `DNS_AUTO`：由腾讯云自动处理 DNS 验证
  - `DNS`：通过 DNSPod API 创建 TXT 记录
- **证书下载安装**：自动下载压缩包并提取 Nginx 格式证书对
- **安全安装机制**：替换前自动备份，替换时优先使用原子移动
- **命令重载**：支持每个账户单独配置重载命令，也支持全局重载命令
- **Web 管理后台**
  - 健康检查
  - 配置文件查看/编辑/保存
  - 日志文件列表与在线查看
  - 浅色 / 深色主题切换
  - 本地证书详情查看与证书级续期开关
  - 登录审计日志查看
- **安全控制**
  - Basic Auth 鉴权（`/api/*`）
  - IP 白名单（CIDR）
  - 登录失败次数限制与临时封禁
- **日志轮转**：按天写入日志并清理过期日志

---

## 适用场景

适合需要在本地或服务器上维护 Nginx/站点证书，并希望把腾讯云免费 DV 证书的申请、验证、下载、替换和服务重载自动化的场景。

例如：

- Windows 上本地开发/测试环境的 HTTPS 证书维护
- Linux 服务器上自管 Nginx 证书目录
- 多域名、多目录、多账号的证书统一扫描与续期

---

## 项目结构

```text
ssl-auto-renew/
├─ pom.xml                         Maven 配置
├─ ssl-config.properties           运行配置文件（示例/实际配置）
├─ src/
│  └─ main/
│     ├─ java/cn/sleepybear/
│     │  ├─ Main.java              程序主入口
│     │  ├─ config/                配置模型与加载逻辑
│     │  ├─ scanner/               本地证书扫描
│     │  ├─ cert/                  证书安装与命令执行
│     │  ├─ tencent/               腾讯云 SSL / DNSPod API 客户端
│     │  ├─ web/                   内置 Web 管理后台
│     │  └─ workflow/              自动续期主流程
│     └─ resources/static/
│        ├─ index.html             Web 页面
│        └─ js/app.js              前端脚本
├─ logs/                           运行日志目录
├─ backup/                         证书备份目录
└─ target/                         Maven 构建输出
```

---

## 环境要求

### 必需

- **JDK 25**
- **Maven 3.x**

> `pom.xml` 中使用了 `maven.compiler.release=25`，并且代码使用了虚拟线程 API，因此需要 JDK 25 或兼容该版本的运行环境。

### 需要具备的外部条件

- 可访问腾讯云 API
- 使用腾讯云 SSL 免费 DV 证书
- 如果选择 `DNS` 验证方式，需要 DNSPod 可管理对应域名
- 目标机器对证书目录具有读写权限
- 如需自动重载服务，需要命令执行权限

---

## 构建项目

在项目根目录执行：

```powershell
mvn clean package
```

构建完成后，重点产物通常为：

- `target/ssl-auto-renew-1.0-SNAPSHOT.jar`
- `target/ssl-auto-renew-1.0-SNAPSHOT-shaded.jar`

推荐直接使用 **shaded JAR** 运行：

```powershell
java -jar target\ssl-auto-renew-1.0-SNAPSHOT-shaded.jar
```

也可以显式指定配置文件路径：

```powershell
java -jar target\ssl-auto-renew-1.0-SNAPSHOT-shaded.jar D:\path\to\ssl-config.properties
```

程序实际入口类为：

- `cn.sleepybear.Main`

兼容入口类：

- `cn.sleepybear.App`

---

## 运行方式

### 1. 准备配置文件

默认情况下，程序会读取当前工作目录下的：

- `ssl-config.properties`

如果你传入了自定义路径，则读取你指定的文件。

如果配置文件不存在，程序会自动生成一个最小模板文件。

### 2. 启动程序

```powershell
java -jar target\ssl-auto-renew-1.0-SNAPSHOT-shaded.jar
```

启动后程序会：

1. 加载配置
2. 初始化日志系统
3. 按配置决定是否启动 Web 后台
4. 启动定时扫描任务
5. 持续驻留运行

---

## 自动续期流程

当前实现的大致流程如下：

1. 扫描账户配置中的本地证书目录
2. 找到证书文件和匹配的私钥文件
3. 解析证书域名与到期时间
4. 如果剩余天数大于阈值，则跳过
5. 查询腾讯云上该域名的最新已签发证书
6. 如云端已有足够新的证书，则直接下载并安装
7. 否则申请新的免费 DV 证书
8. 根据验证方式执行：
   - `DNS_AUTO`：等待腾讯云自动处理
   - `DNS`：调用 DNSPod 创建 TXT 验证记录
9. 轮询证书状态，等待签发
10. 下载证书压缩包并提取证书/私钥
11. 备份旧文件并替换本地证书
12. 执行账户级和全局重载命令

---

## 配置说明

配置文件格式为 Java `properties`。

### 全局配置

| 配置项                        | 说明             | 示例       |
|----------------------------|----------------|----------|
| `app.scan.intervalSeconds` | 定时扫描间隔（秒）      | `3600`   |
| `app.renew.thresholdDays`  | 证书剩余多少天内开始尝试续期 | `30`     |
| `app.backup.dir`           | 证书备份目录         | `backup` |
| `app.logs.dir`             | 日志目录           | `logs`   |
| `app.log.retentionDays`    | 日志保留天数         | `14`     |
| `app.reload.command`       | 全局重载命令，账户命令后执行 | 留空       |

### Web 管理后台配置

| 配置项                                | 说明                               | 示例                            |
|------------------------------------|----------------------------------|-------------------------------|
| `web.enabled`                      | 是否启用 Web 后台                      | `true`                        |
| `web.bind`                         | 绑定地址                             | `0.0.0.0`                     |
| `web.port`                         | 监听端口                             | `17932`                       |
| `web.admin.user`                   | 管理员用户名                           | `admin`                       |
| `web.admin.password`               | 管理员密码                            | 自定义强密码                        |
| `web.ip.allowlist`                 | 允许访问的 IP 白名单，CIDR 逗号分隔           | `127.0.0.1/32,192.168.1.0/24` |
| `web.auth.maxFailures`             | 连续失败次数上限                         | `5`                           |
| `web.auth.banMinutes`              | 达到上限后的封禁时间（分钟）                   | `60`                          |
| `web.ui.theme`                     | Web 管理界面默认主题，支持 `light` / `dark` | `light`                       |
| `web.ui.logRefreshIntervalSeconds` | 日志页面默认自动刷新间隔，支持 `1/5/10/30/60`   | `30`                          |

### 账户配置

首先声明账户列表：

```properties
accounts=prod,test
```

然后分别配置：

| 配置项                                     | 说明                         |
|-----------------------------------------|----------------------------|
| `account.<name>.provider`               | 云厂商，目前仅支持 `tencent`        |
| `account.<name>.scan.paths`             | 扫描目录，多个目录请使用分号 `;` 分隔      |
| `account.<name>.reload.commands`        | 账户级重载命令，多个命令用 `            ||` 分隔 |
| `account.<name>.tencent.secretId`       | 腾讯云 SecretId               |
| `account.<name>.tencent.secretKey`      | 腾讯云 SecretKey              |
| `account.<name>.tencent.region`         | 地域，例如 `ap-guangzhou`       |
| `account.<name>.tencent.dnspod.domain`  | 使用 `DNS` 验证时对应的 DNSPod 主域名 |
| `account.<name>.tencent.dvAuthMethod`   | `DNS_AUTO` 或 `DNS`         |
| `account.<name>.tencent.recordLine`     | DNS 记录线路                   |
| `account.<name>.tencent.recordTtl`      | DNS TXT TTL                |
| `account.<name>.tencent.deleteOldTxt`   | 创建前是否删除旧 TXT               |
| `account.<name>.tencent.api.sleepMs`    | API 调用间隔毫秒数                |
| `account.<name>.tencent.api.maxRetries` | API 最大重试次数                 |

---

## 最小配置示例

> 请把下面的密钥和路径替换为你自己的真实值，不要直接使用仓库中的示例内容。

```properties
app.scan.intervalSeconds=3600
app.renew.thresholdDays=30
app.backup.dir=backup
app.logs.dir=logs
app.log.retentionDays=14
app.reload.command=

web.enabled=true
web.bind=0.0.0.0
web.port=17932
web.admin.user=admin
web.admin.password=ChangeMe_StrongPassword
web.ip.allowlist=127.0.0.1/32
web.auth.maxFailures=5
web.auth.banMinutes=60
web.ui.theme=light
web.ui.logRefreshIntervalSeconds=30

accounts=demo

account.demo.provider=tencent
account.demo.scan.paths=D:\\nginx\\ssl
account.demo.reload.commands=nginx -s reload
account.demo.tencent.secretId=YOUR_SECRET_ID
account.demo.tencent.secretKey=YOUR_SECRET_KEY
account.demo.tencent.region=ap-guangzhou
account.demo.tencent.dnspod.domain=example.com
account.demo.tencent.dvAuthMethod=DNS_AUTO
account.demo.tencent.recordLine=默认
account.demo.tencent.recordTtl=600
account.demo.tencent.deleteOldTxt=true
account.demo.tencent.api.sleepMs=200
account.demo.tencent.api.maxRetries=3
```

---

## Web 管理界面

启用 `web.enabled=true` 后，启动程序即可访问：

```text
http://<服务器地址>:17932/
```

当前 Web 界面包含：

- **可视化编辑**：拆分为“服务器配置 / 证书配置 / 账号配置”三个子页签，使用 `key / value / 说明` 三列表格展示，并支持分别保存
- **源码编辑**：直接编辑 `ssl-config.properties`
- **运行日志**：查看日志文件列表、自动滚动到底部、支持 1/5/10/30/60 秒刷新间隔
- **本地证书**：查看证书名称、域名、有效期、证书/私钥路径、颁发者、SAN 域名等详细信息；同一私钥下的 `.crt` / `.pem` / `.cer` 等同证书文件会合并展示
- **证书级续期开关**：可对单个证书启用或关闭自动续期，配置会写回 `ssl-config.properties`
- **登录审计日志**：查看长期保存的登录成功 / 失败 / 封禁记录
- **健康状态**：查看服务是否在线

### 认证方式

- 页面静态资源可直接访问
- `/api/*` 接口需要 **HTTP Basic Auth**
- 用户名和密码来自：
  - `web.admin.user`
  - `web.admin.password`

### 当前已知限制

- 配置文件保存后，**需要重启程序** 才会按新配置重新运行
- 页面主题默认值和日志默认刷新间隔可由配置控制；页面内也支持临时切换
- 单个证书续期开关保存后会立即影响后续扫描流程，无需重启
- 账号配置与证书配置页支持按账号筛选查看；即使当前只显示某一个账号，保存时仍会把全部账号/证书配置一并保留并写回
- 保存配置时会在配置文件旁边生成一个 `.bak` 备份

---

## 日志与备份

### 日志

日志默认输出到：

- `logs/ssl-YYYY-MM-DD.log`

例如：

- `logs/ssl-2026-03-17.log`

特点：

- 每天一个文件
- 自动清理超出保留天数的旧日志
- 控制台也会同步输出部分日志
- Web 后台可查看最近日志内容
- 额外保存 `logs/login-audit.log` 作为长期登录审计日志

### 证书备份

替换证书前，程序会把旧文件备份到：

- `backup/`

备份文件命名类似：

- `example.com_bundle.crt.20260317-031354.bak`
- `example.com.key.20260317-031354.bak`

---

## 证书扫描规则

程序会递归扫描 `account.<name>.scan.paths` 中的目录，识别：

- 证书文件：`.crt` / `.pem` / `.cer`
- 私钥文件：`.key`

然后尝试按文件基名进行配对。

例如：

- `example.com_bundle.crt`
- `example.com.key`

这类文件名在当前实现下通常可以成功匹配。

如果找不到配对的私钥，或者证书中无法解析出域名，该文件会被跳过并写入日志。

当前 Web 页面会展示以下本地证书信息：

- 账号名
- 证书文件名
- 主域名 / CN
- SAN 域名列表
- 生效时间 / 到期时间 / 剩余天数
- Subject / Issuer
- 证书路径 / 私钥路径
- 是否启用该证书的自动续期

---

## 重载命令说明

证书替换完成后，程序会按以下顺序执行命令：

1. `account.<name>.reload.commands`
2. `app.reload.command`

注意：

- 每个账户可配置多条命令，使用 `||` 分隔
- 命令超时时间当前为 **60 秒**
- Windows 下通过 `cmd.exe /c` 执行
- Linux / Unix 下通过 `/bin/sh -c` 执行

示例：

```properties
account.demo.reload.commands=nginx -s reload||systemctl reload nginx
app.reload.command=echo reload done
```

---

## 常见问题

### 1. 为什么启动后没有自动续期？

请优先检查：

- 本地扫描目录是否正确
- 证书和 `.key` 是否能成功配对
- 证书剩余天数是否真的低于 `app.renew.thresholdDays`
- 腾讯云凭据是否正确
- DNS 验证方式是否与实际场景一致

### 2. 修改 Web 页面里的配置后为什么没有立即生效？

当前实现中，**配置文件保存后需要重启程序** 才会重新加载。

例外：

- 单个证书的“自动续期开关”写入配置后会**立即影响后续扫描任务**
- 页面上的主题和日志刷新间隔下拉可以先在当前浏览器会话中立即切换，保存后成为新的默认值

### 3. `DNS_AUTO` 和 `DNS` 有什么区别？

- `DNS_AUTO`：依赖腾讯云自动处理验证流程，配置更简单
- `DNS`：程序会调用 DNSPod API 创建 TXT 记录，需要配置 `tencent.dnspod.domain`

### 4. 支持 `FILE` 验证吗？

当前实现**不支持**自动处理 `FILE` 验证。

### 5. 一个账户可以配置多个扫描目录吗？

可以，`scan.paths` 使用分号 `;` 分隔多个目录。

### 6. 仓库里为什么没有测试代码？

当前仓库中没有独立的 `*Test.java` 单元测试文件；`mvn test` 主要用于验证 Maven 生命周期和编译链路。

---

## 安全注意事项

1. **不要提交真实的 `SecretId` / `SecretKey` 到代码仓库**
2. **务必修改默认 Web 管理密码**，不要在生产环境使用示例密码
3. 建议设置 `web.ip.allowlist`，不要把后台完全暴露到公网
4. 运行账户需要对证书目录具有读写权限，但应避免授予过高系统权限
5. 重载命令来自配置文件，请确保只有可信用户能修改配置
6. Web 接口当前使用 **Basic Auth**，如部署在公网，建议放在反向代理或内网环境中使用
7. 配置文件中包含敏感信息，建议限制文件权限
8. 登录成功、失败、锁定等行为会写入 `logs/login-audit.log`，建议同样纳入访问权限控制

---

## 开发说明

### 主入口

- `src/main/java/cn/sleepybear/Main.java`

### 关键模块

- `config`：配置加载与校验
- `scanner`：本地证书扫描
- `workflow`：腾讯云续期主流程
- `tencent`：TC3 签名与腾讯云 API 调用
- `cert`：证书安装与命令执行
- `web`：内置管理后台
- `util`：日志、JSON、网络工具

---

## 快速开始

```powershell
mvn clean package
java -jar target\ssl-auto-renew-1.0-SNAPSHOT-shaded.jar
```

然后访问：

```text
http://127.0.0.1:17932/
```

---

## 当前状态

从当前代码实现来看，项目已经具备可运行的基础续期能力与管理页面，适合作为轻量级自托管证书续期工具继续扩展。

后续可考虑增强：

- 更多云厂商支持
- 更完善的证书列表 API / 前端展示
- 配置热加载
- 更完整的自动化测试
- 更细粒度的权限与审计能力

