/*
 * 课表助手 · 网页版 —— 课表解析内核
 *
 * 规则与安卓 2.1.x 的 parse/grid 以及 TextScheduleImport 对齐，解决网页版「认不全」的问题：
 *   1. 表头支持「星期一 / 周一 / 一 / Mon」和「12-07 / 12/8 / 12月9日」日期列；
 *   2. 节次支持阿拉伯数字、中文数字（第九十节）、「第一二节」，读不到时按行序递增而不是硬套总行数；
 *   3. 用网格矩阵摊平 rowspan / colspan，跨节的课块不会再把后面的列整体顶错位；
 *   4. 一格多门课：横线分隔之外，还支持「课名 教师 1-16[1-2] 教1-101」这种整格压成一行、以周次方括号为锚点的写法；
 *   5. 字段归属按「标签优先 → 课名 → 周次 → 地点 → 教师」的顺序判断，教师会剥掉职称，地点认得「A101」「三教3106」；
 *   6. 周次先摘掉 [01-02节] 再解析，避免把节次当周次；「3-10|双周」也认；
 *   7. 同名课在同一天首尾相接会缝成一整块（跨度 ≤4 节、周次要有交集），并清掉误塞进教师栏的课名与地点。
 *
 * 纯文本（复制丢了表格结构）走三条路：文本网格 / 逐行序列 / 单行内联，最后按完整度取最好的一份。
 */
(function (root) {
  'use strict';

  var K = root.KSCore;

  var MAX_WEEK = 25;
  var MAX_SECTION = 20;

  var DAY_MAP = { '一': 1, '二': 2, '三': 3, '四': 4, '五': 5, '六': 6, '日': 7, '天': 7, '1': 1, '2': 2, '3': 3, '4': 4, '5': 5, '6': 6, '7': 7 };
  var EN_DAY = { mon: 1, tue: 2, wed: 3, thu: 4, fri: 5, sat: 6, sun: 7 };

  var CN_DIGIT = { '一': 1, '二': 2, '三': 3, '四': 4, '五': 5, '六': 6, '七': 7, '八': 8, '九': 9, '十': 10 };

  /** 字段标签：带冒号出现时直接归字段 */
  var LABELS = ['课程名称', '课程', '课名', '任课教师', '授课教师', '教师', '老师', '上课地点', '地点', '教室', '场地', '时间', '周次', '节次', '备注', '班级', '校区'];

  /** 行头的时段列 */
  var BUCKETS = ['早晨', '上午', '中午', '午间', '下午', '傍晚', '晚上'];

  var HEADER_WORDS = /^(节次?|节|星期[一二三四五六日天]?|周[一二三四五六日天]|上午|下午|晚上|中午|时间|备注|课程|课程名称|教师|老师|地点|教室|班级|校区|星期几|周次)$/;

  var DAY_RE = /(?:星期|礼拜|周)\s*([一二三四五六日天1-7])/;
  var SECTION_HEAD_RE = /^\s*第?\s*\d{1,2}(?:\s*[-~—－至]\s*\d{1,2})?\s*节/;
  var CLOCK_RE = /\d{1,2}:\d{2}(?:\s*[-~—－]\s*\d{1,2}:\d{2})?/g;
  var BRACKET_SECTION_RE = /\[\s*(\d{1,2})\s*(?:[-~—－]\s*(\d{1,2}))?\s*节?\s*]/g;
  var SEP_RE = /[-—_=]{4,}/;
  var LOCATION_RE = /(楼|室|馆|场|中心|实验|机房|校区|阶梯|教\d|[A-Ea-e]\d{2,})/;
  var PLAIN_ROOM_RE = /^[A-Za-z]{0,3}\d{2,}[A-Za-z0-9-]*$/;
  var PLACE_WORD_RE = /(楼|室|馆|场|中心|机房|校区|实验|教\d)/;

  /** 周次里混着逗号时必须先保护住，否则「1-5,7-18」会被拆成两段只留前半截 */
  var WEEK_COMMA_RE = /\d{1,2}\s*[-~—－]\s*\d{1,2}\s*[,，]\s*\d{1,2}/;

  // ================================================================ 星期
  function dayOf(text) {
    var raw = String(text == null ? '' : text).trim();
    if (!raw) return 0;
    var m = DAY_RE.exec(raw);
    if (m) return DAY_MAP[m[1]] || 0;
    var en = EN_DAY[raw.toLowerCase()];
    if (en) return en;
    return 0;
  }

  /** 「12-07」「12/8」「12月9日」→ 星期几（跨年学期按 8 月分界） */
  function dayFromDate(text) {
    var m = /(\d{1,2})\s*[-/月.]\s*(\d{1,2})/.exec(String(text || ''));
    if (!m) return 0;
    var month = Number(m[1]);
    var day = Number(m[2]);
    if (month < 1 || month > 12 || day < 1 || day > 31) return 0;
    var now = new Date();
    var year = now.getFullYear();
    if (month < 8 && now.getMonth() + 1 >= 8) year += 1;
    var d = new Date(year, month - 1, day);
    var wd = d.getDay();
    return wd === 0 ? 7 : wd;
  }

  // ================================================================ 节次
  /** 「十一十二」→ [11,12]、「第一二节」→ [1,2]、「第九十节」→ [9,10] */
  function chineseNumbers(text) {
    var s = String(text || '');
    [[11, '十一'], [12, '十二'], [13, '十三'], [14, '十四']].forEach(function (pair) {
      s = s.split(pair[1]).join(pair[0] + ',');
    });
    s = s.split('十').join('10,');
    var digits = ['一', '二', '三', '四', '五', '六', '七', '八', '九'];
    digits.forEach(function (ch, index) {
      s = s.split(ch).join((index + 1) + ',');
    });
    var out = [];
    String(s).replace(/\d+/g, function (num) {
      var n = Number(num);
      if (n >= 1 && n <= MAX_SECTION) out.push(n);
      return num;
    });
    return out;
  }

  /** 行首文字 → [起, 止]；读不到返回 null */
  function sectionSpan(text) {
    var s = String(text == null ? '' : text).replace(/\s+/g, '').trim();
    if (!s || s.length > 14) return null;
    // 「1-16周」「3-10周(双)」是周次，不是节次
    if (/周/.test(s)) return null;
    // 「教1-101」「A101」「三教3106」是地点，里面的数字不是节次
    if (/(楼|室|馆|场|中心|机房|校区|实验|教\d|[A-Za-z]+\d)/.test(s)) return null;
    if (DAY_RE.test(s) || /^周[一二三四五六日天]$/.test(s)) return null;

    // 没有「节」字时，整串必须只剩数字和中文字数（1-2 / 一二 / 3,4），
    // 否则「张三」这种教师名里的「三」会被当成第 3 节
    if (s.indexOf('节') < 0) {
      var residue = s.replace(/[0-9一二三四五六七八九十]/g, '').replace(/[-~—－至到,，、,]/g, '');
      if (residue) return null;
    }

    var nums = [];
    String(s).replace(/\d{1,2}/g, function (num) {
      var n = Number(num);
      if (n >= 1 && n <= MAX_SECTION) nums.push(n);
      return num;
    });
    if (!nums.length) nums = chineseNumbers(s);
    if (!nums.length) return null;
    return [Math.min.apply(null, nums), Math.max.apply(null, nums)];
  }

  function isBucketCell(text) {
    var s = String(text == null ? '' : text).replace(/[\s\u3000]/g, '');
    if (!s || s.length > 6) return false;
    for (var i = 0; i < BUCKETS.length; i++) {
      if (s.indexOf(BUCKETS[i]) === 0) return true;
    }
    return false;
  }

  // ================================================================ 周次
  function cleanWeekText(raw) {
    var s = String(raw || '');
    if (!s.trim()) return '';
    return s
      .replace(/\d{1,2}\s*[~～—-]\s*\d{1,2}\s*小节/g, ' ')
      .replace(/\[\s*\d{1,2}\s*(?:[~～—-]\s*\d{1,2}\s*)?节?\s*]/g, ' ')
      .replace(/[（(]\s*全部\s*[)）]/g, '')
      .replace(/（周）/g, '周')
      .replace(/\(周\)/g, '周')
      .replace(/^\s*第\s*/, '')
      .replace(/[\s\u3000]+/g, ' ')
      .trim();
  }

  /**
   * 一行文字 → 周次。只有「带周字」或「整行就是一个范围」才算，
   * 这样「教2-303」不会被读成第 2-25 周。
   */
  function weeksOfText(raw) {
    var t = String(raw == null ? '' : raw).replace(/\u00a0/g, ' ').trim();
    if (!t) return { weeks: [], text: '' };
    var stripped = t.replace(BRACKET_SECTION_RE, ' ').replace(CLOCK_RE, ' ').trim();
    if (!stripped) return { weeks: [], text: '' };

    var hasWeekWord = /周/.test(stripped);
    var plain = /^\d{1,2}(?:\s*[-~—－至到]\s*\d{1,2})?(?:\s*[,，、]\s*\d{1,2}(?:\s*[-~—－至到]\s*\d{1,2})?)*$/.test(stripped);
    if (!hasWeekWord && !plain) return { weeks: [], text: '' };

    var norm = stripped.replace(/\s*[|｜]\s*(单|双)\s*周/g, '周($1)');
    var parsed = K && K.parseWeeks ? K.parseWeeks(norm) : { weeks: [] };
    var weeks = (parsed.weeks || []).filter(function (w) { return w >= 1 && w <= MAX_WEEK; });
    return { weeks: weeks, text: cleanWeekText(t) };
  }

  /** 行首要用的方括号节次：[01-02节] / [1-2] → [1,2] */
  function bracketSection(text) {
    var s = String(text || '');
    BRACKET_SECTION_RE.lastIndex = 0;
    var m = BRACKET_SECTION_RE.exec(s);
    if (!m) return null;
    var a = Number(m[1]);
    var b = m[2] ? Number(m[2]) : a;
    if (!(a >= 1 && a <= MAX_SECTION)) return null;
    if (!(b >= 1 && b <= MAX_SECTION)) b = a;
    return [Math.min(a, b), Math.max(a, b)];
  }

  // ================================================================ 字段形态
  function isLocationLike(token) {
    var s = String(token || '').trim();
    if (s.length < 2 || s.length > 40) return false;
    if (/周/.test(s)) return false;
    if (PLAIN_ROOM_RE.test(s)) return true;
    return LOCATION_RE.test(s) && /\d/.test(s);
  }

  /** 「体育馆」「第三教学楼」这类不带门牌的地点：字段归属用，不用要求有数字 */
  function isPlaceText(text) {
    var s = String(text || '').trim();
    if (s.length < 2 || s.length > 14) return false;
    if (/周/.test(s)) return false;
    return /(楼|室|馆|场|中心|机房|校区|实验|教\d)/.test(s);
  }

  /** 「【第三教学楼】」这种只写了楼名的，信息比「三教3106」少 */
  function isBuildingOnly(text) {
    var s = String(text || '').trim();
    return s.length >= 3 && s.charAt(0) === '【' && s.charAt(s.length - 1) === '】';
  }

  function isTeacherLike(text) {
    var s = String(text || '').trim();
    if (!s || s.length > 24) return false;
    var pieces = s.split(/[,，、\s\u3000]+/).filter(Boolean);
    if (!pieces.length || pieces.length > 4) return false;
    return pieces.every(function (piece) {
      var name = piece.replace(/(高级实验师|副教授|实验师|研究员|教授|讲师|助教|其他)$/, '');
      if (name.length < 2 || name.length > 5) return false;
      if (!/^[\u4e00-\u9fa5]+$/.test(name)) return false;
      if (PLACE_WORD_RE.test(name)) return false;
      if (LABELS.indexOf(name) >= 0) return false;
      return true;
    });
  }

  function cleanTeacher(raw) {
    var s = String(raw || '').trim();
    if (!s) return '';
    var seen = {};
    return s.split(/[,，、\s\u3000／/]+/)
      .map(function (piece) {
        return piece.trim().replace(/(副教授|教授|讲师|助教|高级实验师|实验师|研究员|其他)$/, '');
      })
      .filter(function (piece) {
        if (!piece || PLACE_WORD_RE.test(piece)) return false;
        if (seen[piece]) return false;
        seen[piece] = 1;
        return true;
      })
      .join(',');
  }

  function plausibleName(text) {
    var s = String(text || '').trim();
    if (s.length < 2 || s.length > 40) return false;
    if (HEADER_WORDS.test(s)) return false;
    if (LABELS.indexOf(s) >= 0) return false;
    if (/^\d+$/.test(s)) return false;
    if (SECTION_HEAD_RE.test(s)) return false;
    if (CLOCK_RE.test(s)) { CLOCK_RE.lastIndex = 0; return false; }
    CLOCK_RE.lastIndex = 0;
    if (/^[\d\s.,，、\-~—－/:：()（）\[\]【】]+$/.test(s)) return false;
    if (isBucketCell(s)) return false;
    return true;
  }

  // ================================================================ 单元格取文本
  function rawText(cell) {
    if (!cell) return '';
    var clone = cell.cloneNode ? cell.cloneNode(true) : null;
    if (!clone) return String(cell.textContent || '');
    var doc = clone.ownerDocument;
    if (doc) {
      Array.prototype.forEach.call(clone.querySelectorAll('br'), function (br) {
        br.parentNode.replaceChild(doc.createTextNode('\n'), br);
      });
      Array.prototype.forEach.call(clone.querySelectorAll('hr'), function (hr) {
        hr.parentNode.replaceChild(doc.createTextNode('\n----\n'), hr);
      });
      Array.prototype.forEach.call(clone.querySelectorAll('div,p,li,span'), function (el) {
        el.appendChild(doc.createTextNode('\n'));
      });
      Array.prototype.forEach.call(clone.querySelectorAll('tr'), function (tr) {
        tr.appendChild(doc.createTextNode('\n'));
      });
    }
    return String(clone.textContent || '').replace(/\u00a0/g, ' ');
  }

  /** 有些门户只把课程信息放在 title / data-* 里，一并收集 */
  function cellExtras(cell) {
    var out = [];
    if (!cell || !cell.querySelectorAll) return out;
    var nodes = cell.querySelectorAll('[title],[data-course],[data-name],[data-teacher],[data-room],[data-week],[data-time]');
    var seen = {};
    Array.prototype.forEach.call(nodes, function (el) {
      ['title', 'data-course', 'data-name', 'data-teacher', 'data-room', 'data-week', 'data-time'].forEach(function (attr) {
        var value = el.getAttribute(attr);
        if (!value) return;
        value = String(value).replace(/\s+/g, ' ').trim();
        if (!value || value.length > 60 || seen[value]) return;
        seen[value] = 1;
        out.push(value);
      });
    });
    return out;
  }

  function cellText(cell) {
    var text = rawText(cell);
    var extras = cellExtras(cell);
    return extras.length ? text + '\n' + extras.join('\n') : text;
  }

  // ================================================================ 一格 → 若干组字段行
  /** 按空白把「课名 教师 1-16[1-2] 教1-101」拆成 token */
  function splitTokens(text) {
    return String(text || '').split(/[\s\u3000]+/).map(function (x) { return x.trim(); }).filter(Boolean);
  }

  /**
   * 整格被压成一行时，以「周次[节次]」为锚点切分：
   * 「高等数学 张三 1-16[1-2] 教1-101 大学英语 李四 1-16[3-4] 教2-201」
   */
  function splitByAnchor(line) {
    var re = /(\d{1,2}(?:\s*[-~—－]\s*\d{1,2})?(?:\s*[,，]\s*\d{1,2}(?:\s*[-~—－]\s*\d{1,2})?)*)\s*(?:周)?\s*\[\s*(\d{1,2})(?:\s*[-~—－]\s*(\d{1,2}))?\s*节?\s*\]/g;
    var hits = [];
    var m;
    while ((m = re.exec(line)) !== null) {
      hits.push({ index: m.index, end: re.lastIndex, weekText: m[1], section: [Number(m[2]), m[3] ? Number(m[3]) : Number(m[2])] });
    }
    if (hits.length < 2) return null;

    var groups = [];
    var cursor = 0;
    var pending = [];
    for (var i = 0; i < hits.length; i++) {
      var hit = hits[i];
      var before = splitTokens(line.slice(cursor, hit.index));
      cursor = hit.end;

      // 锚点前如果先出现了教室，且上一门还没写地点，多出来的那截属于上一门
      if (groups.length && groups[groups.length - 1].fields <= 3) {
        while (before.length && isLocationLike(before[0]) && !groups[groups.length - 1].location) {
          groups[groups.length - 1].location = before.shift();
        }
      }

      var head = before.slice();
      var teacher = '';
      if (head.length >= 2 && isTeacherLike(head[head.length - 1])) {
        teacher = head.pop();
      }
      groups.push({
        name: head.join(' '),
        teacher: teacher,
        location: '',
        fields: 1,
        weeks: weeksOfText(hit.weekText + '周').weeks,
        weekText: hit.weekText + '周',
        section: hit.section
      });
      pending = groups[groups.length - 1];
    }

    // 最后一门后面剩下的 token：地点归它
    var tail = splitTokens(line.slice(cursor));
    if (pending) {
      for (var j = 0; j < tail.length; j++) {
        if (!pending.location && isLocationLike(tail[j])) { pending.location = tail[j]; break; }
      }
    }

    return groups.map(function (group) {
      var lines = [group.name];
      if (group.teacher) lines.push(group.teacher);
      if (group.weekText) lines.push(group.weekText);
      if (group.location) lines.push(group.location);
      return { lines: lines.filter(Boolean), section: group.section };
    });
  }

  /** 单元格 → [{lines, section?}]，一格多门课已经切开 */
  function cellGroups(cell) {
    var text = cellText(cell);
    var out = [];
    if (!text.trim()) return out;

    String(text).split(SEP_RE).forEach(function (chunk) {
      var raw = chunk.replace(/\u00a0/g, ' ').trim();
      if (!raw) return;

      // 整块被压成一行（或 div 分行但其实是一行）时才走锚点切分，正常多行格子不拆
      var flatText = raw.replace(/\s*\n\s*/g, ' ').trim();
      if (flatText.length > 24) {
        var anchored = splitByAnchor(flatText);
        if (anchored && anchored.length >= 2) {
          anchored.forEach(function (group) { out.push(group); });
          return;
        }
      }

      var lines = raw.split('\n').map(function (x) { return x.trim(); }).filter(Boolean);
      if (lines.length) out.push({ lines: lines });
    });
    return out;
  }

  function isRowHeaderCell(lines) {
    if (!lines.length) return true;
    return lines.every(function (line) {
      var s = String(line || '').trim();
      if (!s) return true;
      if (HEADER_WORDS.test(s)) return true;
      if (LABELS.indexOf(s) >= 0) return true;
      if (isBucketCell(s)) return true;
      if (sectionSpan(s) !== null && s.length <= 6) return true;
      return false;
    });
  }

  // ================================================================ 字段行 → 课程
  function weeksOf(lines, fallback) {
    for (var i = 0; i < lines.length; i++) {
      if (isLocationLike(lines[i])) continue;   // 教2-303 不能被读成 2-303 周
      var parsed = weeksOfText(lines[i]);
      if (parsed.weeks.length) return parsed;
    }
    return fallback ? { weeks: fallback, text: '' } : { weeks: [], text: '' };
  }

  function buildCourse(lines, day, start, end, weekInfo, bracket) {
    var list = (lines || []).filter(Boolean);
    if (!list.length) return null;

    var name = '';
    var teacher = '';
    var location = '';
    var weekText = '';

    list.forEach(function (rawLine) {
      var text = String(rawLine || '').trim();
      if (!text) return;
      if (LABELS.indexOf(text.replace(/[：:\s]+$/, '')) >= 0) return;

      var label = '';
      var value = '';
      var colon = text.indexOf('：') >= 0 ? text.indexOf('：') : text.indexOf(':');
      if (colon > 0) {
        label = text.slice(0, colon).trim();
        value = text.slice(colon + 1).trim();
      }
      if (value && LABELS.indexOf(label) >= 0) {
        if (/^(课程|课程名称|课名)$/.test(label)) { if (!name) name = value; return; }
        if (/^(教师|老师|任课教师|授课教师)$/.test(label)) { if (!teacher) teacher = value; return; }
        if (/^(教室|地点|上课地点|场地)$/.test(label)) { if (!location) location = value; return; }
        if (/^周次$/.test(label)) { if (!weekText) weekText = value; return; }
        return;
      }
      if (LABELS.indexOf(text) >= 0 || HEADER_WORDS.test(text)) return;

      // 门户常把课名写两遍，第二遍会被当成教师
      if (name && text === name.trim()) return;

      if (!name && text.length >= 2 && text.length <= 40) { name = text; return; }

      var parsed = weeksOfText(text);
      if (parsed.weeks.length) {
        if (!weekText) weekText = parsed.text;
        return;
      }

      if (!location || (isBuildingOnly(location) && !isBuildingOnly(text))) {
        if (isPlaceText(text) || isLocationLike(text)) { location = text; return; }
      }

      if (!teacher && isTeacherLike(text)) teacher = text;
    });

    if (!name || !plausibleName(name)) return null;

    var weeks = weekInfo && weekInfo.weeks.length ? weekInfo.weeks : weeksOfText(weekText).weeks;
    var secStart = bracket ? bracket[0] : start;
    var secEnd = bracket ? bracket[1] : end;
    var text = cleanWeekText(weekText) || (K && K.generateWeekText ? K.generateWeekText(weeks) : '');

    return {
      name: name.trim(),
      teacher: cleanTeacher(teacher),
      location: location.trim(),
      day: day,
      start: secStart,
      end: secEnd,
      weeks: weeks,
      weekText: text
    };
  }

  // ================================================================ 合并
  function compressWeeks(weeks) {
    var list = [];
    var seen = {};
    (weeks || []).forEach(function (w) {
      if (w >= 1 && w <= MAX_WEEK && !seen[w]) { seen[w] = 1; list.push(w); }
    });
    list.sort(function (a, b) { return a - b; });
    if (!list.length) return '';
    var parts = [];
    var from = list[0];
    var to = from;
    for (var i = 1; i <= list.length; i++) {
      var current = list[i];
      if (current != null && current === to + 1) { to = current; continue; }
      parts.push(from === to ? String(from) : from + '-' + to);
      if (current != null) { from = current; to = current; }
    }
    return parts.join(',') + '周';
  }

  function joinField(a, b) {
    a = String(a || '').trim();
    b = String(b || '').trim();
    if (!a) return b;
    if (!b || a === b) return a;
    if (a.indexOf(b) >= 0) return a;
    if (b.indexOf(a) >= 0) return b;
    return a + '/' + b;
  }

  function weeksOverlap(a, b) {
    if (!a.weeks.length && !b.weeks.length) return true;
    if (!a.weeks.length || !b.weeks.length) return false;
    return a.weeks.some(function (w) { return b.weeks.indexOf(w) >= 0; });
  }

  /** 同名同天、首尾相接、跨度 ≤4 节、周次有交集 → 缝成一块 */
  function mergeSameName(courses) {
    if (courses.length < 2) return courses;
    var buckets = {};
    var order = [];
    courses.forEach(function (course) {
      var key = course.name.trim() + '|' + course.day;
      if (!buckets[key]) { buckets[key] = []; order.push(key); }
      buckets[key].push(course);
    });

    var out = [];
    order.forEach(function (key) {
      var group = buckets[key].slice().sort(function (a, b) { return a.start - b.start || a.end - b.end; });
      var current = null;
      group.forEach(function (next) {
        if (!current) { current = next; return; }
        var adjacent = next.start >= current.start && next.start <= current.end + 1;
        var span = Math.max(current.end, next.end) - current.start + 1;
        var sameSlot = current.start === next.start && current.end === next.end;
        var canMerge = sameSlot || weeksOverlap(current, next);
        if (adjacent && span <= 4 && canMerge) {
          var merged = [];
          (current.weeks || []).concat(next.weeks || []).forEach(function (w) {
            if (w >= 1 && merged.indexOf(w) < 0) merged.push(w);
          });
          merged.sort(function (a, b) { return a - b; });
          current = {
            name: current.name,
            teacher: joinField(current.teacher, next.teacher),
            location: joinField(current.location, next.location),
            day: current.day,
            start: Math.min(current.start, next.start),
            end: Math.max(current.end, next.end),
            weeks: merged,
            weekText: compressWeeks(merged) || current.weekText || next.weekText
          };
        } else {
          out.push(current);
          current = next;
        }
      });
      if (current) out.push(current);
    });
    return out;
  }

  /** 教师栏里混进课名 / 地点时清掉 */
  function cleanTeachers(courses) {
    var names = {};
    courses.forEach(function (c) { if (c.name) names[c.name.trim()] = 1; });
    return courses.map(function (course) {
      if (!course.teacher) return course;
      var pieces = String(course.teacher).split(/[,，、／/]+/).map(function (x) { return x.trim(); })
        .filter(function (x) {
          if (!x) return false;
          if (names[x] || x === course.name.trim()) return false;
          if (PLACE_WORD_RE.test(x)) return false;
          return true;
        });
      var cleaned = pieces.filter(function (x, i) { return pieces.indexOf(x) === i; }).join(',');
      if (cleaned === course.teacher) return course;
      return {
        name: course.name, teacher: cleaned, location: course.location, day: course.day,
        start: course.start, end: course.end, weeks: course.weeks, weekText: course.weekText
      };
    });
  }

  /** 「数字科技大楼205/【数字科技大楼】」只留信息更全的那个 */
  function cleanLocations(courses) {
    return courses.map(function (course) {
      var parts = String(course.location || '').split(/[／/]+/).map(function (x) { return x.trim(); }).filter(Boolean);
      if (parts.length < 2) return course;
      var normalized = parts.map(function (x) { return x.replace(/[【】\[\]（）()\s\u3000]/g, ''); });
      var kept = parts.filter(function (part, index) {
        var self = normalized[index];
        return !normalized.some(function (other, otherIndex) {
          return otherIndex !== index && other.length > self.length && other.indexOf(self) >= 0;
        });
      });
      var cleaned = kept.filter(function (x, i) { return kept.indexOf(x) === i; }).join('/');
      if (cleaned === course.location) return course;
      return {
        name: course.name, teacher: course.teacher, location: cleaned, day: course.day,
        start: course.start, end: course.end, weeks: course.weeks, weekText: course.weekText
      };
    });
  }

  function dedupe(courses) {
    var seen = {};
    var out = [];
    courses.forEach(function (c) {
      if (!c || !c.name) return;
      var key = [c.name, c.day, c.start, c.end, c.weekText].join('|');
      if (seen[key]) return;
      seen[key] = 1;
      out.push(c);
    });
    return out;
  }

  function merge(courses) {
    var list = dedupe((courses || []).filter(Boolean));
    list = mergeSameName(list);
    list = cleanTeachers(list);
    list = cleanLocations(list);
    return list.sort(function (a, b) {
      return a.day - b.day || a.start - b.start || String(a.name).localeCompare(String(b.name), 'zh');
    });
  }

  // ================================================================ 网格：摊平 rowspan / colspan
  function buildGrid(table) {
    var rows = Array.prototype.slice.call(table.rows || []);
    var grid = [];
    for (var r = 0; r < rows.length; r++) {
      var tr = rows[r];
      if (!grid[r]) grid[r] = [];
      var column = 0;
      var cells = Array.prototype.slice.call(tr.cells || []);
      for (var i = 0; i < cells.length; i++) {
        var cell = cells[i];
        while (grid[r][column]) column++;
        var rowSpan = cell.rowSpan || 1;
        var colSpan = cell.colSpan || 1;
        if (rowSpan > 40) rowSpan = 1;
        if (colSpan > 40) colSpan = 1;
        for (var dr = 0; dr < rowSpan; dr++) {
          var target = r + dr;
          if (!grid[target]) grid[target] = [];
          for (var dc = 0; dc < colSpan; dc++) {
            grid[target][column + dc] = {
              cell: cell,
              anchor: dr === 0 && dc === 0,
              rowSpan: rowSpan,
              colSpan: colSpan,
              row: target,
              column: column + dc
            };
          }
        }
        column += colSpan;
      }
    }
    return grid;
  }

  function headerOf(grid) {
    var best = null;
    var limit = Math.min(3, grid.length);
    for (var r = 0; r < limit; r++) {
      var days = {};
      var dayCount = 0;
      var columns = grid[r] || [];
      for (var c = 0; c < columns.length; c++) {
        var entry = columns[c];
        if (!entry || !entry.anchor) continue;
        var text = rawText(entry.cell);
        var day = dayOf(text) || dayFromDate(text);
        if (day) { days[c] = day; dayCount++; }
      }
      if (dayCount >= 3 && (!best || dayCount > best.count)) {
        best = { row: r, days: days, count: dayCount };
      }
    }
    return best;
  }

  function parseGrid(doc) {
    var tables = doc.querySelectorAll ? doc.querySelectorAll('table') : [];
    var chosen = null;
    var chosenScore = 0;

    for (var t = 0; t < tables.length; t++) {
      var table = tables[t];
      if (!table.rows || table.rows.length < 2) continue;
      var grid = buildGrid(table);
      var head = headerOf(grid);
      if (!head) continue;
      var score = head.count * 3 + grid.length;
      if (score > chosenScore) { chosenScore = score; chosen = { grid: grid, head: head }; }
    }
    if (!chosen) return [];

    var grid = chosen.grid;
    var head = chosen.head;
    var dayColumns = Object.keys(head.days).map(Number).sort(function (a, b) { return a - b; });
    var firstDayColumn = dayColumns[0];

    // 先算每一行的节次区间：行首是时段列（上午/下午）就跳过，是节次就用它，都不是就顺着上一行 +1
    var sections = [];
    var running = 0;
    for (var r = head.row + 1; r < grid.length; r++) {
      var explicit = null;
      var columns = grid[r] || [];
      for (var c = 0; c < Math.min(2, columns.length); c++) {
        var entry = columns[c];
        if (!entry || !entry.anchor) continue;
        var text = rawText(entry.cell);
        var span = sectionSpan(text);
        if (span) { explicit = span; break; }
      }
      running = explicit ? explicit[0] : running + 1;
      if (running > MAX_SECTION) running = MAX_SECTION;
      sections[r] = { start: running, end: explicit ? explicit[1] : running };
    }

    var courses = [];
    for (var row = head.row + 1; row < grid.length; row++) {
      var rowInfo = sections[row];
      if (!rowInfo) continue;
      var rowCells = grid[row] || [];
      for (var d = 0; d < dayColumns.length; d++) {
        var column = dayColumns[d];
        var cellEntry = rowCells[column];
        if (!cellEntry || !cellEntry.anchor) continue;
        if (column < firstDayColumn) continue;

        var endRow = row + (cellEntry.rowSpan || 1) - 1;
        if (endRow >= grid.length) endRow = grid.length - 1;
        var endSection = sections[endRow] ? sections[endRow].end : rowInfo.end;

        var groups = cellGroups(cellEntry.cell);
        for (var g = 0; g < groups.length; g++) {
          var lines = groups[g].lines;
          if (!lines.length) continue;
          if (isRowHeaderCell(lines)) continue;

          var fallback = weeksOf(lines, []);
          var bracket = groups[g].section || null;
          if (!bracket) {
            for (var l = 0; l < lines.length; l++) {
              var found = bracketSection(lines[l]);
              if (found && found[0] >= 1 && found[1] <= MAX_SECTION) { bracket = found; break; }
            }
          }
          var course = buildCourse(lines, head.days[column], rowInfo.start, endSection, fallback, bracket);
          if (course) courses.push(course);
        }
      }
    }
    return courses;
  }

  /** 横表：行首是星期，格子里以「1-2节」开头 */
  function parseRowDay(doc) {
    var courses = [];
    var rows = doc.querySelectorAll ? doc.querySelectorAll('tr') : [];
    for (var r = 0; r < rows.length; r++) {
      var cells = Array.prototype.slice.call(rows[r].cells || []);
      if (cells.length < 2) continue;
      var day = dayOf(rawText(cells[0]));
      if (!day) continue;
      for (var c = 1; c < cells.length; c++) {
        cellGroups(cells[c]).forEach(function (group) {
          var lines = group.lines.slice();
          if (!lines.length) return;
          var span = group.section || sectionSpan(lines[0]);
          if (!span) return;
          if (sectionSpan(lines[0])) lines.shift();
          var course = buildCourse(lines, day, span[0], span[1], weeksOf(lines, []), span);
          if (course) courses.push(course);
        });
      }
    }
    return courses;
  }

  // ================================================================ 纯文本
  /** 一行的 token：制表符 / 两个以上空格 / 竖线都算分隔 */
  function textCells(line) {
    // 保留空单元格，否则「星期一空、星期二有课」这种行会整体左移
    return String(line || '').split(/\t|[|｜]+|\s{2,}/).map(function (x) { return x.trim(); });
  }

  /** 文本网格：某一行里出现两个以上「星期X」，就把它当表头 */
  function parseTextGrid(lines) {
    for (var h = 0; h < Math.min(4, lines.length); h++) {
      var cells = textCells(lines[h]);
      if (cells.length < 3) continue;
      var columns = {};
      var count = 0;
      for (var i = 0; i < cells.length; i++) {
        var day = dayOf(cells[i]);
        if (day) { columns[i] = day; count++; }
      }
      if (count < 3) continue;

      var courses = [];
      var running = 0;
      for (var r = h + 1; r < lines.length; r++) {
        var rowCells = textCells(lines[r]);
        if (!rowCells.some(function (x) { return x; })) continue;
        var explicit = sectionSpan(rowCells[0]) || (rowCells[1] ? sectionSpan(rowCells[1]) : null);
        running = explicit ? explicit[0] : running + 1;
        var end = explicit ? explicit[1] : running;
        // 左侧多了「时段」列时整体右移：用行宽和表头最大列号之差算偏移
        var maxKey = 0;
        Object.keys(columns).forEach(function (k) { if (Number(k) > maxKey) maxKey = Number(k); });
        var offset = Math.max(0, rowCells.length - (maxKey + 1));
        Object.keys(columns).forEach(function (key) {
          var index = Number(key) - offset;
          if (index < 0 || index >= rowCells.length) return;
          var content = rowCells[index];
          if (!content || isRowHeaderCell([content])) return;
          var linesOfCell = content.split(/[；;]|、|，|,/).map(function (x) { return x.trim(); }).filter(Boolean);
          var flat = [];
          linesOfCell.forEach(function (piece) {
            splitTokens(piece).forEach(function (token) { flat.push(token); });
          });
          var course = buildCourse(flat.length ? flat : [content], columns[key], running, end, weeksOf(flat, []), bracketSection(content));
          if (course) courses.push(course);
        });
      }
      if (courses.length) return courses;
    }
    return [];
  }

  /** 逐行序列：遇到「星期X」「第N节」就改上下文，其余行归到当前课 */
  function parseSequence(lines) {
    var courses = [];
    var day = 0;
    var span = null;
    var buffer = null;

    function flush() {
      if (!buffer || !buffer.lines.length) { buffer = null; return; }
      var course = buildCourse(buffer.lines, buffer.day, buffer.start, buffer.end, weeksOf(buffer.lines, []), null);
      if (course) courses.push(course);
      buffer = null;
    }

    lines.forEach(function (line) {
      var text = String(line || '').trim();
      if (!text) { flush(); return; }

      var foundDay = dayOf(text);
      if (foundDay && text.length <= 8) { flush(); day = foundDay; return; }

      var foundSpan = sectionSpan(text);
      if (foundSpan && text.length <= 8) { flush(); span = foundSpan; return; }

      if (!day || !span) return;
      if (HEADER_WORDS.test(text) || LABELS.indexOf(text) >= 0) return;

      if (!buffer) {
        if (!plausibleName(text)) return;
        buffer = { lines: [text], day: day, start: span[0], end: span[1] };
        return;
      }
      // 已经像一门完整的课（有课名 + 周次）时，新的课名要另起一条
      var hasWeek = buffer.lines.some(function (l) { return weeksOfText(l).weeks.length; });
      if (hasWeek && plausibleName(text) && !isLocationLike(text) && !isTeacherLike(text) && !weeksOfText(text).weeks.length) {
        flush();
        buffer = { lines: [text], day: day, start: span[0], end: span[1] };
        return;
      }
      if (buffer.lines.length < 6) buffer.lines.push(text);
    });
    flush();
    return courses;
  }

  /** 单行内联：每行自己带着星期、节次、周次 */
  function parseInline(lines) {
    var courses = [];
    lines.forEach(function (line) {
      var text = String(line || '').trim();
      if (text.length < 6) return;
      var day = dayOf(text);
      var span = sectionsInLine(text);
      if (!day || !span) return;
      var cleaned = text
        .replace(/星期[一二三四五六日天]|周[一二三四五六日天]/g, ' ')
        .replace(/第?\s*(?:[0-9]{1,2}|[一二三四五六七八九十]{1,4})\s*[-~—－到至]\s*(?:[0-9]{1,2}|[一二三四五六七八九十]{1,4})\s*节/g, ' ')
        .replace(/\[\s*[0-9]{1,2}\s*[-~—－]\s*[0-9]{1,2}\s*\]/g, ' ')
        .replace(/第\s*(?:[0-9]{1,2}|[一二三四五六七八九十]{1,4})\s*节/g, ' ')
        .replace(/\s+/g, ' ')
        .trim();
      var tokens = splitTokens(cleaned);
      if (!tokens.length) return;
      var course = buildCourse(tokens, day, span[0], span[1], weeksOf(tokens, []), null);
      if (course) courses.push(course);
    });
    return courses;
  }

  /** 从一整行里抠节次：只认显式写法，避免把「1-16周」当节次 */
  function sectionsInLine(text) {
    var s = String(text == null ? '' : text).replace(/\s+/g, '');
    var seg = '(?:[0-9]{1,2}|[一二三四五六七八九十]{1,4})';
    var m = s.match(new RegExp('第?(' + seg + ')[-~—－到至](' + seg + ')节'));
    if (m) return toSpan(m[1], m[2]);
    m = s.match(new RegExp('\\[\\s*(' + seg + ')\\s*[-~—－]\\s*(' + seg + ')\\s*\\]'));
    if (m) return toSpan(m[1], m[2]);
    m = s.match(new RegExp('第(' + seg + ')节'));
    if (m) {
      var one = toNum(m[1]);
      if (one) return [one, one];
    }
    return null;
  }

  function toNum(part) {
    var seg = String(part == null ? '' : part).trim();
    if (!seg) return 0;
    if (/^[0-9]+$/.test(seg)) {
      var n = Number(seg);
      return (n >= 1 && n <= MAX_SECTION) ? n : 0;
    }
    var arr = chineseNumbers(seg);
    return arr.length ? arr[0] : 0;
  }

  function toSpan(a, b) {
    var x = toNum(a);
    var y = toNum(b);
    if (!x || !y) return null;
    return [Math.min(x, y), Math.max(x, y)];
  }

  function scoreOf(courses) {
    var detail = 0;
    courses.forEach(function (c) {
      detail += 1;
      if (c.teacher) detail += 1;
      if (c.location) detail += 1;
      if (c.weeks && c.weeks.length) detail += 1;
    });
    return courses.length * 100 + detail;
  }

  /**
   * 没有任何「星期 / 节次」线索时，退回「一门课一行」的草稿：
   * 只把课名、教师、地点、周次抠出来，星期和节次留空交给用户在预览里补。
   * 这样粘贴纯文本不会再 100% 失败。
   */
  function draftFromLines(lines) {
    var out = [];
    var seen = {};
    lines.forEach(function (line) {
      var text = String(line || '').trim();
      if (text.length < 2 || text.length > 200) return;
      if (HEADER_WORDS.test(text) || LABELS.indexOf(text) >= 0) return;
      if (!/[\u4e00-\u9fa5]/.test(text)) return;

      var tokens = splitTokens(text.replace(/[\t|｜]+/g, ' '));
      var course = buildCourse(tokens, 0, 0, 0, weeksOf(tokens, []), null);
      if (!course) return;
      course.day = 0;
      course.start = 0;
      course.end = 0;

      var key = course.name + '|' + (course.weekText || '') + '|' + (course.location || '');
      if (seen[key]) return;
      seen[key] = 1;
      out.push(course);
    });
    return out;
  }

  function parseText(text) {
    var raw = String(text || '').replace(/\r\n?/g, '\n').replace(/\u00a0/g, ' ').replace(/：/g, ':').replace(/，/g, ',');
    if (raw.trim().length < 4) return { courses: [], reason: 'empty' };

    var lines = raw.split('\n').map(function (x) { return x.trim(); }).filter(Boolean);
    var candidates = [parseTextGrid(lines), parseSequence(lines), parseInline(lines)];
    var best = candidates[0];
    candidates.forEach(function (list) {
      if (scoreOf(list) > scoreOf(best)) best = list;
    });

    if (best.length) return { courses: merge(best), reason: 'ok' };

    var hasDay = lines.some(function (line) { return dayOf(line) > 0; });
    if (!hasDay) {
      var drafts = draftFromLines(lines);
      if (drafts.length) return { courses: drafts, reason: 'need-day' };
      return { courses: [], reason: 'no-day' };
    }
    return { courses: [], reason: 'no-structure' };
  }

  // ================================================================ 对外入口
  function parseHtml(html) {
    var doc;
    try {
      doc = new DOMParser().parseFromString(String(html || ''), 'text/html');
    } catch (e) {
      return { courses: [], reason: 'bad-html' };
    }
    if (!doc || !doc.body) return { courses: [], reason: 'bad-html' };

    var courses = parseGrid(doc);
    if (!courses.length) courses = parseRowDay(doc);
    courses = merge(courses);

    if (!courses.length) return { courses: [], reason: 'no-courses' };
    return { courses: courses, reason: 'ok' };
  }

  root.KSParser = {
    version: '1.4.3',
    parseHtml: parseHtml,
    parseText: parseText,
    parseGrid: function (doc) { return merge(parseGrid(doc)); },
    gridOf: buildGrid,
    dayOf: dayOf,
    dayFromDate: dayFromDate,
    sectionSpan: sectionSpan,
    weeksOfText: weeksOfText,
    buildCourse: buildCourse,
    cellGroups: cellGroups,
    draftFromLines: draftFromLines,
    merge: merge,
    compressWeeks: compressWeeks
  };
})(typeof window !== 'undefined' ? window : globalThis);
