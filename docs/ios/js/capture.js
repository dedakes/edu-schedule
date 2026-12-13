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
  var WEEKDAY_RE = /(?:星期|周)\s*([一二三四五六日天])/;
  var SECTION_RE = /^\s*第?\s*(\d{1,2})\s*(?:[-~—－至]\s*(\d{1,2}))?\s*节/;
  var SEP_RE = /[-—_=]{4,}/;
  var LOCATION_RE = /(楼|室|馆|场|中心|实验|机房|校区|教\d|[A-Ea-e]\d{2,})/;
  var HEADER_WORDS = /^(节次?|星期|周[一二三四五六日天]|上午|下午|晚上|时间|备注|课程|教师|地点|班级|校区)$/;

  var DAY_MAP = { '一': 1, '二': 2, '三': 3, '四': 4, '五': 5, '六': 6, '日': 7, '天': 7 };

  function dayOf(text) {
    var m = WEEKDAY_RE.exec(String(text || ''));
    if (!m) return 0;
    return DAY_MAP[m[1]] || 0;
  }

  function sectionSpan(text) {
    var m = SECTION_RE.exec(String(text || '').replace(/\s+/g, ''));
    if (!m) return null;
    var a = Number(m[1]);
    var b = m[2] ? Number(m[2]) : a;
    if (!a) return null;
    if (b < a) b = a;
    return [Math.min(a, 16), Math.min(b, 16)];
  }

  function plausibleName(text) {
    var s = String(text || '').trim();
    if (s.length < 2 || s.length > 40) return false;
    if (HEADER_WORDS.test(s)) return false;
    if (WEEKDAY_RE.test(s) && s.length <= 4) return false;
    if (/^\d+$/.test(s)) return false;
    if (/周/.test(s) && s.length <= 6) return false;
    return true;
  }

  function looksLikeLocation(text) {
    var s = String(text || '').trim();
    if (!s || s.length > 24) return false;
    if (/周/.test(s)) return false;
    return LOCATION_RE.test(s);
  }

  /** cell → 若干块文本（先把 <br> / <hr> / 块级元素边界换成换行，再按 ---- 分隔） */
  function cellBlocks(cell) {
    if (!cell) return [];
    var clone = cell.cloneNode(true);
    var doc = clone.ownerDocument;
    Array.prototype.forEach.call(clone.querySelectorAll('br'), function (br) {
      br.parentNode.replaceChild(doc.createTextNode('\n'), br);
    });
    Array.prototype.forEach.call(clone.querySelectorAll('hr'), function (hr) {
      hr.parentNode.replaceChild(doc.createTextNode('\n----\n'), hr);
    });
    // 正方/金智的课表常用 <div> 分行，没有 <br>，这里补回换行
    Array.prototype.forEach.call(clone.querySelectorAll('div, p, li'), function (el) {
      el.appendChild(doc.createTextNode('\n'));
    });
    // 单元格里再套表格时，行与行之间也要断开
    Array.prototype.forEach.call(clone.querySelectorAll('tr'), function (tr) {
      tr.appendChild(doc.createTextNode('\n'));
    });
    var text = String(clone.textContent || '').replace(/\u00a0/g, ' ');
    return text.split(SEP_RE).map(function (chunk) { return chunk.trim(); }).filter(Boolean);
  }

  function parseBlock(text, day, start, end) {
    var lines = String(text || '').split('\n').map(function (x) { return x.trim(); })
      .filter(function (x) { return x; });
    if (!lines.length) return null;

    var name = lines[0];
    if (!plausibleName(name)) return null;

    var weeks = [];
    var weekText = '';
    var others = [];
    for (var i = 1; i < lines.length; i++) {
      var line = lines[i];
      if (!weekText) {
        var parsed = K.parseWeeks(line);
        if (parsed.weeks.length && /周/.test(line)) {
          weeks = parsed.weeks;
          weekText = line;
          continue;
        }
      }
      others.push(line);
    }

    var location = '';
    var rest = others.slice();
    for (var j = 0; j < others.length; j++) {
      if (looksLikeLocation(others[j])) {
        location = others[j];
        rest = others.filter(function (_, idx) { return idx !== j; });
        break;
      }
    }

    var teacher = '';
    for (var k = 0; k < rest.length; k++) {
      var item = rest[k];
      if (item.length >= 2 && item.length <= 12 && !/[：:]/.test(item) && item !== name) {
        teacher = item;
        break;
      }
    }

    return {
      name: name,
      teacher: teacher,
      location: location,
      day: day,
      start: start,
      end: end,
      weeks: weeks,
      weekText: weekText || K.generateWeekText(weeks)
    };
  }

  function headerDayColumns(rows) {
    for (var r = 0; r < Math.min(3, rows.length); r++) {
      var cells = rows[r].cells;
      var found = {};
      var count = 0;
      for (var c = 0; c < cells.length; c++) {
        var day = dayOf(cells[c].textContent);
        if (day) { found[c] = day; count++; }
      }
      if (count >= 5) return { cols: found, index: r };
    }
    return null;
  }

  function rowSpan(index, total) {
    if (total === 5) return [[1, 2], [3, 4], [5, 6], [7, 8], [9, 10]][Math.min(index, 4)];
    if (total === 6) return [[1, 2], [3, 4], [5, 6], [7, 8], [9, 10], [11, 12]][Math.min(index, 5)];
    var s = index * 2 + 1;
    return [s, s + 1];
  }

  function parseVertical(doc) {
    var best = null;
    var bestCount = 0;
    var tables = doc.querySelectorAll('table');
    for (var t = 0; t < tables.length; t++) {
      var rows = tables[t].rows;
      if (rows.length < 3) continue;
      var head = headerDayColumns(rows);
      if (head && Object.keys(head.cols).length > bestCount) {
        bestCount = Object.keys(head.cols).length;
        best = { table: tables[t], head: head };
      }
    }
    if (!best || bestCount < 5) return [];

    var allRows = Array.prototype.slice.call(best.table.rows).filter(function (tr) {
      return tr.cells.length;
    });
    var dataRows = allRows.slice(best.head.index + 1);
    var courses = [];

    dataRows.forEach(function (tr, index) {
      var cells = tr.cells;
      if (!cells.length) return;
      var span = sectionSpan(cells[0].textContent) || rowSpan(index, dataRows.length);
      Object.keys(best.head.cols).forEach(function (colKey) {
        var col = Number(colKey);
        if (col >= cells.length) return;
        cellBlocks(cells[col]).forEach(function (block) {
          var course = parseBlock(block, best.head.cols[col], span[0], span[1]);
          if (course) courses.push(course);
        });
      });
    });
    return courses;
  }

  function parseHorizontal(doc) {
    var courses = [];
    var rows = doc.querySelectorAll('tr');
    for (var r = 0; r < rows.length; r++) {
      var cells = rows[r].cells;
      if (!cells.length) continue;
      var day = dayOf(cells[0].textContent);
      if (!day) continue;
      for (var c = 1; c < cells.length; c++) {
        cellBlocks(cells[c]).forEach(function (block) {
          var lines = block.split('\n').map(function (x) { return x.trim(); }).filter(Boolean);
          if (!lines.length) return;
          var span = sectionSpan(lines[0]);
          if (!span) return;
          var rest = lines.slice(1).join('\n');
          var course = parseBlock(rest, day, span[0], span[1]);
          if (course) courses.push(course);
        });
      }
    }
    return courses;
  }

  /** 同一门课相邻节次合并、完全重复的去重。 */
  function merge(courses) {
    var seen = {};
    var out = [];
    courses.forEach(function (c) {
      if (!c || !c.name) return;
      var key = [c.name, c.day, c.start, c.end, c.weekText].join('|');
      if (seen[key]) return;
      seen[key] = 1;
      out.push(c);
    });
    out.sort(function (a, b) {
      return a.day - b.day || a.start - b.start || a.name.localeCompare(b.name, 'zh');
    });
    return out;
  }

  /** 粘贴进来的 HTML → 课程数组。 */
  function parseHtml(html) {
    var doc;
    try {
      doc = new DOMParser().parseFromString(String(html || ''), 'text/html');
    } catch (e) {
      return { courses: [], reason: 'bad-html' };
    }
    var courses = merge(parseVertical(doc).concat(parseHorizontal(doc)));
    return {
      courses: courses,
      reason: courses.length ? 'ok' : 'no-courses'
    };
  }

  /** 纯文本兜底：拿不到表格结构时，只能提示用户重来（不猜星期，免得存错课）。 */
  function parseText(text) {
    var raw = String(text || '');
    if (!raw.trim()) return { courses: [], reason: 'empty' };
    // 有些 App 复制出来是「课程名<TAB>教师<TAB>周次<TAB>地点」，能认就认
    var courses = [];
    raw.split(/\n{2,}/).forEach(function (chunk) {
      var parts = chunk.split(/\t|\s{3,}/).map(function (x) { return x.trim(); }).filter(Boolean);
      if (parts.length < 2) return;
      if (!plausibleName(parts[0])) return;
      var weekPart = parts.find(function (x) { return /周/.test(x) && K.parseWeeks(x).weeks.length; });
      if (!weekPart) return;
      var parsed = K.parseWeeks(weekPart);
      courses.push({
        name: parts[0],
        teacher: '',
        location: parts.find(looksLikeLocation) || '',
        day: 0,
        start: 0,
        end: 0,
        weeks: parsed.weeks,
        weekText: weekPart
      });
    });
    return { courses: courses, reason: courses.length ? 'need-day' : 'no-structure' };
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
      // 权限弹窗没点、或 iOS 丢了手势上下文时会一直挂着，1.2 秒后自己兜底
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
      try { sessionStorage.removeItem('keschedule.capture.pending'); } catch (e) { /* 忽略 */ }
    }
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
    try { sessionStorage.setItem('keschedule.capture.pending', '1'); } catch (e) { /* 忽略 */ }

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

    parsed = [];
    renderPreview();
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
      status.textContent = '认出 ' + parsed.length + ' 门课，确认无误后点「保存到课表」。';
    } else if (result.reason === 'need-day') {
      status.textContent = '认出了课程名和周次，但拿不到星期/节次。请回到课表页用「全选 → 拷贝」再粘贴一次。';
    } else if (result.reason === 'no-structure') {
      status.textContent = '这段文字里没有表格结构。请回到课表页，长按空白处「全选 → 拷贝」，不是只选中一格。';
    } else if (result.reason === 'empty') {
      status.textContent = '粘贴的内容是空的，再试一次。';
    } else {
      status.textContent = '没认出课程。多数情况是只复制了一格，或者课表页是图片。请「全选 → 拷贝」整页再试。';
    }
    renderPreview();
  }

  var DAY_NAMES = ['', '周一', '周二', '周三', '周四', '周五', '周六', '周日'];

  function renderPreview() {
    var box = document.getElementById('capPreview');
    var saveBtn = document.getElementById('capSave');
    if (!box) return;
    box.innerHTML = '';
    if (!parsed.length) {
      box.hidden = true;
      if (saveBtn) saveBtn.disabled = true;
      return;
    }
    box.hidden = false;
    parsed.forEach(function (c) {
      var row = node('div', 'cap-course');
      var when = DAY_NAMES[c.day] + ' 第' + c.start + (c.end > c.start ? '-' + c.end : '') + '节';
      row.appendChild(node('span', 'cap-course-when', when));
      var main = node('span', 'cap-course-main', c.name);
      row.appendChild(main);
      var sub = [c.location, c.weekText].filter(Boolean).join(' · ');
      if (sub) row.appendChild(node('span', 'cap-course-sub', sub));
      box.appendChild(row);
    });
    if (saveBtn) saveBtn.disabled = false;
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

      var n = root.KSApp.applyCourses(payload.courses, {
        termLabel: payload.meta && payload.meta.termLabel,
        termStart: payload.meta && payload.meta.termStart,
        settings: payload.settings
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
    ui.foot.appendChild(makeBtn('不要了', 'ghost', closeView));
  }

  root.KSCapture = {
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
