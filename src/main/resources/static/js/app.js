let configItems = [];

async function updateLogs() {
    const resp = await fetch('/api/logs', {cache: 'no-store'});
    if (resp.status === 401) {
        document.getElementById('log-content').innerText = '需要 Basic Auth 登录后才能查看日志。';
        return;
    }
    document.getElementById('log-content').innerText = await resp.text();
    const box = document.getElementById('log-content');
    box.scrollTop = box.scrollHeight;
}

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

async function loadConfig() {
    const status = document.getElementById('config-status');
    status.innerText = '加载中...';
    try {
        const resp = await fetch('/api/config', {cache: 'no-store'});
        if (!resp.ok) {
            status.innerText = '加载失败：HTTP ' + resp.status;
            status.className = 'status-text error';
            return;
        }
        configItems = await resp.json();
        renderConfig();
        status.innerText = '已加载配置。按条编辑，支持添加/删除。保存后重启生效。';
        status.className = 'status-text';
    } catch (e) {
        status.innerText = '加载失败：' + e;
        status.className = 'status-text error';
    }
}

function renderConfig() {
    const container = document.getElementById('config-container');
    container.innerHTML = '';
    configItems.forEach((item, index) => {
        const row = document.createElement('div');
        row.className = 'config-row ' + item.type;

        let html = '';
        if (item.type === 'kv') {
            html = `
                <input type="text" class="config-key" value="${escapeHtml(item.key)}" onchange="updateItem(${index}, 'key', this.value)" placeholder="Key">
                <span>=</span>
                <input type="text" class="config-value" value="${escapeHtml(item.value)}" onchange="updateItem(${index}, 'value', this.value)" placeholder="Value">
            `;
        } else if (item.type === 'comment') {
            html = `
                <input type="text" class="config-comment" value="${escapeHtml(item.value)}" onchange="updateItem(${index}, 'value', this.value)" placeholder="# Comment">
            `;
        } else if (item.type === 'empty') {
            html = `
                <div class="config-empty-hint">(空行)</div>
            `;
        } else {
            html = `
                <input type="text" class="config-other" value="${escapeHtml(item.value)}" onchange="updateItem(${index}, 'value', this.value)" placeholder="Other">
            `;
        }

        html += `<button class="btn-del" onclick="deleteItem(${index})">删除</button>`;
        row.innerHTML = html;
        container.appendChild(row);
    });
}

function updateItem(index, field, value) {
    if (field === 'key') {
        configItems[index].key = value;
    } else if (field === 'value') {
        configItems[index].value = value;
    }
}

function deleteItem(index) {
    if (confirm('确定删除该项吗？')) {
        configItems.splice(index, 1);
        renderConfig();
    }
}

function addItem(type = 'kv') {
    if (type === 'kv') {
        configItems.push({type: 'kv', key: '', value: ''});
    } else if (type === 'comment') {
        configItems.push({type: 'comment', value: '# '});
    } else if (type === 'empty') {
        configItems.push({type: 'empty', value: ''});
    }
    renderConfig();
    const container = document.getElementById('config-container');
    container.scrollTop = container.scrollHeight;
}

async function saveConfig() {
    const btn = document.getElementById('config-save');
    const status = document.getElementById('config-status');
    btn.disabled = true;
    status.innerText = '保存中...';
    status.className = 'status-text';
    try {
        const resp = await fetch('/api/config', {
            method: 'POST',
            headers: {'Content-Type': 'application/json; charset=utf-8'},
            body: JSON.stringify(configItems)
        });
        if (!resp.ok) {
            status.innerText = '保存失败：HTTP ' + resp.status + ' ' + await resp.text();
            status.className = 'status-text error';
        } else {
            status.innerText = '保存成功（请重启进程让新配置生效）';
            status.className = 'status-text success';
        }
    } catch (e) {
        status.innerText = '保存异常：' + e;
        status.className = 'status-text error';
    } finally {
        btn.disabled = false;
    }
}

function escapeHtml(str) {
    if (typeof str !== 'string') return '';
    return str.replace(/&/g, "&amp;").replace(/</g, "&lt;").replace(/>/g, "&gt;").replace(/"/g, "&quot;").replace(/'/g, "&#039;");
}

window.onload = () => {
    setInterval(updateLogs, 3000);
    setInterval(updateHealth, 5000);
    updateLogs();
    updateHealth();
    loadConfig();
};
