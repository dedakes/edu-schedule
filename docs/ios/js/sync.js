/*
 * 课表助手 · 网页版 1.4.3 —— 教务系统信息与「同步」入口
 *
 * 1.4.0 起不再有任何服务端：网页不替用户登录学校系统。
 * 这里只做三件事：
 *   1. 记住学校教务系统网址（明文，不敏感）；
 *   2. 学号密码交给 KSCrypto 用 AES-GCM 加密后存在本机；
 *   3. 顶部「同步」按钮 → 打开抓课向导（打开登录页 → 用户登录 → 粘贴课表页）。
 */
(function () {
  'use strict';

  var KEY = 'keschedule.sync.v2';
  var OLD_KEY = 'keschedule.sync.v1';
  var $ = function (id) { return document.getElementById(id); };

  var cfg = loadCfg();
  var chipTimer = null;

  function blank() {
    return { url: '', username: '', system: '', school: '', lastSync: 0, lastCount: 0 };
  }

  function merge(saved) {
    var base = blank();
    if (saved && typeof saved === 'object') {
      Object.keys(base).forEach(function (k) {
        if (saved[k] != null) base[k] = saved[k];
      });
    }
    return base;
  }

  function loadCfg() {
    try {
      var raw = localStorage.getItem(KEY);
      if (raw) return merge(JSON.parse(raw));
      var old = localStorage.getItem(OLD_KEY);
      if (old) {
        var migrated = merge(JSON.parse(old));
        localStorage.setItem(KEY, JSON.stringify(migrated));
        return migrated;
      }
    } catch (e) { /* 坏数据忽略 */ }
    return blank();
  }

  function saveCfg() {
    try { localStorage.setItem(KEY, JSON.stringify(cfg)); } catch (e) { /* 忽略 */ }
  }

  function pad(n) { return (n < 10 ? '0' : '') + n; }

  function timeText(ts) {
    if (!ts) return '';
    var d = new Date(ts);
    var now = new Date();
    var sameDay = d.getFullYear() === now.getFullYear() &&
      d.getMonth() === now.getMonth() && d.getDate() === now.getDate();
    var hm = pad(d.getHours()) + ':' + pad(d.getMinutes());
    return sameDay ? ('今天 ' + hm) : ((d.getMonth() + 1) + '-' + d.getDate() + ' ' + hm);
  }

  function toast(text) {
    if (window.KSApp && window.KSApp.toast) window.KSApp.toast(text);
  }

  function setStatus(text, kind) {
    var el = $('syncStatus');
    if (!el) return;
    el.textContent = text;
    el.dataset.kind = kind || '';
  }

  // ---------------------------------------------------------------- 顶部按钮

  function chip(state, text) {
    var el = $('syncChip');
    var label = $('syncChipText');
    if (!el || !label) return;
    if (chipTimer) { clearTimeout(chipTimer); chipTimer = null; }
    el.dataset.state = state || '';
    el.disabled = state === 'busy';
    label.textContent = text || '同步';
    el.title = cfg.lastSync ? ('上次导入 ' + timeText(cfg.lastSync)) : '点这里去抓课表';
    if (state === 'ok') {
      chipTimer = setTimeout(function () { chip('', '同步'); }, 2600);
    }
  }

  /** 外部（抓课向导保存成功后）回报一次结果 */
  function report(count) {
    cfg.lastSync = Date.now();
    cfg.lastCount = count || 0;
    saveCfg();
    chip('ok', '已导入');
    setStatus('上次导入：' + timeText(cfg.lastSync) + ' · ' + (count || 0) + ' 门课', 'ok');
  }

  // ---------------------------------------------------------------- 设置页

  function render() {
    if (!$('syncUrl')) return;
    $('syncUrl').value = cfg.url || '';
    $('syncUser').value = cfg.username || '';
    var pass = $('syncPass');
    if (pass) {
      pass.type = 'password';
      if (document.activeElement !== pass) {
        pass.value = (window.KSCrypto && window.KSCrypto.hasStored()) ? '••••••' : '';
      }
    }

    var parts = [];
    if (cfg.url) parts.push('网址已记住');
    if (cfg.username) parts.push('学号已记住');
    if (window.KSCrypto && window.KSCrypto.hasStored()) parts.push('密码已加密保存');
    if (cfg.lastSync) parts.push('上次导入 ' + timeText(cfg.lastSync));

    if (!cfg.url) {
      setStatus('先填学校教务系统网址（登录页那个地址），以后点「同步」就不用再找。');
    } else if (!window.KSCrypto || !window.KSCrypto.hasStored()) {
      setStatus(parts.join(' · ') + ' · 学号密码还没存，填一次就能在抓课页一键复制');
    } else {
      setStatus(parts.join(' · '));
    }
  }

  function openGuide() {
    if (window.KSCapture) window.KSCapture.open();
  }

  /** 加密保存失败时给一句人话：区分「浏览器不支持加密」和「存储写不进去」 */
  function failText(res, tail) {
    if (res && res.reason === 'storage') return '存储空间不足或处于无痕模式，' + tail;
    if (res && res.reason === 'key') return '这台浏览器生不成加密密钥（无痕模式常见），' + tail;
    return '这台浏览器的加密功能不可用，' + tail;
  }

  function saveCred() {
    var user = ($('syncUser') && $('syncUser').value || '').trim();
    var passEl = $('syncPass');
    var pass = passEl ? (passEl.value || '') : '';
    var crypto = window.KSCrypto;
    var stored = !!(crypto && crypto.hasStored());
    var placeholder = pass.indexOf('•') === 0;

    // 学号先落盘（不敏感），密码另外加密存
    cfg.username = user;
    saveCfg();

    if (!crypto) { render(); return; }

    if (placeholder) {
      // 密码框还是占位符：只改了学号。得把旧密码读回来一起重存，
      // 否则密文里还是旧学号，抓课向导「复制学号」会复制错。
      if (!stored) { render(); return; }
      crypto.load().then(function (cred) {
        if (!cred || !cred.password) { render(); return; }
        return crypto.save(user, cred.password).then(function (res) {
          if (res && res.ok === false) {
            setStatus(failText(res, '账号没有保存'), 'error');
          } else {
            render();
          }
        });
      }).catch(function () {
        setStatus('读取已保存的账号失败，重新填一次密码试试', 'error');
      });
      return;
    }

    if (!user && !pass) {
      crypto.clear();
      render();
      return;
    }

    crypto.save(user, pass).then(function (res) {
      if (res && res.ok === false) {
        setStatus(failText(res, '密码没有保存（不会留明文）'), 'error');
      } else {
        render();
      }
    }).catch(function () {
      setStatus('保存失败：可能是无痕模式或存储空间已满，密码没有写入', 'error');
    });
  }

  function bind() {
    var chipBtn = $('syncChip');
    if (chipBtn) {
      chipBtn.addEventListener('click', function () { openGuide(); });
    }

    if (!$('syncUrl')) return;

    $('syncUrl').addEventListener('change', function () {
      cfg.url = this.value.trim();
      cfg.system = '';
      saveCfg();
      render();
    });

    $('syncUser').addEventListener('change', function () { saveCred(); });

    var passEl = $('syncPass');
    if (passEl) {
      passEl.addEventListener('focus', function () {
        if (this.value.indexOf('•') === 0) this.value = '';
      });
      passEl.addEventListener('change', function () { saveCred(); });
      passEl.addEventListener('blur', function () {
        if (!this.value && window.KSCrypto && window.KSCrypto.hasStored()) this.value = '••••••';
      });
    }

    var btn = $('syncBtn');
    if (btn) btn.addEventListener('click', function () { saveCred(); openGuide(); });

    var forget = $('syncForget');
    if (forget) {
      forget.addEventListener('click', function () {
        cfg.username = '';
        saveCfg();
        if (window.KSCrypto) window.KSCrypto.clear();
        if ($('syncUser')) $('syncUser').value = '';
        if (passEl) passEl.value = '';
        setStatus('已清除本机保存的学号密码（课表保留）');
        toast('已清除账号');
      });
    }
  }

  function boot() {
    bind();
    chip('', '同步');
    render();
  }

  window.KSAppSync = {
    boot: boot,
    render: render,
    report: report,
    openGuide: openGuide
  };

  if (document.readyState === 'loading') {
    document.addEventListener('DOMContentLoaded', boot);
  } else {
    boot();
  }
})();
