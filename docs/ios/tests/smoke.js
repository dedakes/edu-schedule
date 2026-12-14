/* 页面级冒烟：用 jsdom 把 index.html 的脚本按真实顺序跑一遍，确认没有脚本错误、解析层可用 */
const path = require('path');
const { JSDOM, VirtualConsole } = require('jsdom');

const errors = [];
const vc = new VirtualConsole();
vc.on('jsdomError', (e) => errors.push('jsdomError: ' + e.message));
vc.on('error', (...args) => errors.push('console.error: ' + args.join(' ')));

JSDOM.fromFile(path.join(__dirname, '..', 'index.html'), {
  runScripts: 'dangerously',
  resources: 'usable',
  url: 'http://localhost:8091/index.html',
  pretendToBeVisual: true,
  virtualConsole: vc
}).then((dom) => {
  setTimeout(() => {
    const w = dom.window;
    const report = {
      KSCore: !!w.KSCore,
      KSParser: !!w.KSParser,
      parserVersion: w.KSParser && w.KSParser.version,
      KSCapture: !!w.KSCapture,
      captureParserVersion: w.KSCapture && w.KSCapture.parserVersion,
      KSApp: !!w.KSApp,
      KSAppSync: !!w.KSAppSync
    };
    console.log(JSON.stringify(report, null, 1));

    const html = '<table><tr><th>节次</th><th>星期一</th><th>星期二</th><th>星期三</th></tr>' +
      '<tr><td>第一二节</td><td><div>数据结构</div><div>赵六</div><div>1-16周</div><div>A101</div></td><td></td><td></td></tr></table>';
    const r = w.KSCapture.parseHtml(html);
    console.log('parseHtml →', JSON.stringify(r.courses.map(c => [c.name, c.teacher, c.day, c.start, c.end, c.weekText])));

    const t = w.KSCapture.parseText('高等数学 张三 1-16周 教1-101\n大学英语 李四 2-15周 教2-201');
    console.log('parseText →', t.reason, JSON.stringify(t.courses.map(c => [c.name, c.day, c.start])));

    if (errors.length) {
      console.log('\n脚本错误：');
      errors.slice(0, 8).forEach(e => console.log('  - ' + e));
    } else {
      console.log('\n无脚本错误');
    }
    process.exit(0);
  }, 1200);
}).catch((e) => {
  console.error('加载失败：', e.message);
  process.exit(1);
});