// 页面运行时状态。
let activeTab = 'visual';
let activeVisualSection = 'server';
let activeScopedAccountFilter = 'all';
let configText = '';
let refreshTimer = null;
let logRefreshSeconds = 30;
let latestCertificatePayload = null;

// 页面静态配置与提示文案。
const LOG_INTERVAL_OPTIONS = [1, 5, 10, 30, 60];
const VISUAL_SECTIONS = ['server', 'certificate', 'account'];
const SECTION_LABELS = {
    server: '服务器配置',
    certificate: '证书配置',
    account: '账号配置'
};
const SELECT_OPTIONS = {
    'web.enabled': [{v: 'true', t: 'true'}, {v: 'false', t: 'false'}],
    'web.ui.theme': [{v: 'light', t: '浅色'}, {v: 'dark', t: '深色'}],
    'web.ui.logRefreshIntervalSeconds': LOG_INTERVAL_OPTIONS.map(v => ({v: String(v), t: `${v} 秒`})),
    'account.__provider__': [{v: 'tencent', t: 'tencent'}],
    'account.__dvAuthMethod__': [{v: 'DNS_AUTO', t: 'DNS_AUTO'}, {v: 'DNS', t: 'DNS'}],
    '__boolean__': [{v: 'true', t: 'true'}, {v: 'false', t: 'false'}]
};
const CONFIG_HINTS = {
    'app.scan.intervalSeconds': '定时扫描间隔（秒）',
    'app.renew.thresholdDays': '证书剩余天数小于等于该值时尝试续期',
    'app.backup.dir': '证书备份目录',
    'app.logs.dir': '运行日志目录',
    'app.log.retentionDays': '普通运行日志保留天数',
    'app.reload.command': '全局重载命令',
    'web.enabled': '是否启用内置管理后台',
    'web.bind': 'Web 监听地址',
    'web.port': 'Web 监听端口',
    'web.ip.allowlist': 'CIDR 白名单，逗号分隔',
    'web.admin.user': 'Basic Auth 用户名',
    'web.admin.password': 'Basic Auth 密码',
    'web.auth.maxFailures': '连续失败次数上限',
    'web.auth.banMinutes': '达到上限后的封禁分钟数',
    'web.ui.theme': '默认界面主题',
    'web.ui.logRefreshIntervalSeconds': '日志页默认自动刷新间隔',
    'accounts': '已启用账户名，逗号分隔'
};
const CERT_TOGGLE_KEY_PATTERN = /^account\.([^.]+)\.cert\.([a-f0-9]+)\.renew\.enabled$/i;

// Tab 与页面状态切换。
function switchTab(tab) {
    commitCurrentEditorState();
    if (activeTab === tab) {
        refreshActiveTab();
        startActiveRefreshTimer();
        return;
    }

    activeTab = tab;
    document.querySelectorAll('.tab').forEach(el => el.classList.remove('active'));
    document.querySelectorAll('.tab-content').forEach(el => el.classList.remove('active'));
    document.getElementById('tab-' + tab).classList.add('active');
    document.getElementById('content-' + tab).classList.add('active');

    if (tab === 'visual') {
        renderVisual(configText);
    } else if (tab === 'source') {
        syncSourceEditorFromConfigText();
    }

    refreshActiveTab();
    startActiveRefreshTimer();
}

function switchVisualSection(section) {
    if (!VISUAL_SECTIONS.includes(section)) return;
    commitCurrentEditorState();
    activeVisualSection = section;
    if (activeScopedAccountFilter !== 'all' && !getAccountNames(parseConfigToMap(configText)).includes(activeScopedAccountFilter)) {
        activeScopedAccountFilter = 'all';
    }
    renderVisual(configText);
}

function changeScopedAccountFilter(value) {
    commitCurrentEditorState();
    activeScopedAccountFilter = value || 'all';
    renderVisual(configText);
}

function commitCurrentEditorState() {
    if (activeTab === 'visual') {
        configText = syncVisibleVisualRowsToText(configText);
        syncSourceEditorFromConfigText();
    } else if (activeTab === 'source') {
        configText = getSourceEditorValue();
    }
}

function refreshActiveTab() {
    if (activeTab === 'logs') {
        refreshLogs(true);
    } else if (activeTab === 'certificates') {
        refreshCertificates(true);
    } else if (activeTab === 'login-audit') {
        refreshLoginAudit(true);
    }
}

// 配置文件加载与保存。
async function loadConfig() {
    try {
        const resp = await fetch('/api/config', {cache: 'no-store'});
        if (!resp.ok) {
            throw new Error(await resp.text());
        }
        configText = await resp.text();
        applyUiPreferencesFromConfig(configText);
        syncSourceEditorFromConfigText();
        if (activeTab === 'visual') {
            renderVisual(configText);
        }
        setConfigStatus('配置已加载', 'success');
        setStatusMessage('配置加载成功');
        await refreshCertificates(false);
    } catch (e) {
        console.error('加载配置失败', e);
        setConfigStatus('加载配置失败: ' + e, 'error');
        setStatusMessage('配置加载失败');
    }
}

async function saveConfig(text, successMessage) {
    setConfigStatus('正在保存...', '');
    try {
        const resp = await fetch('/api/config', {
            method: 'POST',
            body: text
        });
        if (!resp.ok) {
            throw new Error(await resp.text());
        }
        const message = successMessage || await resp.text();
        configText = text;
        applyUiPreferencesFromConfig(configText);
        syncSourceEditorFromConfigText();
        if (activeTab === 'visual') {
            renderVisual(configText);
        }
        setConfigStatus(message, 'success');
        setStatusMessage('配置已保存');
        await refreshCertificates(false);
    } catch (e) {
        console.error('保存配置失败', e);
        setConfigStatus('保存失败: ' + e, 'error');
        setStatusMessage('配置保存失败');
    }
}

function saveCurrentVisualSection() {
    commitCurrentEditorState();
    saveConfig(configText, `${SECTION_LABELS[activeVisualSection]}已保存`);
}

function saveConfigFromSource() {
    configText = getSourceEditorValue();
    saveConfig(configText);
}

// properties 文本解析与结构归类。
function parseConfigToMap(text) {
    const map = {};
    normalizeText(text).split('\n').forEach(line => {
        const trimmed = line.trim();
        if (!trimmed || trimmed.startsWith('#') || trimmed.startsWith('!')) return;
        const idx = findSeparatorIndex(line);
        if (idx < 0) return;
        const key = line.substring(0, idx).trim();
        const val = line.substring(idx + 1).trim();
        if (key) map[key] = val;
    });
    return map;
}

function parseConfigDocument(text) {
    return normalizeText(text).split('\n').map((line, index) => ({...parseDocumentLine(line), sourceIndex: index}));
}

function parseDocumentLine(line) {
    const trimmed = line.trim();
    if (!trimmed) {
        return {type: 'blank', raw: line};
    }
    if (trimmed.startsWith('#') || trimmed.startsWith('!')) {
        return {
            type: 'comment',
            marker: trimmed.startsWith('!') ? '!' : '#',
            value: line.replace(/^\s*[#!]\s?/, ''),
            raw: line
        };
    }
    const idx = findSeparatorIndex(line);
    if (idx < 0) {
        return {type: 'raw', value: line, raw: line};
    }
    return {
        type: 'property',
        key: line.substring(0, idx).trim(),
        value: line.substring(idx + 1).replace(/^\s+/, ''),
        raw: line
    };
}

function enrichConfigDocument(text) {
    const lines = parseConfigDocument(text);
    const propertySections = lines.map(line => line.type === 'property' ? classifyLineSection(line.key) : null);
    const propertyAccounts = lines.map(line => line.type === 'property' ? extractAccountName(line.key) : null);

    return lines.map((line, index) => {
        const enriched = {...line};
        if (line.type === 'property') {
            enriched.section = propertySections[index];
            enriched.accountName = propertyAccounts[index];
            return enriched;
        }
        const prev = findNeighborMetadata(propertySections, propertyAccounts, index, -1);
        const next = findNeighborMetadata(propertySections, propertyAccounts, index, 1);
        const preferred = chooseNeighbor(prev, next);
        enriched.section = preferred.section || 'server';
        enriched.accountName = preferred.accountName || null;
        return enriched;
    });
}

function findNeighborMetadata(sections, accounts, start, step) {
    for (let i = start + step; i >= 0 && i < sections.length; i += step) {
        if (sections[i]) {
            return {section: sections[i], accountName: accounts[i]};
        }
    }
    return {section: null, accountName: null};
}

function chooseNeighbor(prev, next) {
    if (prev.section && next.section && prev.section === next.section) {
        return next.accountName ? next : prev;
    }
    if (next.section) return next;
    if (prev.section) return prev;
    return {section: 'server', accountName: null};
}

function classifyLineSection(key) {
    if (key === 'app.renew.thresholdDays' || /^account\.[^.]+\.cert\.[^.]+\.renew\.enabled$/i.test(key)) {
        return 'certificate';
    }
    if (key === 'accounts') {
        return 'account';
    }
    if (/^account\.[^.]+\./i.test(key)) {
        return /^account\.[^.]+\.cert\./i.test(key) ? 'certificate' : 'account';
    }
    if (key.startsWith('app.') || key.startsWith('web.')) {
        return 'server';
    }
    return 'server';
}

function extractAccountName(key) {
    const match = /^account\.([^.]+)\./i.exec(key || '');
    return match ? match[1] : null;
}

function getVisibleVisualLines(text) {
    const documentLines = enrichConfigDocument(text);
    return documentLines.filter(line => shouldDisplayLine(line));
}

function shouldDisplayLine(line) {
    if (line.section !== activeVisualSection) {
        return false;
    }
    if (activeVisualSection === 'server') {
        return true;
    }
    if (activeVisualSection === 'certificate') {
        if (line.type === 'property' && line.key === 'app.renew.thresholdDays') {
            return true;
        }
        return matchesScopedAccountFilter(line);
    }
    if (activeVisualSection === 'account') {
        if (line.type === 'property' && line.key === 'accounts') {
            return activeScopedAccountFilter === 'all';
        }
        return matchesScopedAccountFilter(line);
    }
    return true;
}

function matchesScopedAccountFilter(line) {
    if (activeScopedAccountFilter === 'all') {
        return true;
    }
    return line.accountName === activeScopedAccountFilter;
}

// 可视化配置渲染。
function renderVisual(text) {
    renderVisualSectionTabs();
    renderVisualToolbar(text);
    renderVisualGrid(text);
}

function renderVisualSectionTabs() {
    document.querySelectorAll('.visual-section-tab').forEach(el => {
        el.classList.toggle('active', el.dataset.section === activeVisualSection);
    });
}

function renderVisualToolbar(text) {
    const container = document.getElementById('visual-section-toolbar');
    if (!container) return;
    const config = parseConfigToMap(text);
    const accountNames = getAccountNames(config);
    const canFilterAccounts = activeVisualSection === 'account' || activeVisualSection === 'certificate';
    if (activeScopedAccountFilter !== 'all' && !accountNames.includes(activeScopedAccountFilter)) {
        activeScopedAccountFilter = 'all';
    }

    container.innerHTML = `
        <div class="toolbar-group">
            ${activeVisualSection === 'account' ? `
                <button class="secondary" onclick="addAccount()">+ 新增账户</button>
                <select id="remove-account-select" aria-label="选择要删除的账户" style="min-width: 180px;">
                    ${accountNames.length ? accountNames.map(name => `<option value="${escapeHtml(name)}">${escapeHtml(name)}</option>`).join('') : '<option value="">暂无账户</option>'}
                </select>
                <button class="secondary" onclick="removeSelectedAccount()" ${accountNames.length ? '' : 'disabled'}>删除选中账户</button>
            ` : ''}
            ${canFilterAccounts ? `
                <label class="inline-filter-label">账号筛选</label>
                <select id="visual-account-filter" aria-label="筛选账号配置" onchange="changeScopedAccountFilter(this.value)" style="min-width: 200px;">
                    <option value="all">全部账号</option>
                    ${accountNames.map(name => `<option value="${escapeHtml(name)}" ${name === activeScopedAccountFilter ? 'selected' : ''}>${escapeHtml(name)}</option>`).join('')}
                </select>
            ` : ''}
        </div>
        <div class="toolbar-group">
            <span id="visual-config-status" class="status-text"></span>
            <button class="primary" onclick="saveCurrentVisualSection()">保存${SECTION_LABELS[activeVisualSection]}</button>
        </div>
    `;
}

function renderVisualGrid(text) {
    const container = document.getElementById('visual-container');
    if (!container) return;
    const visibleLines = getVisibleVisualLines(text);
    if (!visibleLines.length) {
        container.innerHTML = '<div class="empty-state">当前分组下没有可显示的配置项</div>';
        return;
    }

    let lastDividerKey = null;
    const rows = [];
    for (const line of visibleLines) {
        const dividerKey = getDividerKey(line);
        if (dividerKey && dividerKey !== lastDividerKey) {
            rows.push(renderDivider(dividerKey));
            lastDividerKey = dividerKey;
        }
        rows.push(renderVisualRow(line));
    }

    container.innerHTML = `
        <div class="visual-grid-header">
            <div>Key</div>
            <div>Value</div>
            <div>说明</div>
        </div>
        <div class="visual-grid-body">${rows.join('')}</div>
    `;
}

function getDividerKey(line) {
    if (activeScopedAccountFilter !== 'all') return null;
    if ((activeVisualSection === 'account' || activeVisualSection === 'certificate') && line.accountName) {
        return line.accountName;
    }
    return null;
}

function renderDivider(accountName) {
    return `<div class="visual-divider">账号：${escapeHtml(accountName)}</div>`;
}

function renderVisualRow(line) {
    if (line.type === 'blank') {
        return `<div class="visual-row visual-row-blank" data-line-type="blank" data-source-index="${line.sourceIndex}"><div></div><div class="blank-separator"></div><div></div></div>`;
    }
    if (line.type === 'comment') {
        return `
            <div class="visual-row comment" data-line-type="comment" data-source-index="${line.sourceIndex}" data-marker="${escapeHtml(line.marker || '#')}">
                <div class="visual-col key">${escapeHtml(line.marker || '#')} 注释</div>
                <div class="visual-col value"><input data-role="comment" aria-label="编辑注释" type="text" value="${escapeHtml(singleLine(line.value || ''))}"></div>
                <div class="visual-col desc">单行注释，保存时会保留为注释行</div>
            </div>
        `;
    }
    if (line.type === 'raw') {
        return `
            <div class="visual-row raw" data-line-type="raw" data-source-index="${line.sourceIndex}">
                <div class="visual-col key">原始行</div>
                <div class="visual-col value"><input data-role="raw" aria-label="编辑原始行" type="text" value="${escapeHtml(singleLine(line.value || ''))}"></div>
                <div class="visual-col desc">无法识别为 key=value 的原始内容</div>
            </div>
        `;
    }
    const displayMeta = getDisplayMetadataForConfigKey(line.key);
    return `
        <div class="visual-row property" data-line-type="property" data-source-index="${line.sourceIndex}" data-key="${escapeHtml(line.key)}">
            <div class="visual-col key">${escapeHtml(displayMeta.label)}</div>
            <div class="visual-col value">${buildValueEditor(line.key, line.value)}</div>
            <div class="visual-col desc">${escapeHtml(displayMeta.description)}</div>
        </div>
    `;
}

function buildValueEditor(key, value) {
    const options = getOptionsForKey(key);
    const stringValue = value ?? '';
    if (options) {
        return `
            <select data-role="value" aria-label="编辑 ${escapeHtml(key)}">
                ${options.map(opt => `<option value="${escapeHtml(opt.v)}" ${opt.v === stringValue ? 'selected' : ''}>${escapeHtml(opt.t)}</option>`).join('')}
            </select>
        `;
    }
    if (isMultilineKey(key) || String(stringValue).length > 120) {
        return `<textarea data-role="value" aria-label="编辑 ${escapeHtml(key)}" rows="2">${escapeHtml(stringValue)}</textarea>`;
    }
    return `<input data-role="value" aria-label="编辑 ${escapeHtml(key)}" type="${inferInputType(key)}" value="${escapeHtml(stringValue)}">`;
}

function syncVisibleVisualRowsToText(text) {
    const container = document.getElementById('visual-container');
    if (!container) return text;
    const normalized = normalizeText(text);
    const hasTrailingNewline = normalized.endsWith('\n');
    const rawLines = normalized.split('\n');
    if (hasTrailingNewline) {
        rawLines.pop();
    }

    container.querySelectorAll('.visual-row[data-source-index]').forEach(row => {
        const sourceIndex = Number(row.dataset.sourceIndex);
        if (Number.isNaN(sourceIndex) || sourceIndex < 0 || sourceIndex >= rawLines.length) return;
        const type = row.dataset.lineType;
        if (type === 'blank') {
            rawLines[sourceIndex] = '';
            return;
        }
        if (type === 'comment') {
            const marker = row.dataset.marker || '#';
            const value = singleLine((row.querySelector('[data-role="comment"]') || {}).value || '');
            rawLines[sourceIndex] = value ? `${marker} ${value}` : marker;
            return;
        }
        if (type === 'raw') {
            rawLines[sourceIndex] = singleLine((row.querySelector('[data-role="raw"]') || {}).value || '');
            return;
        }
        const key = row.dataset.key;
        const control = row.querySelector('[data-role="value"]');
        rawLines[sourceIndex] = `${key}=${sanitizePropertyValue(control ? control.value : '')}`;
    });

    const rebuilt = rawLines.join('\n');
    return hasTrailingNewline || rawLines.length ? rebuilt + '\n' : rebuilt;
}

function addAccount() {
    commitCurrentEditorState();
    const input = prompt('请输入账户名（建议使用字母、数字、-、_）:');
    if (!input) return;
    const name = input.trim();
    if (!name) return;
    if (!/^[A-Za-z0-9_-]+$/.test(name)) {
        alert('账户名仅支持字母、数字、-、_');
        return;
    }

    const config = parseConfigToMap(configText);
    const names = getAccountNames(config);
    if (names.includes(name)) {
        alert('账户名已存在');
        return;
    }
    names.push(name);

    const lines = normalizeText(configText).split('\n');
    let updatedAccounts = false;
    for (let i = 0; i < lines.length; i++) {
        const parsed = parseDocumentLine(lines[i]);
        if (parsed.type === 'property' && parsed.key === 'accounts') {
            lines[i] = `accounts=${names.join(',')}`;
            updatedAccounts = true;
            break;
        }
    }
    if (!updatedAccounts) {
        lines.push('accounts=' + names.join(','));
    }

    lines.push('');
    lines.push(`# Account: ${name}`);
    lines.push(`account.${name}.provider=tencent`);
    lines.push(`account.${name}.scan.paths=`);
    lines.push(`account.${name}.reload.commands=`);
    lines.push(`account.${name}.tencent.secretId=`);
    lines.push(`account.${name}.tencent.secretKey=`);
    lines.push(`account.${name}.tencent.region=ap-guangzhou`);
    lines.push(`account.${name}.tencent.dnspod.domain=`);
    lines.push(`account.${name}.tencent.dvAuthMethod=DNS_AUTO`);
    lines.push(`account.${name}.tencent.recordLine=默认`);
    lines.push(`account.${name}.tencent.recordTtl=600`);
    lines.push(`account.${name}.tencent.deleteOldTxt=true`);
    lines.push(`account.${name}.tencent.api.sleepMs=200`);
    lines.push(`account.${name}.tencent.api.maxRetries=3`);

    configText = lines.join('\n');
    activeScopedAccountFilter = name;
    syncSourceEditorFromConfigText();
    renderVisual(configText);
    setConfigStatus(`已新增账户 ${name}，记得保存配置`, 'success');
}

function removeSelectedAccount() {
    commitCurrentEditorState();
    const select = document.getElementById('remove-account-select');
    if (!select || !select.value) {
        alert('请选择要删除的账户');
        return;
    }
    removeAccount(select.value);
}

function removeAccount(name) {
    if (!confirm(`确定删除账户 ${name} 吗？`)) return;

    const config = parseConfigToMap(configText);
    const names = getAccountNames(config).filter(item => item !== name);
    const prefix = `account.${name}.`;
    const lines = normalizeText(configText).split('\n');
    const newLines = [];

    lines.forEach(line => {
        const parsed = parseDocumentLine(line);
        if (parsed.type === 'property' && parsed.key === 'accounts') {
            newLines.push(`accounts=${names.join(',')}`);
            return;
        }
        if (parsed.type === 'property' && parsed.key.startsWith(prefix)) {
            return;
        }
        const trimmed = line.trim();
        if (trimmed === `# Account: ${name}` || trimmed === `! Account: ${name}`) {
            return;
        }
        newLines.push(line);
    });

    configText = cleanupExtraBlankLines(newLines.join('\n'));
    activeScopedAccountFilter = 'all';
    syncSourceEditorFromConfigText();
    renderVisual(configText);
    setConfigStatus(`已删除账户 ${name}，记得保存配置`, 'success');
}

// 日志、审计与证书状态刷新。
async function refreshLogs(loadSelected = true) {
    const select = document.getElementById('log-file-select');
    const body = document.getElementById('log-body');
    if (!select || !body) return;

    try {
        const listResp = await fetch('/api/logs/list', {cache: 'no-store'});
        if (!listResp.ok) throw new Error(await listResp.text());
        const files = await listResp.json();
        const currentVal = select.value;
        select.innerHTML = files.map(f => `<option value="${escapeHtml(f)}">${escapeHtml(f)}</option>`).join('');
        const nextValue = currentVal && files.includes(currentVal) ? currentVal : (files[0] || '');
        select.value = nextValue;
        if (!nextValue) {
            body.textContent = '暂无运行日志';
            return;
        }
        if (loadSelected) {
            await loadLogFile(nextValue, true);
        }
    } catch (e) {
        console.error('刷新日志列表失败', e);
        body.textContent = '刷新日志失败: ' + e;
    }
}

async function loadLogFile(fileName, scrollToBottom = true) {
    if (!fileName) return;
    const body = document.getElementById('log-body');
    if (!body) return;
    try {
        const resp = await fetch(`/api/logs/view?file=${encodeURIComponent(fileName)}`, {cache: 'no-store'});
        if (!resp.ok) throw new Error(await resp.text());
        body.textContent = await resp.text();
        if (scrollToBottom) {
            requestAnimationFrame(() => {
                body.scrollTop = body.scrollHeight;
            });
        }
    } catch (e) {
        body.textContent = '加载日志失败: ' + e;
    }
}

async function refreshLoginAudit(scrollToBottom = true) {
    const body = document.getElementById('login-audit-body');
    if (!body) return;
    try {
        const resp = await fetch('/api/login-audit', {cache: 'no-store'});
        if (!resp.ok) throw new Error(await resp.text());
        body.textContent = await resp.text() || '暂无登录审计日志';
        if (scrollToBottom) {
            requestAnimationFrame(() => {
                body.scrollTop = body.scrollHeight;
            });
        }
    } catch (e) {
        body.textContent = '加载登录日志失败: ' + e;
    }
}

async function refreshCertificates(updateStatus) {
    const summaryContainer = document.getElementById('certs-container');
    const detailsContainer = document.getElementById('cert-details-container');
    try {
        const resp = await fetch('/api/certs', {cache: 'no-store'});
        if (!resp.ok) throw new Error(await resp.text());
        latestCertificatePayload = await resp.json();
        renderCertificateSummary(latestCertificatePayload);
        renderCertificateDetails(latestCertificatePayload);
        if (activeTab === 'visual' && activeVisualSection === 'certificate') {
            renderVisual(configText);
        }
        if (updateStatus) {
            setStatusMessage(`已刷新本地证书状态，共 ${latestCertificatePayload.total || 0} 个证书`);
        }
    } catch (e) {
        console.error('加载证书状态失败', e);
        if (summaryContainer) {
            summaryContainer.innerHTML = `<div class="empty-state error">加载证书状态失败: ${escapeHtml(String(e))}</div>`;
        }
        if (detailsContainer) {
            detailsContainer.innerHTML = `<div class="empty-state error">加载证书详情失败: ${escapeHtml(String(e))}</div>`;
        }
        if (updateStatus) {
            setStatusMessage('本地证书状态加载失败');
        }
    }
}

// 证书展示与证书级开关控制。
function renderCertificateSummary(data) {
    const container = document.getElementById('certs-container');
    if (!container) return;
    const items = Array.isArray(data.items) ? data.items : [];
    const topExpiring = items.slice(0, 5);
    container.innerHTML = `
        <div class="summary-grid compact">
            <div class="summary-card"><div class="summary-label">证书总数</div><div class="summary-value">${data.total || 0}</div></div>
            <div class="summary-card"><div class="summary-label">启用续期</div><div class="summary-value ok">${data.enabled || 0}</div></div>
            <div class="summary-card"><div class="summary-label">关闭续期</div><div class="summary-value warn">${data.disabled || 0}</div></div>
            <div class="summary-card"><div class="summary-label">临近到期</div><div class="summary-value warn">${data.expiring || 0}</div></div>
        </div>
        <div class="summary-subtitle">最近扫描: ${escapeHtml(formatDateTime(data.scannedAt))}</div>
        ${topExpiring.length ? `
            <div class="list-stack">
                ${topExpiring.map(item => `
                    <div class="list-item">
                        <div>
                            <div class="list-title">${escapeHtml(item.primaryDomain || displayCertFileNames(item) || '-')}</div>
                            <div class="list-subtitle">${escapeHtml(item.accountName || '-')} · ${escapeHtml(displayCertFileNames(item) || '-')}</div>
                        </div>
                        <div class="cert-badge ${badgeClassForCert(item)}">${escapeHtml(formatDaysLeft(item.daysLeft, item.expired))}</div>
                    </div>
                `).join('')}
            </div>` : '<div class="empty-state">当前未扫描到本地证书</div>'}
        ${renderCertificateErrors(data.errors)}
    `;
}

function renderCertificateDetails(data) {
    const container = document.getElementById('cert-details-container');
    if (!container) return;
    const items = Array.isArray(data.items) ? data.items : [];
    const accounts = Array.isArray(data.accounts) ? data.accounts : [];

    if (!items.length) {
        container.innerHTML = `
            <div class="summary-grid compact">
                ${accounts.map(account => `
                    <div class="summary-card">
                        <div class="summary-label">${escapeHtml(account.accountName || '-')}</div>
                        <div class="summary-note">总数 ${account.total || 0} / 启用 ${account.enabled || 0}</div>
                    </div>
                `).join('')}
            </div>
            <div class="empty-state">当前未扫描到任何本地证书</div>
            ${renderCertificateErrors(data.errors)}
        `;
        return;
    }

    container.innerHTML = `
        <div class="summary-grid compact">
            ${accounts.map(account => `
                <div class="summary-card">
                    <div class="summary-label">${escapeHtml(account.accountName || '-')}</div>
                    <div class="summary-note">总数 ${account.total || 0} · 启用 ${account.enabled || 0} · 关闭 ${account.disabled || 0}</div>
                </div>
            `).join('')}
        </div>
        <div class="cert-card-grid">
            ${items.map(item => renderCertificateCard(item)).join('')}
        </div>
        ${renderCertificateErrors(data.errors)}
    `;

    container.querySelectorAll('.cert-toggle-input').forEach(input => {
        input.addEventListener('change', async event => {
            await handleCertificateToggle(event.currentTarget);
        });
    });
}

function renderCertificateCard(item) {
    const sanList = Array.isArray(item.subjectAlternativeNames) ? item.subjectAlternativeNames : [];
    const fileNames = Array.isArray(item.fileNames) ? item.fileNames : [item.fileName].filter(Boolean);
    const certPaths = Array.isArray(item.certPaths) ? item.certPaths : [item.certPath].filter(Boolean);
    return `
        <div class="cert-card">
            <div class="cert-card-header">
                <div>
                    <div class="cert-title">${escapeHtml(item.primaryDomain || displayCertFileNames(item) || '-')}</div>
                    <div class="cert-subtitle">${escapeHtml(item.accountName || '-')} · ${escapeHtml(displayCertFileNames(item) || '-')}</div>
                </div>
                <div class="cert-header-actions">
                    <div class="cert-badge ${badgeClassForCert(item)}">${escapeHtml(formatDaysLeft(item.daysLeft, item.expired))}</div>
                    <label class="toggle-pill">
                        <input class="cert-toggle-input" type="checkbox" ${item.enabled ? 'checked' : ''}
                               data-account="${escapeHtml(item.accountName || '')}"
                               data-cert-paths="${escapeHtml(JSON.stringify(certPaths))}">
                        <span>${item.enabled ? '已启用续期' : '已关闭续期'}</span>
                    </label>
                </div>
            </div>
            <div class="detail-grid">
                <div class="detail-item"><span>主域名</span><strong>${escapeHtml(item.primaryDomain || '-')}</strong></div>
                <div class="detail-item"><span>CN</span><strong>${escapeHtml(item.commonName || '-')}</strong></div>
                <div class="detail-item"><span>生效时间</span><strong>${escapeHtml(formatDateTime(item.notBefore))}</strong></div>
                <div class="detail-item"><span>到期时间</span><strong>${escapeHtml(formatDateTime(item.notAfter))}</strong></div>
                <div class="detail-item full"><span>证书文件</span><strong>${escapeHtml(fileNames.join(', ') || '-')}</strong></div>
                <div class="detail-item full"><span>SAN 域名</span><strong>${escapeHtml(sanList.length ? sanList.join(', ') : '-')}</strong></div>
                <div class="detail-item full"><span>Subject</span><strong>${escapeHtml(item.subjectDn || '-')}</strong></div>
                <div class="detail-item full"><span>Issuer</span><strong>${escapeHtml(item.issuerDn || '-')}</strong></div>
                <div class="detail-item full"><span>证书路径</span><strong>${escapeHtml(certPaths.join(' ; ') || '-')}</strong></div>
                <div class="detail-item full"><span>私钥路径</span><strong>${escapeHtml(item.keyPath || '-')}</strong></div>
            </div>
        </div>
    `;
}

async function handleCertificateToggle(input) {
    const accountName = input.dataset.account;
    const certPaths = parseJsonArray(input.dataset.certPaths);
    const enabled = input.checked;
    input.disabled = true;
    try {
        const resp = await fetch('/api/certs/toggle', {
            method: 'POST',
            headers: {'Content-Type': 'application/json'},
            body: JSON.stringify({accountName, certPaths, enabled})
        });
        if (!resp.ok) throw new Error(await resp.text());
        setStatusMessage(`${enabled ? '已启用' : '已关闭'}证书续期: ${accountName}`);
        await refreshCertificates(false);
    } catch (e) {
        input.checked = !enabled;
        alert('更新证书续期开关失败: ' + e);
    } finally {
        input.disabled = false;
    }
}

// 页面运行状态与用户偏好同步。
async function updateHealth() {
    const el = document.getElementById('health');
    if (!el) return;
    try {
        const resp = await fetch('/api/health', {cache: 'no-store'});
        if (resp.ok) {
            el.className = 'badge ok';
            el.textContent = '运行中';
        } else {
            el.className = 'badge warn';
            el.textContent = '异常';
        }
    } catch (e) {
        el.className = 'badge warn';
        el.textContent = '离线';
    }
}

function applyUiPreferencesFromConfig(text) {
    const config = parseConfigToMap(text);
    const theme = normalizeTheme(config['web.ui.theme'] || 'light');
    applyTheme(theme);
    logRefreshSeconds = normalizeRefreshInterval(config['web.ui.logRefreshIntervalSeconds'] || '30');
    syncThemeSelectors(theme);
    syncRefreshSelectors();
    startActiveRefreshTimer();
}

function changeTheme(theme) {
    commitCurrentEditorState();
    configText = setConfigKeyInText(configText, 'web.ui.theme', normalizeTheme(theme));
    applyUiPreferencesFromConfig(configText);
    if (activeTab === 'visual') renderVisual(configText);
    syncSourceEditorFromConfigText();
    setConfigStatus('主题已修改，保存后将成为新的默认主题', 'success');
}

function changeRefreshInterval(value) {
    logRefreshSeconds = normalizeRefreshInterval(value);
    syncRefreshSelectors();
    startActiveRefreshTimer();
    setStatusMessage(`日志自动刷新间隔已切换为 ${logRefreshSeconds} 秒（当前仅本页生效）`);
}

function startActiveRefreshTimer() {
    stopRefreshTimer();
    if (activeTab !== 'logs' && activeTab !== 'login-audit') {
        return;
    }
    refreshTimer = setInterval(() => {
        if (activeTab === 'logs') {
            refreshLogs(true);
        } else if (activeTab === 'login-audit') {
            refreshLoginAudit(true);
        }
    }, logRefreshSeconds * 1000);
}

function stopRefreshTimer() {
    if (refreshTimer) {
        clearInterval(refreshTimer);
        refreshTimer = null;
    }
}

function syncSourceEditorFromConfigText() {
    const editor = document.getElementById('config-source-editor');
    if (editor) {
        editor.value = configText;
    }
}

function getSourceEditorValue() {
    const editor = document.getElementById('config-source-editor');
    return editor ? editor.value : configText;
}

function setConfigStatus(message, type) {
    ['config-status', 'visual-config-status'].forEach(id => {
        const el = document.getElementById(id);
        if (!el) return;
        el.textContent = message || '';
        el.className = 'status-text' + (type ? ` ${type}` : '');
    });
}

function setStatusMessage(message) {
    const el = document.getElementById('status-msg');
    if (el) el.textContent = message;
}

function syncThemeSelectors(theme) {
    document.querySelectorAll('.theme-select').forEach(select => {
        select.value = theme;
    });
}

function syncRefreshSelectors() {
    document.querySelectorAll('.refresh-interval-select').forEach(select => {
        select.value = String(logRefreshSeconds);
    });
}

function applyTheme(theme) {
    document.documentElement.setAttribute('data-theme', theme);
}

// 通用文本、配置与展示辅助函数。
function setConfigKeyInText(text, key, value) {
    const normalized = normalizeText(text);
    const hasTrailingNewline = normalized.endsWith('\n');
    const lines = normalized.split('\n');
    if (hasTrailingNewline) lines.pop();
    let found = false;
    for (let i = 0; i < lines.length; i++) {
        const parsed = parseDocumentLine(lines[i]);
        if (parsed.type === 'property' && parsed.key === key) {
            lines[i] = `${key}=${value}`;
            found = true;
            break;
        }
    }
    if (!found) {
        if (lines.length && lines[lines.length - 1] !== '') lines.push('');
        lines.push(`${key}=${value}`);
    }
    return lines.join('\n') + '\n';
}

function inferInputType(key) {
    if (/(password|secretkey)$/i.test(key)) return 'password';
    if (/(port|ttl|seconds|days|minutes|maxretries|sleepms|failures)$/i.test(key)) return 'number';
    return 'text';
}

function isMultilineKey(key) {
    return /(scan\.paths|reload\.commands|reload\.command|ip\.allowlist)/i.test(key);
}

function getOptionsForKey(key) {
    if (SELECT_OPTIONS[key]) return SELECT_OPTIONS[key];
    if (/\.provider$/i.test(key)) return SELECT_OPTIONS['account.__provider__'];
    if (/\.dvAuthMethod$/i.test(key)) return SELECT_OPTIONS['account.__dvAuthMethod__'];
    if (/\.(deleteOldTxt|enabled)$/i.test(key)) return SELECT_OPTIONS['__boolean__'];
    return null;
}

function describeConfigKey(key) {
    if (CONFIG_HINTS[key]) return CONFIG_HINTS[key];
    if (/\.scan\.paths$/i.test(key)) return '多个目录用分号 ; 分隔';
    if (/\.reload\.commands$/i.test(key)) return '多条命令用 || 分隔';
    if (/\.deleteOldTxt$/i.test(key)) return '创建 DNS TXT 前是否删除旧记录';
    if (/account\.[^.]+\.cert\.[^.]+\.renew\.enabled$/i.test(key)) return '证书级自动续期开关';
    return '';
}

function getDisplayMetadataForConfigKey(key) {
    const match = CERT_TOGGLE_KEY_PATTERN.exec(key || '');
    if (!match) {
        return {
            label: key,
            description: describeConfigKey(key) || '-'
        };
    }

    const accountName = match[1];
    const toggleId = match[2].toLowerCase();
    const metadata = buildCertificateToggleDisplayMap().get(toggleId);
    if (!metadata) {
        return {
            label: `${accountName} / 自动续期 / ${shortHash(toggleId)}`,
            description: `证书级自动续期开关（内部键：${key}）`
        };
    }

    const duplicateSuffix = metadata.conflictIndex > 1 ? ` #${metadata.conflictIndex}` : '';
    return {
        label: `${metadata.accountName} / ${metadata.primaryDomain || '未识别域名'} / ${metadata.fileLabel}${duplicateSuffix} / 自动续期`,
        description: `证书级自动续期开关；证书路径：${metadata.pathLabel}`
    };
}

function buildCertificateToggleDisplayMap() {
    const items = Array.isArray(latestCertificatePayload?.items) ? latestCertificatePayload.items : [];
    const displayMap = new Map();
    const collisionCounter = new Map();

    items.forEach(item => {
        const toggleIds = Array.isArray(item.toggleIds) && item.toggleIds.length
            ? item.toggleIds
            : [item.toggleId].filter(Boolean);
        const fileLabel = displayCertFileNames(item) || item.fileName || '-';
        const pathLabel = Array.isArray(item.certPaths) && item.certPaths.length
            ? item.certPaths.join(' ; ')
            : (item.certPath || '-');
        const collisionKey = `${item.accountName || '-'}|${item.primaryDomain || '-'}|${fileLabel}`;
        const conflictIndex = (collisionCounter.get(collisionKey) || 0) + 1;
        collisionCounter.set(collisionKey, conflictIndex);

        toggleIds.forEach(toggleId => {
            if (!toggleId) return;
            displayMap.set(String(toggleId).toLowerCase(), {
                accountName: item.accountName || '-',
                primaryDomain: item.primaryDomain || '-',
                fileLabel,
                pathLabel,
                conflictIndex
            });
        });
    });

    return displayMap;
}

function getAccountNames(config) {
    return (config.accounts || '').split(',').map(s => s.trim()).filter(Boolean);
}

function findSeparatorIndex(line) {
    let escaped = false;
    for (let i = 0; i < line.length; i++) {
        const ch = line[i];
        if (escaped) {
            escaped = false;
            continue;
        }
        if (ch === '\\') {
            escaped = true;
            continue;
        }
        if (ch === '=' || ch === ':') {
            return i;
        }
    }
    return -1;
}

function sanitizePropertyValue(value) {
    return String(value ?? '').replace(/\r?\n/g, ' ').trim();
}

function singleLine(value) {
    return String(value ?? '').replace(/\r?\n/g, ' ').trim();
}

function normalizeTheme(value) {
    return String(value || 'light').toLowerCase() === 'dark' ? 'dark' : 'light';
}

function normalizeRefreshInterval(value) {
    const parsed = Number(value);
    return LOG_INTERVAL_OPTIONS.includes(parsed) ? parsed : 30;
}

function normalizeText(text) {
    return String(text ?? '').replace(/\r\n/g, '\n').replace(/\r/g, '\n');
}

function cleanupExtraBlankLines(text) {
    return normalizeText(text).replace(/\n{3,}/g, '\n\n').replace(/^\n+/, '');
}

function renderCertificateErrors(errors) {
    if (!Array.isArray(errors) || errors.length === 0) return '';
    return `
        <div class="error-list">
            ${errors.map(err => `<div class="error-item">${escapeHtml(err.accountName || '-')}：${escapeHtml(err.message || '未知错误')}</div>`).join('')}
        </div>
    `;
}

function badgeClassForCert(item) {
    if (item.expired) return 'expired';
    if (item.expiringSoon) return 'warn';
    return 'ok';
}

function displayCertFileNames(item) {
    const fileNames = Array.isArray(item.fileNames) ? item.fileNames : [item.fileName].filter(Boolean);
    return fileNames.join(', ');
}

function shortHash(value) {
    const text = String(value || '');
    return text.length <= 12 ? text : `${text.slice(0, 6)}...${text.slice(-6)}`;
}

function parseJsonArray(text) {
    try {
        const value = JSON.parse(text || '[]');
        return Array.isArray(value) ? value : [];
    } catch (e) {
        return [];
    }
}

function formatDateTime(value) {
    if (!value) return '-';
    const date = new Date(value);
    if (Number.isNaN(date.getTime())) return String(value);
    return date.toLocaleString('zh-CN', {hour12: false});
}

function formatDaysLeft(daysLeft, expired) {
    const days = Number(daysLeft);
    if (Number.isNaN(days)) return '-';
    if (expired || days < 0) return `已过期 ${Math.abs(days)} 天`;
    if (days === 0) return '今天到期';
    return `剩余 ${days} 天`;
}

function escapeHtml(str) {
    if (typeof str !== 'string') return '';
    return str
        .replace(/&/g, '&amp;')
        .replace(/</g, '&lt;')
        .replace(/>/g, '&gt;')
        .replace(/"/g, '&quot;')
        .replace(/'/g, '&#039;');
}

// 页面入口：先更新健康状态，再拉取配置与证书信息。
window.onload = () => {
    updateHealth();
    setInterval(updateHealth, 10000);
    loadConfig();
};
