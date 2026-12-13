/* 课表助手 · iOS 网页版 —— 核心逻辑
 * 纯函数，不碰 DOM，Node 里也能 require（tests/core.test.js 靠这个跑）。
 * 口径与安卓版保持一致：
 *   - 周次从开学第一周的周一开始，默认 20 周
 *   - 一节课 = 时间区间 [start, start+lesson)，节间休息 break
 *   - 导出的 .ics 用浮动时间（没 Z、没 TZID），一周一个 VEVENT，带 -PT15M 提醒
 */
(function (root, factory) {
  if (typeof module === 'object' && module.exports) module.exports = factory();
  else root.KSCore = factory();
})(typeof self !== 'undefined' ? self : this, function () {
  'use strict';

  var DAY_NAMES = ['周一', '周二', '周三', '周四', '周五', '周六', '周日'];
  var DAY_SHORT = ['一', '二', '三', '四', '五', '六', '日'];
  var WEEKDAYS = ['MO', 'TU', 'WE', 'TH', 'FR', 'SA', 'SU'];

  /* ------------------------------------------------------------ 日期 */

  function pad2(n) { return n < 10 ? '0' + n : '' + n; }

  /** 'YYYY-MM-DD' -> 本地 0 点的 Date；非法返回 null */
  function parseDate(s) {
    if (!s || typeof s !== 'string') return null;
    var m = /^(\d{4})-(\d{2})-(\d{2})$/.exec(s.trim());
    if (!m) return null;
    var y = +m[1], mo = +m[2], d = +m[3];
    if (mo < 1 || mo > 12 || d < 1 || d > 31) return null;
    var dt = new Date(y, mo - 1, d);
    if (dt.getFullYear() !== y || dt.getMonth() !== mo - 1 || dt.getDate() !== d) return null;
    return dt;
  }

  function fmtDate(dt) {
    return dt.getFullYear() + '-' + pad2(dt.getMonth() + 1) + '-' + pad2(dt.getDate());
  }

  function startOfDay(dt) {
    return new Date(dt.getFullYear(), dt.getMonth(), dt.getDate());
  }

  function addDays(dt, n) {
    var d = new Date(dt.getFullYear(), dt.getMonth(), dt.getDate());
    d.setDate(d.getDate() + n);
    return d;
  }

  /** 返回所在周的周一（周一为一周第一天） */
  function mondayOf(dt) {
    var d = startOfDay(dt);
    var dow = (d.getDay() + 6) % 7; // 周一=0
    return addDays(d, -dow);
  }

  /** 两个日期相差多少整天（b - a） */
  function diffDays(a, b) {
    var ms = startOfDay(b) - startOfDay(a);
    return Math.round(ms / 86400000);
  }

  /** 当前是第几周（1 起）；未设开学日期返回 null */
  function weekOf(termStart, now) {
    var s = typeof termStart === 'string' ? parseDate(termStart) : termStart;
    if (!s) return null;
    var base = mondayOf(s);
    var days = diffDays(base, now || new Date());
    return Math.floor(days / 7) + 1;
  }

  /** 某周某天（周一=1）的日期 */
  function dateOf(termStart, week, day) {
    var s = typeof termStart === 'string' ? parseDate(termStart) : termStart;
    if (!s) return null;
    return addDays(mondayOf(s), (week - 1) * 7 + (day - 1));
  }

  /* ------------------------------------------------------------ 作息 */

  function parseHM(s) {
    var m = /^(\d{1,2}):(\d{2})$/.exec(s || '');
    if (!m) return 8 * 60;
    return (+m[1]) * 60 + (+m[2]);
  }

  function fmtHM(minutes) {
    var m = ((minutes % 1440) + 1440) % 1440;
    return pad2(Math.floor(m / 60)) + ':' + pad2(m % 60);
  }

  /** 第 n 节（1 起）的开始分钟数 */
  function sectionStart(tt, n) {
    var first = parseHM(tt.firstStart);
    var lesson = +tt.lesson || 45;
    var brk = +tt.brk || 0;
    return first + (n - 1) * (lesson + brk);
  }

  function sectionEnd(tt, n) {
    return sectionStart(tt, n) + (+tt.lesson || 45);
  }

  /** 一整天上完的分钟数（从 00:00 起） */
  function dayEndMinutes(tt) {
    return sectionEnd(tt, +tt.sections || 12);
  }

  /* ------------------------------------------------------------ 周次文本 */

  /** '1-16,17,18-20' -> [1..20]；也接受 '1-16周'、'1,3,5'、全角逗号 */
  function parseWeeks(text) {
    if (Array.isArray(text)) return text.slice().sort(function (a, b) { return a - b; });
    if (typeof text !== 'string' || !text.trim()) return [];
    var set = {};
    text.replace(/[，、;；\s]+/g, ',').replace(/周/g, '').split(',').forEach(function (part) {
      if (!part) return;
      var m = /^(\d+)\s*[-~—]\s*(\d+)$/.exec(part);
      if (m) {
        var a = +m[1], b = +m[2];
        if (a > b) { var t = a; a = b; b = t; }
        for (var i = a; i <= b && i - a < 60; i++) set[i] = 1;
        return;
      }
      var n = parseInt(part, 10);
      if (n > 0 && n < 100) set[n] = 1;
    });
    return Object.keys(set).map(Number).sort(function (a, b) { return a - b; });
  }

  /** [1,2,3,5,6,7,8] -> '1-3,5-8' */
  function generateWeekText(weeks) {
    var arr = (weeks || []).slice().sort(function (a, b) { return a - b; });
    var out = [], i = 0;
    while (i < arr.length) {
      var j = i;
      while (j + 1 < arr.length && arr[j + 1] === arr[j] + 1) j++;
      out.push(j > i ? arr[i] + '-' + arr[j] : '' + arr[i]);
      i = j + 1;
    }
    return out.join(',');
  }

  /* ------------------------------------------------------------ 课程 */

  function courseOfWeek(c, week) {
    var ws = c.weeks;
    if (!ws || !ws.length) return true; // 没写周次 = 每周都上
    return ws.indexOf(week) >= 0;
  }

  /** 某周某天（周一=1）的课程，按开始节次排序 */
  function coursesOf(schedule, week, day) {
    return (schedule.courses || []).filter(function (c) {
      return +c.day === day && courseOfWeek(c, week);
    }).sort(function (a, b) { return (+a.start) - (+b.start); });
  }

  /**
   * 同一天内分配列号，处理时间重叠的课程。
   * 返回 [{course, col, cols}]，cols 是这一簇里共用的列数。
   */
  function layoutDay(schedule, week, day) {
    var list = coursesOf(schedule, week, day);
    var items = list.map(function (c) {
      return { course: c, col: 0, cols: 1, _end: (+c.start) + (+c.span || 1) };
    });

    var cluster = [];
    var clusterEnd = 0;

    function flush() {
      if (!cluster.length) return;
      var cols = 0;
      cluster.forEach(function (it) { cols = Math.max(cols, it.col + 1); });
      cluster.forEach(function (it) { it.cols = cols; });
      cluster = [];
    }

    items.forEach(function (it) {
      var start = +it.course.start;
      if (cluster.length && start >= clusterEnd) flush();
      // 找同一簇里第一个空着的列
      var used = {};
      cluster.forEach(function (o) {
        if (+o.course.start + (+o.course.span || 1) > start) used[o.col] = 1;
      });
      var col = 0;
      while (used[col]) col++;
      it.col = col;
      cluster.push(it);
      clusterEnd = Math.max(clusterEnd, it._end);
    });
    flush();

    return items.map(function (it) {
      return { course: it.course, col: it.col, cols: it.cols };
    });
  }

  /** 稳定色相：同一门课每次都一样 */
  function hueOf(name) {
    var s = String(name || '');
    var h = 0;
    for (var i = 0; i < s.length; i++) h = (h * 31 + s.charCodeAt(i)) % 360;
    // 避开过黄/过绿的区间，保证文字可读
    return 200 + (h % 110) - 55;
  }

  /** 网格需要多少行 */
  function rowsFor(schedule) {
    var n = +((schedule.timetable || {}).sections) || 12;
    (schedule.courses || []).forEach(function (c) {
      var end = (+c.start) + (+c.span || 1) - 1;
      if (end > n) n = end;
    });
    return n;
  }

  /* ------------------------------------------------------------ 规范化 */

  var DEFAULT_SETTINGS = {
    termLabel: '',
    termStart: '',
    hideWeekend: false,
    theme: 'auto'
  };

  var DEFAULT_TIMETABLE = {
    firstStart: '08:00',
    lesson: 45,
    brk: 10,
    sections: 12
  };

  function uid() {
    return 'c' + Date.now().toString(36) + Math.random().toString(36).slice(2, 7);
  }

  /** 把任意来源的数据捏成内部结构；兼容安卓版 Schedule.toJson() */
  function normalize(raw) {
    var src = raw && typeof raw === 'object' ? raw : {};
    var tt = src.timetable || src.timeTable || {};
    var timetable = {
      firstStart: tt.firstStart || tt.startTime || DEFAULT_TIMETABLE.firstStart,
      lesson: +(tt.lesson || tt.lessonMinutes || DEFAULT_TIMETABLE.lesson),
      brk: +(tt.brk != null ? tt.brk : (tt.breakMinutes != null ? tt.breakMinutes : DEFAULT_TIMETABLE.brk)),
      sections: +(tt.sections || tt.dailySections || DEFAULT_TIMETABLE.sections)
    };
    if (!/^\d{1,2}:\d{2}$/.test(timetable.firstStart)) timetable.firstStart = DEFAULT_TIMETABLE.firstStart;
    if (!(timetable.lesson > 0)) timetable.lesson = DEFAULT_TIMETABLE.lesson;
    if (!(timetable.brk >= 0)) timetable.brk = DEFAULT_TIMETABLE.brk;
    if (!(timetable.sections > 0)) timetable.sections = DEFAULT_TIMETABLE.sections;

    var settings = Object.assign({}, DEFAULT_SETTINGS, src.settings || {});
    if (settings.theme !== 'light' && settings.theme !== 'dark') settings.theme = 'auto';

    var courses = (Array.isArray(src.courses) ? src.courses : []).map(function (c) {
      var weeks = c.weeks;
      if (typeof weeks === 'string') weeks = parseWeeks(weeks);
      if (!Array.isArray(weeks)) weeks = [];
      return {
        id: c.id || uid(),
        name: String(c.name || c.courseName || '').trim() || '未命名课程',
        teacher: String(c.teacher || '').trim(),
        room: String(c.room || c.location || '').trim(),
        day: Math.min(7, Math.max(1, +c.day || 1)),
        start: Math.max(1, +c.start || 1),
        span: Math.max(1, +c.span || 1),
        weeks: weeks.filter(function (w) { return w > 0 && w < 100; })
          .sort(function (a, b) { return a - b; })
      };
    });

    return { settings: settings, timetable: timetable, courses: courses };
  }

  function emptySchedule() {
    return normalize({});
  }

  /* ------------------------------------------------------------ ICS 导出 */

  /** RFC 5545：每 75 字节折一行，折行以空格开头 */
  function foldIcsLine(line) {
    var bytes = 0, out = '', cur = '';
    for (var i = 0; i < line.length; i++) {
      var ch = line[i];
      var w = ch.charCodeAt(0) > 0x7f ? 3 : 1;
      if (bytes + w > 73) {
        out += cur + '\r\n ';
        cur = '';
        bytes = 1;
      }
      cur += ch;
      bytes += w;
    }
    return out + cur;
  }

  function escIcs(s) {
    return String(s == null ? '' : s)
      .replace(/\\/g, '\\\\')
      .replace(/;/g, '\\;')
      .replace(/,/g, '\\,')
      .replace(/\r?\n/g, '\\n');
  }

  function icsDate(dt) {
    return dt.getFullYear() + pad2(dt.getMonth() + 1) + pad2(dt.getDate());
  }

  function icsDateTime(minutes, date) {
    return icsDate(date) + 'T' + pad2(Math.floor(minutes / 60) % 24) + pad2(minutes % 60) + '00';
  }

  /**
   * 导出 .ics：一周一个 VEVENT（RRULE WEEKLY，UNTIL 到学期末），
   * 时间用浮动时间，上课前 15 分钟提醒。
   */
  function buildIcs(schedule, opts) {
    opts = opts || {};
    var s = normalize(schedule);
    var tt = s.timetable;
    var stamp = opts.now || new Date();
    var termStart = parseDate(s.settings.termStart);

    var lines = [
      'BEGIN:VCALENDAR',
      'VERSION:2.0',
      'PRODID:-//KeSchedule//iOS Web 1.0//CN',
      'CALSCALE:GREGORIAN',
      'METHOD:PUBLISH',
      'X-WR-CALNAME:' + escIcs(opts.calendarName || '课表'),
      'X-WR-TIMEZONE:Asia/Shanghai'
    ];

    if (!termStart) {
      // 没开学日期就没法算具体日期，只能导出一个带说明的空日历
      lines.push('X-KS-TERMSTART:');
    } else {
      lines.push('X-KS-TERMSTART:' + fmtDate(termStart));
    }

    var maxWeek = 1;
    (s.courses || []).forEach(function (c) {
      (c.weeks || []).forEach(function (w) { if (w > maxWeek) maxWeek = w; });
    });

    s.courses.forEach(function (c) {
      var weeks = (c.weeks && c.weeks.length) ? c.weeks : rangeArr(1, maxWeek);
      if (termStart) {
        // 有开学日期：一周一个 VEVENT，精确到每一周
        weeks.forEach(function (w) { lines.push.apply(lines, eventLines(c, w, tt, termStart, stamp)); });
      } else {
        // 没开学日期：用 DTSTART 占位 + 注释
        var d = new Date(stamp.getFullYear(), stamp.getMonth(), stamp.getDate());
        var ev = eventLines(c, 1, tt, d, stamp);
        ev = ev.map(function (l) {
          return l.indexOf('DESCRIPTION:') === 0 ? l + '（未设开学日期，请在设置里填）' : l;
        });
        lines.push.apply(lines, ev);
      }
    });

    lines.push('END:VCALENDAR');
    return lines.map(foldIcsLine).join('\r\n') + '\r\n';
  }

  function rangeArr(a, b) {
    var out = [];
    for (var i = a; i <= b; i++) out.push(i);
    return out;
  }

  function eventLines(c, week, tt, termStart, stamp) {
    var date = dateOf(termStart, week, c.day);
    if (!date) return [];
    var start = sectionStart(tt, c.start);
    var end = sectionEnd(tt, c.start + (+c.span || 1) - 1);
    var uidStr = 'c' + c.day + '-w' + week + '-d' + c.day + '-s' + c.start + '-' + (c.id || '') + '@keschedule.app';
    var desc = [];
    if (c.teacher) desc.push('教师：' + c.teacher);
    desc.push('周次：第 ' + week + ' 周');
    desc.push('节次：第 ' + c.start + (c.span > 1 ? '-' + (c.start + c.span - 1) : '') + ' 节');

    return [
      'BEGIN:VEVENT',
      'UID:' + escIcs(uidStr),
      'DTSTAMP:' + icsDateTime(0, stamp).replace(/T000000$/, 'T000000') + 'Z'.replace('Z', ''),
      'DTSTART:' + icsDateTime(start, date),
      'DTEND:' + icsDateTime(end, date),
      'SUMMARY:' + escIcs(c.name),
      'LOCATION:' + escIcs(c.room),
      'DESCRIPTION:' + escIcs(desc.join('\\n')),
      'SEQUENCE:0',
      'STATUS:CONFIRMED',
      'TRANSP:OPAQUE',
      'BEGIN:VALARM',
      'ACTION:DISPLAY',
      'DESCRIPTION:' + escIcs(c.name),
      'TRIGGER:-PT15M',
      'END:VALARM',
      'END:VEVENT'
    ];
  }

  /* ------------------------------------------------------------ ICS 导入 */

  function unescapeIcs(s) {
    return String(s || '')
      .replace(/\\n/gi, '\n')
      .replace(/\\,/g, ',')
      .replace(/\\;/g, ';')
      .replace(/\\\\/g, '\\');
  }

  /** 展开折行 */
  function unfold(text) {
    return String(text || '').replace(/\r\n[ \t]/g, '').replace(/\n[ \t]/g, '').replace(/\r/g, '');
  }

  /** 解析 ICS 文本 -> schedule */
  function parseIcs(text) {
    var body = unfold(text);
    var lines = body.split('\n');
    var events = [];
    var cur = null;
    var termStart = '';
    var calName = '';

    lines.forEach(function (raw) {
      var line = raw.trim();
      if (!line) return;
      var idx = line.indexOf(':');
      if (idx < 0) return;
      var head = line.slice(0, idx);
      var val = line.slice(idx + 1);
      var name = head.split(';')[0].toUpperCase();

      if (name === 'X-KS-TERMSTART') { termStart = val.trim(); return; }
      if (name === 'X-WR-CALNAME') { calName = unescapeIcs(val); return; }
      if (name === 'BEGIN' && val.trim().toUpperCase() === 'VEVENT') { cur = {}; return; }
      if (name === 'END' && val.trim().toUpperCase() === 'VEVENT') {
        if (cur) events.push(cur);
        cur = null;
        return;
      }
      if (!cur) return;

      if (name === 'SUMMARY') cur.summary = unescapeIcs(val);
      else if (name === 'LOCATION') cur.location = unescapeIcs(val);
      else if (name === 'DESCRIPTION') cur.description = unescapeIcs(val);
      else if (name === 'DTSTART') cur.dtstart = val.trim();
      else if (name === 'DTEND') cur.dtend = val.trim();
      else if (name === 'UID') cur.uid = val.trim();
    });

    var courses = [], seen = {};

    events.forEach(function (ev) {
      var m = /^(\d{4})(\d{2})(\d{2})T(\d{2})(\d{2})(\d{2})/.exec(ev.dtstart || '');
      var em = /^(\d{4})(\d{2})(\d{2})T(\d{2})(\d{2})(\d{2})/.exec(ev.dtend || '');
      if (!m) return;
      var date = new Date(+m[1], +m[2] - 1, +m[3]);
      var startMin = (+m[4]) * 60 + (+m[5]);

      // 从 DESCRIPTION 里把教师拉出来
      var teacher = '';
      var tm = /教师[：:]\s*([^\n]+)/.exec(ev.description || '');
      if (tm) teacher = tm[1].trim();

      var week = termStart ? (weekOf(termStart, date) || 1) : 1;
      var day = ((date.getDay() + 6) % 7) + 1;
      var span = 1;
      if (em) {
        var endMin = (+em[4]) * 60 + (+em[5]);
        var fallback = { firstStart: fmtHM(startMin), lesson: Math.max(1, endMin - startMin), brk: 0 };
        span = Math.max(1, Math.round((endMin - startMin) / (fallback.lesson || 1)));
      }

      var key = [ev.summary, ev.location, day, startMin, span].join('|');
      if (seen[key]) return;
      seen[key] = 1;

      courses.push({
        id: uid(),
        name: ev.summary || '未命名课程',
        teacher: teacher,
        room: ev.location || '',
        day: day,
        start: 1,
        span: span,
        weeks: [week]
      });
    });

    return normalize({ settings: { termStart: termStart, termLabel: calName }, courses: courses });
  }

  return {
    DAY_NAMES: DAY_NAMES,
    DAY_SHORT: DAY_SHORT,
    WEEKDAYS: WEEKDAYS,
    pad2: pad2,
    parseDate: parseDate,
    fmtDate: fmtDate,
    startOfDay: startOfDay,
    addDays: addDays,
    mondayOf: mondayOf,
    diffDays: diffDays,
    weekOf: weekOf,
    dateOf: dateOf,
    parseHM: parseHM,
    fmtHM: fmtHM,
    sectionStart: sectionStart,
    sectionEnd: sectionEnd,
    dayEndMinutes: dayEndMinutes,
    parseWeeks: parseWeeks,
    generateWeekText: generateWeekText,
    courseOfWeek: courseOfWeek,
    coursesOf: coursesOf,
    layoutDay: layoutDay,
    hueOf: hueOf,
    rowsFor: rowsFor,
    normalize: normalize,
    emptySchedule: emptySchedule,
    uid: uid,
    buildIcs: buildIcs,
    parseIcs: parseIcs,
    unfold: unfold,
    escIcs: escIcs,
    foldIcsLine: foldIcsLine
  };
});
