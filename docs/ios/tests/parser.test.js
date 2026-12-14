/*
 * 课表解析回归测试（对齐安卓 2.1.x 的解析规则）
 *
 *   node tests/parser.test.js
 *
 * 需要 jsdom（只在测试里用，不进网页）：
 *   npm i jsdom --no-save
 */
'use strict';

const fs = require('fs');
const path = require('path');
const { JSDOM } = require('jsdom');

const dom = new JSDOM('<!doctype html><html><body></body></html>');
global.window = dom.window;
global.document = dom.window.document;
global.DOMParser = dom.window.DOMParser;

function loadScript(file) {
  const code = fs.readFileSync(path.join(__dirname, '..', 'js', file), 'utf8');
  // 这两个脚本是 UMD：Node 里 module 存在就会走 CommonJS 分支、不挂到 window，
  // 所以显式把 module / exports 传成 undefined，强制走浏览器分支
  const run = new Function('window', 'document', 'DOMParser', 'module', 'exports', code);
  // core.js 用 `this` 兜底当 root，必须把 this 绑到 window 上
  run.call(dom.window, dom.window, dom.window.document, dom.window.DOMParser, undefined, undefined);
  // core.js 认的是 globalThis，桥接回 window 供 parser.js 使用
  if (globalThis.KSCore && !dom.window.KSCore) dom.window.KSCore = globalThis.KSCore;
}

loadScript('core.js');
loadScript('parser.js');

const K = dom.window.KSCore;
const P = dom.window.KSParser;

let passed = 0;
const failures = [];

function check(name, fn) {
  try {
    fn();
    passed++;
    console.log('  ✓ ' + name);
  } catch (err) {
    failures.push({ name, message: err.message });
    console.log('  ✗ ' + name + '  →  ' + err.message);
  }
}

function eq(actual, expected, label) {
  const a = JSON.stringify(actual);
  const b = JSON.stringify(expected);
  if (a !== b) throw new Error((label ? label + '：' : '') + '期望 ' + b + '，实际 ' + a);
}

function ok(cond, label) {
  if (!cond) throw new Error(label || '断言失败');
}

function parse(html) {
  return P.parseHtml(html);
}

function find(courses, namePart) {
  return courses.filter((c) => String(c.name).indexOf(namePart) >= 0);
}

// ---------------------------------------------------------------- 基础规则
console.log('\n基础规则');

check('「第九十节」读成 9-10 节', () => {
  eq(P.sectionSpan('第九十节'), [9, 10]);
});

check('「第一二节」读成 1-2 节', () => {
  eq(P.sectionSpan('第一二节'), [1, 2]);
});

check('「第十一十二节」读成 11-12 节', () => {
  eq(P.sectionSpan('第十一十二节'), [11, 12]);
});

check('「3,4」这种逗号写法也给起止', () => {
  eq(P.sectionSpan('3,4'), [3, 4]);
});

check('「上午」不会被当成节次', () => {
  eq(P.sectionSpan('上午'), null);
});

check('「星期一」不会被当成节次', () => {
  eq(P.sectionSpan('星期一'), null);
});

check('教2-303 不会被读成周次', () => {
  eq(P.weeksOfText('教2-303').weeks.length, 0);
});

check('「1-5,7-18周」整段保留', () => {
  eq(P.weeksOfText('1-5,7-18周').weeks, [1, 2, 3, 4, 5, 7, 8, 9, 10, 11, 12, 13, 14, 15, 16, 17, 18]);
});

check('「3-10|双周」折成双周', () => {
  eq(P.weeksOfText('3-10|双周').weeks, [4, 6, 8, 10]);
});

check('「1-16周[01-02节]」不会把节次当周次', () => {
  eq(P.weeksOfText('1-16周[01-02节]').weeks.length, 16);
});

check('A101 认成地点', () => {
  ok(P.buildCourse(['数据结构', 'A101'], 1, 1, 2, { weeks: [] }, null).location === 'A101');
});

check('教师职称会被剥掉', () => {
  const c = P.buildCourse(['数据结构', '赵六副教授', '1-8周', 'A101'], 1, 1, 2, { weeks: [] }, null);
  eq(c.teacher, '赵六');
});

check('「课程名称：X」这种标签行能归字段', () => {
  const c = P.buildCourse(['课程名称：数据结构', '教师：赵六', '周次：1-8周', '地点：A101'], 1, 1, 2, { weeks: [] }, null);
  eq([c.name, c.teacher, c.location, c.weeks.length], ['数据结构', '赵六', 'A101', 8]);
});

check('课名写两遍时不会把课名当教师', () => {
  const c = P.buildCourse(['数据结构', '数据结构', '1-8周', 'A101'], 1, 1, 2, { weeks: [] }, null);
  eq(c.teacher, '');
});

// ---------------------------------------------------------------- 竖表 HTML
console.log('\n竖表 HTML');

const vertical = `
<table>
  <tr><th>节次</th><th>星期一</th><th>星期二</th><th>星期三</th><th>星期四</th><th>星期五</th></tr>
  <tr>
    <td>第一二节</td>
    <td><div>高等数学</div><div>张三</div><div>1-16周</div><div>教1-101</div></td>
    <td><div>大学英语</div><div>李四</div><div>2-15周(双)</div><div>教2-201</div></td>
    <td></td><td></td><td></td>
  </tr>
  <tr>
    <td>第三四节</td>
    <td></td>
    <td><div>线性代数</div><div>王五</div><div>1-16周</div><div>教3-301</div></td>
    <td></td><td></td><td></td>
  </tr>
</table>`;

check('竖表认出 3 门课', () => {
  const r = parse(vertical);
  eq(r.courses.length, 3);
});

check('高等数学：周一 1-2 节、16 周、教1-101', () => {
  const c = find(parse(vertical).courses, '高等数学')[0];
  eq([c.day, c.start, c.end, c.weeks.length, c.location, c.teacher], [1, 1, 2, 16, '教1-101', '张三']);
});

check('中文节次「第三四节」落到 3-4 节', () => {
  const c = find(parse(vertical).courses, '线性代数')[0];
  eq([c.day, c.start, c.end], [2, 3, 4]);
});

check('双周课只留偶数周', () => {
  const c = find(parse(vertical).courses, '大学英语')[0];
  ok(c.weeks.every((w) => w % 2 === 0), '周次应全为偶数：' + c.weeks.join(','));
});

// rowspan：一格跨两行 → 整块覆盖 1-4 节
const withRowSpan = `
<table>
  <tr><th>节次</th><th>星期一</th><th>星期二</th><th>星期三</th></tr>
  <tr>
    <td>第一二节</td>
    <td rowspan="2"><div>大学物理实验</div><div>陈七</div><div>1-8周</div><div>实验楼B203</div></td>
    <td></td><td></td>
  </tr>
  <tr>
    <td>第三四节</td>
    <td><div>体育</div><div>刘八</div><div>1-16周</div><div>体育馆</div></td>
    <td></td>
  </tr>
</table>`;

check('rowspan 跨行时课块覆盖 1-4 节', () => {
  const c = find(parse(withRowSpan).courses, '大学物理实验')[0];
  eq([c.day, c.start, c.end], [1, 1, 4]);
});

check('rowspan 之后的行不会整体错位（体育仍在周二）', () => {
  const c = find(parse(withRowSpan).courses, '体育')[0];
  eq([c.day, c.start, c.end], [2, 3, 4]);
});

// ---------------------------------------------------------------- 一格压成一行
console.log('\n一格多门课');

const anchored = `
<table>
  <tr><th>节次</th><th>星期一</th><th>星期二</th><th>星期三</th></tr>
  <tr>
    <td>第一二节</td>
    <td><div>高等数学 张三 1-16[1-2] 教1-101 大学英语 李四 2-15[3-4] 教2-201</div></td>
    <td></td><td></td>
  </tr>
</table>`;

check('整格压成一行时按「周次[节次]」锚点切成两门', () => {
  const r = parse(anchored);
  eq(r.courses.length, 2);
});

check('锚点切开后课名 / 教师 / 地点各归各位', () => {
  const list = parse(anchored).courses;
  const math = find(list, '高等数学')[0];
  const english = find(list, '大学英语')[0];
  eq([math.name, math.teacher, math.location], ['高等数学', '张三', '教1-101']);
  eq([english.name, english.teacher, english.location], ['大学英语', '李四', '教2-201']);
});

check('锚点里的节次会覆盖格子位置', () => {
  const list = parse(anchored).courses;
  eq([find(list, '高等数学')[0].start, find(list, '大学英语')[0].start], [1, 3]);
});

// ---------------------------------------------------------------- 日期列表头
console.log('\n日期列表头');

const dateHeader = `
<table>
  <tr><th>节次</th><th>12-09</th><th>12-10</th><th>12-11</th><th>12-12</th></tr>
  <tr>
    <td>1-2节</td>
    <td><div>操作系统</div><div>1-16周</div><div>A101</div></td>
    <td></td><td></td><td></td>
  </tr>
</table>`;

check('日期表头能反推星期', () => {
  const courses = parse(dateHeader).courses;
  ok(courses.length === 1, '应认出 1 门课，实际 ' + courses.length);
  const expected = new Date(new Date().getFullYear(), 11, 9).getDay() || 7;
  eq(courses[0].day, expected);
});

// ---------------------------------------------------------------- 纯文本
console.log('\n纯文本');

check('纯文本网格：表头一行多个星期 + 每行节次', () => {
  const text = [
    '节次\t星期一\t星期二\t星期三\t星期四\t星期五',
    '第1-2节\t高等数学 张三 1-16周 教1-101\t\t\t\t',
    '第3-4节\t\t大学英语 李四 2-15周 教2-201\t\t\t'
  ].join('\n');
  const r = P.parseText(text);
  eq(r.courses.length, 2);
  eq([find(r.courses, '高等数学')[0].day, find(r.courses, '高等数学')[0].start], [1, 1]);
  eq([find(r.courses, '大学英语')[0].day, find(r.courses, '大学英语')[0].start], [2, 3]);
});

check('纯文本逐行（星期 + 节次各占一行）', () => {
  const text = [
    '星期一',
    '第1-2节',
    '高等数学',
    '张三',
    '1-16周',
    '教1-101',
    '星期二',
    '第3-4节',
    '大学英语',
    '李四',
    '2-15周',
    '教2-201'
  ].join('\n');
  const r = P.parseText(text);
  eq(r.courses.length, 2);
  eq([find(r.courses, '高等数学')[0].day, find(r.courses, '高等数学')[0].start], [1, 1]);
  eq([find(r.courses, '大学英语')[0].day, find(r.courses, '大学英语')[0].start], [2, 3]);
});

check('没有星期节次时退回草稿，不再 100% 失败', () => {
  const text = '高等数学 张三 1-16周 教1-101\n大学英语 李四 2-15周 教2-201';
  const r = P.parseText(text);
  eq(r.reason, 'need-day');
  eq(r.courses.length, 2);
  ok(r.courses.every((c) => c.day === 0 && c.start === 0), '草稿的星期/节次应为空');
  ok(find(r.courses, '高等数学')[0].teacher === '张三', '教师应识别');
});

check('空文本给出 empty', () => {
  eq(P.parseText('   ').reason, 'empty');
});

// ---------------------------------------------------------------- 合并
console.log('\n合并规则');

check('同一天首尾相接的同名课缝成一块', () => {
  const list = P.merge([
    { name: '高等数学', teacher: '张三', location: '教1-101', day: 1, start: 1, end: 2, weeks: [1, 2, 3], weekText: '1-3周' },
    { name: '高等数学', teacher: '张三', location: '教1-101', day: 1, start: 3, end: 4, weeks: [1, 3], weekText: '1,3周' }
  ]);
  eq(list.length, 1);
  eq([list[0].start, list[0].end, list[0].weeks], [1, 4, [1, 2, 3]]);
});

check('中间隔了空节的同名课不合并', () => {
  const list = P.merge([
    { name: '高等数学', teacher: '', location: '', day: 1, start: 1, end: 2, weeks: [1, 2], weekText: '1-2周' },
    { name: '高等数学', teacher: '', location: '', day: 1, start: 5, end: 6, weeks: [1, 2], weekText: '1-2周' }
  ]);
  eq(list.length, 2);
});

check('周次完全不相交时不硬缝', () => {
  const list = P.merge([
    { name: '讲座', teacher: '', location: '', day: 3, start: 1, end: 2, weeks: [13], weekText: '13周' },
    { name: '讲座', teacher: '', location: '', day: 3, start: 3, end: 4, weeks: [15], weekText: '15周' }
  ]);
  eq(list.length, 2);
});

check('教师栏里混进的课名会被清掉', () => {
  const list = P.merge([
    { name: '数据结构', teacher: '数据结构/杨远林', location: '', day: 1, start: 1, end: 2, weeks: [1], weekText: '1周' }
  ]);
  eq(list[0].teacher, '杨远林');
});

console.log('\n地点与压行');

check('体育馆这种不带门牌的地点也能认出来', () => {
  const list = parse('<table>'
    + '<tr><th>节次</th><th>周一</th><th>周二</th><th>周三</th></tr>'
    + '<tr><td>第三四节</td><td><div>体育</div><div>刘八</div><div>1-16周</div><div>体育馆</div></td><td></td><td></td></tr>'
    + '</table>').courses;
  eq(list[0].location, '体育馆');
});

check('一格被压成一行时按周次节次锚点拆开', () => {
  const list = parse('<table>'
    + '<tr><th>节次</th><th>周一</th><th>周二</th><th>周三</th></tr>'
    + '<tr><td>第一二节</td><td><div>高等数学 张三 1-16[1-2] 教1-101 大学物理 李四 1-16[1-2] 教2-201</div></td><td></td><td></td></tr>'
    + '</table>').courses;
  ok(list.length >= 2, '只认出 ' + list.length + ' 门');
});
console.log('');
if (failures.length) {
  console.log(failures.length + ' 项失败，' + passed + ' 项通过');
  failures.forEach((f) => console.log('  - ' + f.name + '：' + f.message));
  process.exit(1);
}
console.log(passed + ' 项通过，全部通过');