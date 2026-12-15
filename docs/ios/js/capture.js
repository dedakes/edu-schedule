/*
 * 课表助手 · 网页版 —— 从粘贴的课表页里把课程抠出来
 *
 * 浏览器不能跨域去抓教务系统，所以由用户在学校课表页「全选 → 拷贝」，
 * 再回到本页粘贴；这里解析粘贴进来的 HTML（Safari 会把 text/html 一起写进剪贴板）。
 *
 * 支持两种主流版式：
 *   - 竖表：表头是「星期一…星期日」，行首是「第1-2节」，格子里是课程块；
 *   - 横表：行首是「星期一」，格子里以「1-2节」开头。
 */
(function (root) {
  'use strict';

  var K = root.KSCore;
  var P = root.KSParser;

  /* 解析规则全部在 js/parser.js（对齐安卓 2.1.x），这里只做入口转发 */
  function parseHtml(html) {
    if (!P) return { courses: [], reason: "no-parser" };
    return P.parseHtml(html);
  }

  function parseText(text) {
    if (!P) return { courses: [], reason: "no-parser" };
    return P.parseText(text);
  }

  function dayOf(text) {
    return P ? P.dayOf(text) : 0;
  }

  function sectionSpan(text) {
    return P ? P.sectionSpan(text) : null;
  }

  // ----------------------------------------------------------- 界面（三步向导）

  var ui = null;
  var parsed = [];      // 当前预览的课程
  var mode = 'capture'; // capture | share | import
  var credCache = null; // 解密后的账号，提前备好，点击复制时才能保住手势上下文

  function node(tag, cls, text) {
    var n = document.createElement(tag);
    if (cls) n.className = cls;
    if (text != null) n.textContent = text;
    return n;
  }

  function copyText(text, onFallback) {
    var s = String(text || '');
    if (!s) return;
    var settled = false;

    function done() {
      if (settled) return;
      settled = true;
      if (root.KSApp) root.KSApp.toast('已复制');
    }

    function fallback() {
      if (settled) return;
      settled = true;
      if (legacyCopy(s)) {
        if (root.KSApp) root.KSApp.toast('已复制');
      } else if (onFallback) {
        onFallback(s);
      } else if (root.KSApp) {
        root.KSApp.toast('复制失败，长按选中再复制');
      }
    }

    if (navigator.clipboard && navigator.clipboard.writeText) {
      // 权限弹窗没点、或者 iOS 丢了手势上下文时会一直挂着，1.2 秒后自己兜底
      var timer = setTimeout(fallback, 1200);
      try {
        navigator.clipboard.writeText(s).then(function () {
          clearTimeout(timer);
          done();
        }).catch(function () {
          clearTimeout(timer);
          fallback();
        });
      } catch (e) {
        clearTimeout(timer);
        fallback();
      }
    } else {
      fallback();
    }
  }

  function legacyCopy(text) {
    try {
      var ta = node('textarea');
      ta.value = text;
      ta.setAttribute('readonly', '');
      ta.style.position = 'fixed';
      ta.style.opacity = '0';
      document.body.appendChild(ta);
      ta.select();
      ta.setSelectionRange(0, text.length);
      var ok = document.execCommand('copy');
      document.body.removeChild(ta);
      return ok;
    } catch (e) {
      return false;
    }
  }

  function ensureUi() {
    if (ui) return ui;

    var view = node('div', 'cap-view');
    view.id = 'capView';
    view.hidden = true;

    var head = node('header', 'cap-head');
    var close = node('button', 'cap-x', '✕');
    close.type = 'button';
    close.setAttribute('aria-label', '关闭');
    close.addEventListener('click', closeView);
    var title = node('h2', 'cap-title', '抓课表');
    head.appendChild(close);
    head.appendChild(title);

    var body = node('div', 'cap-body');
    var foot = node('footer', 'cap-foot');

    view.appendChild(head);
    view.appendChild(body);
    view.appendChild(foot);
    document.body.appendChild(view);

    ui = { view: view, title: title, body: body, foot: foot };
    return ui;
  }

  function openView(name, titleText) {
    ensureUi();
    mode = name;
    ui.title.textContent = titleText;
    ui.body.innerHTML = '';
    ui.foot.innerHTML = '';
    ui.view.hidden = false;
    ui.view.scrollTop = 0;
    document.body.classList.add('cap-open');
  }

  function closeView() {
    if (!ui) return;
    ui.view.hidden = true;
    document.body.classList.remove('cap-open');
    if (mode === 'capture') {
      try { localStorage.removeItem('keschedule.capture.pending'); } catch (e) { /* 忽略 */ }
      // 已经认出来的课先存草稿：跳去教务系统再回来，不用重新粘贴
      try {
        if (parsed.length) localStorage.setItem('keschedule.capture.draft', JSON.stringify(parsed));
        else localStorage.removeItem('keschedule.capture.draft');
      } catch (e) { /* 忽略 */ }
    }
  }

  function loadDraft() {
    try {
      var raw = localStorage.getItem('keschedule.capture.draft');
      if (!raw) return [];
      var list = JSON.parse(raw);
      if (!Array.isArray(list)) return [];
      return list.filter(function (c) { return c && c.name; });
    } catch (e) { return []; }
  }

  function stepEl(no, children) {
    var li = node('li', 'cap-step');
    li.appendChild(node('span', 'cap-no', String(no)));
    var box = node('div', 'cap-step-box');
    children.forEach(function (c) { if (c) box.appendChild(c); });
    li.appendChild(box);
    return li;
  }

  function actionsRow(buttons) {
    var row = node('div', 'cap-actions');
    buttons.forEach(function (b) { row.appendChild(b); });
    return row;
  }

  function makeBtn(label, cls, handler) {
    var b = node('button', 'btn ' + (cls || 'ghost'), label);
    b.type = 'button';
    b.addEventListener('click', handler);
    return b;
  }

  // ------------------------------------------------------------ 抓课

  function openCapture() {
    openView('capture', '抓课表');
    try { localStorage.setItem('keschedule.capture.pending', '1'); } catch (e) { /* 忽略 */ }

    var cfg = {};
    try { cfg = JSON.parse(localStorage.getItem('keschedule.sync.v2') || '{}') || {}; } catch (e) { cfg = {}; }
    var site = String(cfg.url || '').trim();

    var siteHint = node('p', 'hint');
    siteHint.id = 'capSiteHint';
    siteHint.textContent = site
      ? '已保存的教务系统：' + site
      : '还没填过教务系统网址：先到「设置 → 教务系统」填一次，或者在下面直接输入。';

    var urlInput = node('input', 'cap-input');
    urlInput.type = 'url';
    urlInput.id = 'capUrl';
    urlInput.placeholder = 'https://jwxt.xxx.edu.cn/jsxsd/';
    urlInput.value = site;
    urlInput.addEventListener('change', function () {
      var v = urlInput.value.trim();
      if (!v) return;
      try {
        cfg.url = v;
        localStorage.setItem('keschedule.sync.v2', JSON.stringify(cfg));
      } catch (e) { /* 忽略 */ }
      siteHint.textContent = '已保存的教务系统：' + v;
    });

    var openBtn = makeBtn('打开教务系统', 'primary', function () {
      var v = urlInput.value.trim() || site;
      if (!v) {
        siteHint.textContent = '先填一下教务系统网址（登录页那个地址）。';
        urlInput.focus();
        return;
      }
      if (!/^https?:\/\//i.test(v)) v = 'https://' + v;
      var win = window.open(v, '_blank');
      if (!win) location.href = v;
    });

    var userBtn = makeBtn('复制学号', 'ghost', function () { copyCred('username'); });

    var passBtn = makeBtn('复制密码', 'ghost', function () { copyCred('password'); });

    var paste = node('textarea', 'cap-paste');
    paste.id = 'capPaste';
    paste.rows = 4;
    paste.setAttribute('placeholder', '点这里，长按 → 粘贴');
    paste.addEventListener('paste', onPaste);

    var status = node('p', 'hint cap-status');
    status.id = 'capStatus';
    status.textContent = '还没有粘贴';

    var preview = node('div', 'cap-preview');
    preview.id = 'capPreview';
    preview.hidden = true;

    var credTip = node('p', 'cap-cred');
    credTip.id = 'capCredTip';
    credTip.hidden = true;

    var steps = node('ol', 'cap-steps');
    steps.appendChild(stepEl(1, [
      node('p', 'cap-line', '打开学校教务系统，用学号密码正常登录。'),
      urlInput,
      actionsRow([openBtn, userBtn, passBtn]),
      credTip,
      siteHint
    ]));
    steps.appendChild(stepEl(2, [
      node('p', 'cap-line', '进到「我的课表」页面，长按页面空白处 → 全选 → 拷贝。只想拷表格也可以：长按表格拖动选中整块再拷贝。')
    ]));
    steps.appendChild(stepEl(3, [
      node('p', 'cap-line', '回到这里，在下面的框里长按 → 粘贴。'),
      paste,
      status,
      preview
    ]));

    ui.body.appendChild(steps);

    var saveBtn = makeBtn('保存到课表', 'primary', function () {
      if (!parsed.length) return;
      var n = root.KSApp.applyCourses(parsed, {});
      try { localStorage.removeItem('keschedule.capture.draft'); } catch (e) { /* 忽略 */ }
      closeView();
      if (root.KSAppSync && root.KSAppSync.report) root.KSAppSync.report(n);
      if (root.KSApp) {
        root.KSApp.toast(n ? ('已导入 ' + n + ' 门课') : '没认出课程');
        if (n) root.KSApp.setTab('schedule');
      }
    });
    saveBtn.disabled = true;
    saveBtn.id = 'capSave';

    var retryBtn = makeBtn('重新粘贴', 'ghost', function () {
      paste.value = '';
      parsed = [];
      renderPreview();
      status.textContent = '还没有粘贴';
      paste.focus();
    });

    ui.foot.appendChild(saveBtn);
    ui.foot.appendChild(retryBtn);
    ui.saveBtn = saveBtn;

    parsed = loadDraft();
    renderPreview();
    if (parsed.length) {
      status.textContent = '上次已经认出 ' + parsed.length + ' 门课，直接点「保存到课表」就行；重新粘贴会覆盖。';
    }
    loadCred(function () { /* 顺便把账号备到内存，点复制时不用等 */ });
  }

  function loadCred(cb) {
    if (!root.KSCrypto || !root.KSCrypto.load) { cb(null); return; }
    root.KSCrypto.load().then(function (cred) {
      credCache = cred;
      cb(cred);
    }).catch(function () { cb(null); });
  }

  function copyCred(field) {
    // 已经解过密就用内存里的，直接在手势里写剪贴板
    function use(cred) {
      if (!cred || !cred[field]) {
        if (root.KSApp) root.KSApp.toast('还没存过' + (field === 'username' ? '学号' : '密码') + '，先到设置里填一次');
        return;
      }
      copyText(cred[field], function (value) {
        var tip = document.getElementById('capCredTip');
        if (!tip) return;
        tip.textContent = (field === 'username' ? '学号：' : '密码：') + value;
        tip.hidden = false;
        tip.setAttribute('data-label', '长按下面这行选中复制');
        try {
          var range = document.createRange();
          range.selectNodeContents(tip);
          var sel = root.getSelection();
          if (sel) { sel.removeAllRanges(); sel.addRange(range); }
        } catch (e) { /* 选中失败也不影响阅读 */ }
      });
    }
    if (credCache) { use(credCache); return; }
    loadCred(use);
  }

  function onPaste(e) {
    var data = e.clipboardData;
    var html = '';
    var text = '';
    if (data) {
      html = data.getData('text/html') || '';
      text = data.getData('text/plain') || '';
    }
    // 没有 html 也让它照常粘进 textarea，再由 blur/input 兜底解析
    handlePasted(html, text);
    if (html) e.preventDefault();
  }

  function handlePasted(html, text) {
    var status = document.getElementById('capStatus');
    var paste = document.getElementById('capPaste');
    var result = { courses: [], reason: 'empty' };

    if (html) result = parseHtml(html);
    if (!result.courses.length && text) {
      var t = parseText(text);
      if (t.courses.length) result = t;
      else if (result.reason === 'no-courses' || result.reason === 'empty') result = t;
    }

    parsed = result.courses || [];
    if (paste && text && !html) paste.value = text;

    if (!status) return;
    if (parsed.length) {
      var missing = parsed.filter(function (c) { return !c.day || !c.start; }).length;
      status.textContent = missing
        ? '认出 ' + parsed.length + ' 门课，其中 ' + missing + ' 门缺星期/节次，在下面逐条选一下再保存。'
        : '认出 ' + parsed.length + ' 门课，确认无误后点「保存到课表」。';
    } else if (result.reason === 'no-day') {
      status.textContent = '这段文字里没有「星期几」。回到课表页复制时，把「星期一…星期日」那行表头一起选中；也可以先保存，之后在设置里手动补。';
    } else if (result.reason === 'no-structure') {
      status.textContent = '这段文字里没有表格结构。请回到课表页，长按空白处「全选 → 拷贝」，不是只选中一格。';
    } else if (result.reason === 'empty') {
      status.textContent = '粘贴的内容是空的，再试一次。';
    } else if (result.reason === 'no-parser') {
      status.textContent = '解析模块没加载成功，刷新一次页面再试。';
    } else {
      status.textContent = '没认出课程。多数情况是只复制了一格，或者课表页是图片。请「全选 → 拷贝」整页再试。';
    }
    renderPreview();
  }

  var DAY_NAMES = ['', '周一', '周二', '周三', '周四', '周五', '周六', '周日'];

  function sectionCount() {
    try {
      var data = root.KSApp && root.KSApp.data ? root.KSApp.data() : null;
      var total = data && data.settings ? Number(data.settings.sections) : 0;
      if (total >= 1 && total <= 16) return total;
    } catch (e) { /* 用默认值 */ }
    return 12;
  }

  /** 缺星期 / 节次时，就地给两个下拉让用户补，不用重来一遍 */
  function fixControls(course) {
    var wrap = node('div', 'cap-fix');

    var daySel = node('select', 'cap-select');
    var dayEmpty = node('option', null, '选星期');
    dayEmpty.value = '0';
    daySel.appendChild(dayEmpty);
    for (var d = 1; d <= 7; d++) {
      var opt = node('option', null, DAY_NAMES[d]);
      opt.value = String(d);
      if (course.day === d) opt.selected = true;
      daySel.appendChild(opt);
    }
    daySel.addEventListener('change', function () {
      course.day = Number(daySel.value) || 0;
      updateSaveState();
    });
    wrap.appendChild(daySel);

    var secSel = node('select', 'cap-select');
    var secEmpty = node('option', null, '选节次');
    secEmpty.value = '0';
    secSel.appendChild(secEmpty);
    var total = sectionCount();
    for (var s = 1; s <= total; s++) {
      var item = node('option', null, '第' + s + '节');
      item.value = String(s);
      if (course.start === s) item.selected = true;
      secSel.appendChild(item);
    }
    secSel.addEventListener('change', function () {
      var value = Number(secSel.value) || 0;
      course.start = value;
      course.end = value;
      updateSaveState();
    });
    wrap.appendChild(secSel);

    return wrap;
  }

  function updateSaveState() {
    var saveBtn = document.getElementById('capSave');
    if (!saveBtn) return;
    var ready = parsed.length > 0 && parsed.every(function (c) {
      return c.day >= 1 && c.day <= 7 && c.start >= 1;
    });
    saveBtn.disabled = !ready;
  }

  function renderPreview() {
    var box = document.getElementById('capPreview');
    if (!box) return;
    box.innerHTML = '';
    if (!parsed.length) {
      box.hidden = true;
      updateSaveState();
      return;
    }
    box.hidden = false;
    parsed.forEach(function (c) {
      var row = node('div', 'cap-course');
      var when = c.day && c.start
        ? DAY_NAMES[c.day] + ' 第' + c.start + (c.end > c.start ? '-' + c.end : '') + '节'
        : '待补';
      row.appendChild(node('span', 'cap-course-when', when));
      var main = node('span', 'cap-course-main', c.name);
      row.appendChild(main);
      var sub = [c.location, c.weekText].filter(Boolean).join(' · ');
      if (sub) row.appendChild(node('span', 'cap-course-sub', sub));
      if (!c.day || !c.start) row.appendChild(fixControls(c));
      box.appendChild(row);
    });
    updateSaveState();
  }

  // ------------------------------------------------------------ 分享

  function openShare() {
    var data = root.KSApp.data();
    if (!data.courses.length) {
      root.KSApp.toast('课表还是空的，先导入或手动添加课程');
      return;
    }
    var code = K.encodeShare({
      meta: data.meta,
      settings: data.settings,
      courses: data.courses
    });
    var link = location.origin + location.pathname + '#k=' + code;
    if (location.protocol === 'file:') link = '#k=' + code;

    openView('share', '分享课表');
    ui.body.appendChild(node('p', 'cap-line',
      '把这条链接发给同学。对方打开链接，或在「设置 → 粘贴同学的分享链接」里粘贴，就能直接得到同样的课表和作息时间。'));
    var ta = node('textarea', 'cap-paste cap-share-text');
    ta.id = 'capShareText';
    ta.rows = 6;
    ta.setAttribute('readonly', '');
    ta.value = link;
    ui.body.appendChild(ta);
    ui.body.appendChild(node('p', 'hint',
      '链接很长是正常的：课表数据全在链接里，不需要服务器，也不会上传到任何地方。'));

    ui.foot.appendChild(makeBtn('复制链接', 'primary', function () {
      copyText(link, function (t) { ta.focus(); ta.select(); });
    }));
    if (navigator.share) {
      ui.foot.appendChild(makeBtn('系统分享', 'ghost', function () {
        navigator.share({ title: '我的课表', url: link }).catch(function () { /* 用户取消 */ });
      }));
    }
    ta.focus();
    ta.select();
  }

  // ------------------------------------------------------------ 导入分享

  function openImport() {
    openView('import', '导入同学的课表');
    ui.body.appendChild(node('p', 'cap-line', '把同学发来的分享链接整条粘贴进来。'));

    var ta = node('textarea', 'cap-paste');
    ta.id = 'capImportText';
    ta.rows = 5;
    ta.setAttribute('placeholder', 'https://…/#k=…  或者直接粘贴 k 开头的分享码');
    ui.body.appendChild(ta);

    var status = node('p', 'hint cap-status');
    status.id = 'capImportStatus';
    ui.body.appendChild(status);

    var keepBox = document.createElement('label');
    keepBox.className = 'cap-check';
    var keepInput = document.createElement('input');
    keepInput.type = 'checkbox';
    keepInput.id = 'capImportKeep';
    keepInput.checked = true;
    keepBox.appendChild(keepInput);
    keepBox.appendChild(document.createTextNode('保留我现在的作息时间（上课时间、节数）'));
    ui.body.appendChild(keepBox);

    ui.foot.appendChild(makeBtn('导入', 'primary', function () {
      var raw = String(ta.value || '').trim();
      if (!raw) { status.textContent = '先粘贴一条分享链接。'; return; }
      var code = raw;
      var i = raw.indexOf('#k=');
      if (i >= 0) code = raw.slice(i + 3);
      else if (raw.indexOf('k=') === 0) code = raw.slice(2);
      var payload = null;
      try { payload = K.decodeShare(code); } catch (e) { payload = null; }
      if (!payload || !payload.courses || !payload.courses.length) {
        status.textContent = '这条链接解不开，可能复制少了一段，让同学重新发一次。';
        return;
      }
      if (root.KSApp.data().courses.length &&
          !window.confirm('导入会覆盖现在的课表，继续？')) return;

      var keep = keepInput.checked;
      var n = root.KSApp.applyCourses(payload.courses, {
        termLabel: payload.meta && payload.meta.termLabel,
        termStart: payload.meta && payload.meta.termStart,
        settings: keep ? null : payload.settings
      });
      closeView();
      root.KSApp.toast(n ? ('已导入 ' + n + ' 门课') : '没认出课程');
      if (n) root.KSApp.setTab('schedule');
      if (n && root.KSAppSync && root.KSAppSync.report) root.KSAppSync.report(n);
    }));
  }

  // 打开分享链接（#k=...）时，先让用户看一眼再决定要不要覆盖
  function consumeShareHash() {
    var hash = String(location.hash || '');
    var i = hash.indexOf('#k=');
    if (i < 0) return;
    var code = hash.slice(i + 3);
    if (!code) return;
    try { history.replaceState(null, '', location.pathname + location.search); } catch (e) { /* 忽略 */ }

    var payload = null;
    try { payload = K.decodeShare(code); } catch (e) { payload = null; }
    if (!payload || !payload.courses.length) return;
    showIncoming(payload);
  }

  /** 收到一份分享课表：列出来，用户点确认才覆盖 */
  function showIncoming(payload) {
    openView('import', '收到一份课表');

    var n = payload.courses.length;
    var term = (payload.meta && payload.meta.termLabel) ? payload.meta.termLabel : '未写学期';
    ui.body.appendChild(node('p', 'cap-line',
      '同学分享来 ' + n + ' 门课（' + term + '）。导入会覆盖你现在这台设备上的课表和作息，先看下面认不认。'));

    var box = node('div', 'cap-preview');
    payload.courses.slice(0, 60).forEach(function (c) {
      var row = node('div', 'cap-course');
      row.appendChild(node('span', 'cap-course-when',
        DAY_NAMES[c.day] + ' 第' + c.start + (c.end > c.start ? '-' + c.end : '') + '节'));
      row.appendChild(node('span', 'cap-course-main', c.name));
      var sub = [c.location, c.weekText].filter(Boolean).join(' · ');
      if (sub) row.appendChild(node('span', 'cap-course-sub', sub));
      box.appendChild(row);
    });
    ui.body.appendChild(box);

    ui.foot.appendChild(makeBtn('导入并覆盖', 'primary', function () {
      var count = root.KSApp.applyCourses(payload.courses, {
        termLabel: payload.meta && payload.meta.termLabel,
        termStart: payload.meta && payload.meta.termStart,
        settings: payload.settings
      });
      closeView();
      root.KSApp.toast(count ? ('已导入 ' + count + ' 门课') : '没认出课程');
      if (count) root.KSApp.setTab('schedule');
      if (count && root.KSAppSync && root.KSAppSync.report) root.KSAppSync.report(count);
    }));
    ui.foot.appendChild(makeBtn('只导入课表（留着我的作息）', 'ghost', function () {
      var count = root.KSApp.applyCourses(payload.courses, {
        termLabel: payload.meta && payload.meta.termLabel,
        termStart: payload.meta && payload.meta.termStart,
        settings: null
      });
      closeView();
      root.KSApp.toast(count ? ('已导入 ' + count + ' 门课，作息没动') : '没认出课程');
      if (count) root.KSApp.setTab('schedule');
      if (count && root.KSAppSync && root.KSAppSync.report) root.KSAppSync.report(count);
    }));
    ui.foot.appendChild(makeBtn('不要了', 'ghost', closeView));
  }

  root.KSCapture = {
    parserVersion: (P && P.version) || 'inline',
    parseHtml: parseHtml,
    parseText: parseText,
    dayOf: dayOf,
    sectionSpan: sectionSpan,
    open: openCapture,
    share: openShare,
    importShare: openImport,
    consumeShareHash: consumeShareHash,
    close: closeView
  };
})(typeof window !== 'undefined' ? window : globalThis);
