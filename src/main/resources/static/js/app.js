let activeTab = 'visual';
let configText = ''; // 源码编辑器的内容
let logInterval = null;

// ================= Tab 切换 =================

function switchTab(tab) {
    if (activeTab === tab) return;

    // 离开旧 Tab 时的同步
    if (activeTab === 'visual') {
        configText = syncVisualToText();
    } else if (activeTab === 'source') {
        configText = document.getElementById('config-source-editor').value;
    }

    activeTab = tab;
    document.querySelectorAll('.tab').forEach(el => el.classList.remove('active'));
    document.querySelectorAll('.tab-content').forEach(el => el.classList.remove('active'));

    document.getElementById('tab-' + tab).classList.add('active');
    document.getElementById('content-' + tab).classList.add('active');

    if (tab === 'visual') {
        renderVisual(configText);
    } else if (tab === 'source') {
        document.getElementById('config-source-editor').value = configText;
    } else if (tab === 'logs') {
        refreshLogs();
    }

    // 日志 Tab 开启/关闭定时刷新
    if (tab === 'logs') {
        startLogTimer();
    } else {
        stopLogTimer();
    }
}

// ================= 配置加载与保存 =================

async function loadConfig() {
    try {
        const resp = await fetch('/api/config', {cache: 'no-store'});
        if (resp.ok) {
            configText = await resp.text();
            if (activeTab === 'visual') {
                renderVisual(configText);
            } else if (activeTab === 'source') {
                document.getElementById('config-source-editor').value = configText;
            }
        }
    } catch (e) {
        console.error('加载配置失败', e);
    }
}

async function saveConfig(text) {
    const status = document.getElementById('config-status');
    status.innerText = '正在保存...';
    try {
        const resp = await fetch('/api/config', {
            method: 'POST',
            body: text
        });
        if (resp.ok) {
            status.innerText = '保存成功 (请重启服务生效)';
            status.className = 'status-text success';
            configText = text;
        } else {
            status.innerText = '保存失败: ' + await resp.text();
            status.className = 'status-text error';
        }
    } catch (e) {
        status.innerText = '保存异常: ' + e;
        status.className = 'status-text error';
    }
}

function saveConfigFromVisual() {
    const text = syncVisualToText();
    saveConfig(text);
}

function saveConfigFromSource() {
    const text = document.getElementById('config-source-editor').value;
    saveConfig(text);
}

// ================= 可视化编辑逻辑 =================

function parseConfigToMap(text) {
    const map = {};
    const lines = text.split('\n');
    lines.forEach(line => {
        const trimmed = line.trim();
        if (trimmed && !trimmed.startsWith('#') && trimmed.includes('=')) {
            const idx = line.indexOf('=');
            const key = line.substring(0, idx).trim();
            const val = line.substring(idx + 1).trim();
            map[key] = val;
        }
    });
    return map;
}

function renderVisual(text) {
    const container = document.getElementById('visual-container');
    container.innerHTML = '';
    const config = parseConfigToMap(text);

    // 辅助函数：创建表单组
    const createGroup = (label, key, type = 'text', hint = '') => {
        const val = config[key] || '';
        return `
            <div class="form-group">
                <label>${label}</label>
                <input type="${type}" data-key="${key}" value="${escapeHtml(val)}">
                ${hint ? `<div class="form-hint">${hint}</div>` : ''}
            </div>
        `;
    };

    const createSelect = (label, key, options) => {
        const val = config[key] || '';
        let optHtml = options.map(opt => `<option value="${opt.v}" ${val === opt.v ? 'selected' : ''}>${opt.t}</option>`).join('');
        return `
            <div class="form-group">
                <label>${label}</label>
                <select data-key="${key}">${optHtml}</select>
            </div>
        `;
    };

    let html = `
        <div class="muted" style="margin-bottom: 10px; font-weight: bold; border-bottom: 1px solid rgba(255,255,255,0.1); padding-bottom: 4px;">全局设置</div>
        <div class="grid-2">
            ${createGroup('扫描间隔 (秒)', 'app.scan.intervalSeconds', 'number', '多长时间扫描一次本地证书')}
            ${createGroup('续期阈值 (天)', 'app.renew.thresholdDays', 'number', '证书到期前多少天开始尝试续期')}
        </div>
        <div class="grid-2">
            ${createGroup('备份目录', 'app.backup.dir')}
            ${createGroup('日志目录', 'app.logs.dir')}
        </div>
        <div class="grid-2">
            ${createGroup('日志保留天数', 'app.log.retentionDays', 'number')}
            ${createGroup('全局重载命令', 'app.reload.command', 'text', '更新后执行的通用命令')}
        </div>

        <div class="muted" style="margin-top: 20px; margin-bottom: 10px; font-weight: bold; border-bottom: 1px solid rgba(255,255,255,0.1); padding-bottom: 4px;">Web 管理界面</div>
        <div class="grid-2">
            ${createSelect('启用 Web 界面', 'web.enabled', [{v: 'true', t: '是'}, {v: 'false', t: '否'}])}
            ${createGroup('绑定地址', 'web.bind')}
        </div>
        <div class="grid-2">
            ${createGroup('端口号', 'web.port', 'number')}
            ${createGroup('白名单 IP', 'web.ip.allowlist', 'text', 'CIDR 格式，逗号分隔')}
        </div>
        <div class="grid-2">
            ${createGroup('管理员用户名', 'web.admin.user')}
            ${createGroup('管理员密码', 'web.admin.password', 'password')}
        </div>
        <div class="grid-2">
            ${createGroup('登录失败尝试次数', 'web.auth.maxFailures', 'number')}
            ${createGroup('锁定时间 (分钟)', 'web.auth.banMinutes', 'number')}
        </div>

        <div class="muted" style="margin-top: 20px; margin-bottom: 10px; font-weight: bold; border-bottom: 1px solid rgba(255,255,255,0.1); padding-bottom: 4px;">账户列表 (Accounts)</div>
    `;

    const accountsStr = config['accounts'] || '';
    const accountNames = accountsStr.split(',').map(s => s.trim()).filter(s => s !== '');

    accountNames.forEach(name => {
        const prefix = `account.${name}.`;
        html += `
            <div class="account-item" data-account="${name}">
                <div class="account-header">
                    <div class="account-title">账户: ${escapeHtml(name)}</div>
                    <button class="btn-del" onclick="removeAccount('${escapeHtml(name)}')">删除账户</button>
                </div>
                <div class="grid-2">
                    ${createSelect('云服务商', prefix + 'provider', [{v: 'tencent', t: '腾讯云 (Tencent)'}])}
                    ${createGroup('扫描路径', prefix + 'scan.paths', 'text', '本地证书路径，分号 (;) 分隔')}
                </div>
                <div class="form-group">
                    ${createGroup('重载命令', prefix + 'reload.commands', 'text', '更新后执行，多条用 || 分隔')}
                </div>

                <div style="background: rgba(0,0,0,0.2); padding: 10px; border-radius: 4px; margin-top: 10px;">
                    <div class="muted" style="margin-bottom: 8px;">腾讯云 API 配置</div>
                    <div class="grid-2">
                        ${createGroup('Secret ID', prefix + 'tencent.secretId')}
                        ${createGroup('Secret Key', prefix + 'tencent.secretKey', 'password')}
                    </div>
                    <div class="grid-2">
                        ${createGroup('地域 (Region)', prefix + 'tencent.region')}
                        ${createGroup('验证域名', prefix + 'tencent.dnspod.domain', 'text', 'Dnspod 域名')}
                    </div>
                    <div class="grid-2">
                        ${createSelect('DV 验证方式', prefix + 'tencent.dvAuthMethod', [{v: 'DNS_AUTO', t: 'DNS 自动 (推荐)'}, {v: 'DNS', t: 'DNS 手动'}])}
                    </div>
                </div>
            </div>
        `;
    });

    container.innerHTML = html;
}

function syncVisualToText() {
    const container = document.getElementById('visual-container');
    const inputs = container.querySelectorAll('input, select');
    const visualMap = {};
    inputs.forEach(input => {
        const key = input.dataset.key;
        if (key) visualMap[key] = input.value;
    });

    const lines = configText.split('\n');
    const newLines = [];
    const processedKeys = new Set();

    // 尝试在原位置更新值，保留注释和格式
    lines.forEach(line => {
        const trimmed = line.trim();
        if (trimmed && !trimmed.startsWith('#') && trimmed.includes('=')) {
            const idx = line.indexOf('=');
            const key = line.substring(0, idx).trim();
            if (visualMap.hasOwnProperty(key)) {
                newLines.push(`${key}=${visualMap[key]}`);
                processedKeys.add(key);
                return;
            }
        }
        newLines.push(line);
    });

    // 处理新增的 Key (主要针对新增账户的情况)
    // 简单起见，如果 visualMap 中有但 newLines 中没有的，追加到末尾
    let hasNew = false;
    Object.keys(visualMap).forEach(key => {
        if (!processedKeys.has(key)) {
            if (!hasNew) {
                newLines.push('\n# Automatically added by visual editor');
                hasNew = true;
            }
            newLines.push(`${key}=${visualMap[key]}`);
        }
    });

    return newLines.join('\n');
}

function addAccount() {
    const name = prompt('请输入账户名:');
    if (!name || name.trim() === '') return;
    const trimmed = name.trim();

    const config = parseConfigToMap(configText);
    const names = config['accounts'] ? config['accounts'].split(',').map(s => s.trim()).filter(s => s !== '') : [];
    if (names.includes(trimmed)) {
        alert('账户名已存在');
        return;
    }

    names.push(trimmed);
    const visualMap = {};
    const inputs = document.querySelectorAll('#visual-container input, #visual-container select');
    inputs.forEach(input => {
        if (input.dataset.key) visualMap[input.dataset.key] = input.value;
    });
    visualMap['accounts'] = names.join(',');

    // 为新账户初始化默认值
    const prefix = `account.${trimmed}.`;
    visualMap[prefix + 'provider'] = 'tencent';
    visualMap[prefix + 'scan.paths'] = '';
    visualMap[prefix + 'reload.commands'] = '';
    visualMap[prefix + 'tencent.secretId'] = '';
    visualMap[prefix + 'tencent.secretKey'] = '';
    visualMap[prefix + 'tencent.region'] = 'ap-guangzhou';
    visualMap[prefix + 'tencent.dnspod.domain'] = '';
    visualMap[prefix + 'tencent.dvAuthMethod'] = 'DNS_AUTO';

    // 暂时用这种简便方式更新 configText 并重新渲染
    // 理想情况下应该是先 syncVisualToText 得到最新的，然后再加
    configText = syncVisualToText();
    // 修改 accounts 行
    const lines = configText.split('\n');
    let found = false;
    for (let i = 0; i < lines.length; i++) {
        if (lines[i].trim().startsWith('accounts=')) {
            lines[i] = `accounts=${names.join(',')}`;
            found = true;
            break;
        }
    }
    if (!found) lines.push(`accounts=${names.join(',')}`);

    lines.push(`\n# Account: ${trimmed}`);
    lines.push(`${prefix}provider=tencent`);
    lines.push(`${prefix}scan.paths=`);
    lines.push(`${prefix}reload.commands=`);
    lines.push(`${prefix}tencent.secretId=`);
    lines.push(`${prefix}tencent.secretKey=`);
    lines.push(`${prefix}tencent.region=ap-guangzhou`);
    lines.push(`${prefix}tencent.dnspod.domain=`);
    lines.push(`${prefix}tencent.dvAuthMethod=DNS_AUTO`);

    configText = lines.join('\n');
    renderVisual(configText);
}

function removeAccount(name) {
    if (!confirm(`确定删除账户 ${name} 吗？`)) return;

    configText = syncVisualToText();
    const config = parseConfigToMap(configText);
    const names = config['accounts'] ? config['accounts'].split(',').map(s => s.trim()).filter(s => s !== '' && s !== name) : [];

    const lines = configText.split('\n');
    const newLines = [];
    const prefix = `account.${name}.`;

    lines.forEach(line => {
        const trimmed = line.trim();
        if (trimmed.startsWith('accounts=')) {
            newLines.push(`accounts=${names.join(',')}`);
            return;
        }
        if (trimmed.startsWith(prefix)) return;
        newLines.push(line);
    });

    configText = newLines.join('\n');
    renderVisual(configText);
}

// ================= 日志逻辑 =================

async function refreshLogs() {
    const listResp = await fetch('/api/logs/list', {cache: 'no-store'});
    if (listResp.ok) {
        const files = await listResp.json();
        const select = document.getElementById('log-file-select');
        const currentVal = select.value;
        select.innerHTML = files.map(f => `<option value="${f}">${f}</option>`).join('');
        if (currentVal && files.includes(currentVal)) {
            select.value = currentVal;
        } else if (files.length > 0) {
            select.value = files[0];
            loadLogFile(files[0]);
        }
    }
}

async function loadLogFile(fileName) {
    if (!fileName) return;
    const body = document.getElementById('log-body');
    try {
        const resp = await fetch(`/api/logs/view?file=${encodeURIComponent(fileName)}`, {cache: 'no-store'});
        if (resp.ok) {
            body.innerText = await resp.text();
            body.scrollTop = body.scrollHeight;
        } else {
            body.innerText = '加载日志失败: ' + resp.status;
        }
    } catch (e) {
        body.innerText = '加载日志异常: ' + e;
    }
}

function startLogTimer() {
    stopLogTimer();
    logInterval = setInterval(() => {
        const select = document.getElementById('log-file-select');
        // 只有在选择第一个（通常是最新日志）时才自动刷新
        if (select.selectedIndex === 0) {
            loadLogFile(select.value);
        }
    }, 3000);
}

function stopLogTimer() {
    if (logInterval) {
        clearInterval(logInterval);
        logInterval = null;
    }
}

// ================= 系统监控 =================

async function updateHealth() {
    const resp = await fetch('/api/health', {cache: 'no-store'});
    const el = document.getElementById('health');
    if (resp.ok) {
        el.className = 'badge ok';
        el.innerText = '运行中';
    } else {
        el.className = 'badge warn';
        el.innerText = '异常';
    }
}

async function updateCerts() {
    // 假设原有逻辑
    try {
        // 这里只是示意，保持原有逻辑可能需要调用 fetch('/api/certs')
        // 由于之前代码没给这个 API，我保持占位
    } catch (e) {}
}

// ================= 通用工具 =================

function escapeHtml(str) {
    if (typeof str !== 'string') return '';
    return str.replace(/&/g, "&amp;").replace(/</g, "&lt;").replace(/>/g, "&gt;").replace(/"/g, "&quot;").replace(/'/g, "&#039;");
}

window.onload = () => {
    updateHealth();
    setInterval(updateHealth, 10000);
    loadConfig();
};
