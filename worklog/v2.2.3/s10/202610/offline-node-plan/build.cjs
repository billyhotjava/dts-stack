const fs = require('node:fs');
const path = require('node:path');
const crypto = require('node:crypto');
const childProcess = require('node:child_process');

const args = process.argv.slice(2);
const preview = args[0] === '--preview';
const destination = args[preview ? 1 : 0];
if (!destination || args.length !== (preview ? 2 : 1)) {
  throw new Error('用法：node build.cjs [--preview] /绝对路径/项目节点计划转换.html');
}
const output = path.resolve(destination);
const git = (...command) => childProcess.execFileSync('git', command, { cwd: __dirname, encoding: 'utf8' }).trim();
const sourceCommit = git('rev-parse', 'HEAD');
if (!preview && (git('branch', '--show-current') !== 'v2.2.3' || git('status', '--porcelain'))) {
  throw new Error('正式打包要求 v2.2.3 分支且工作区干净；请先提交并核对源码。');
}
const read = filename => fs.readFileSync(path.join(__dirname, filename), 'utf8');
const sha256 = value => crypto.createHash('sha256').update(value).digest('hex');
const vendor = read('vendor/xlsx.full.min.js');
const vendorHash = sha256(vendor);
if (vendorHash !== 'cc015130aa8521e7f088f88898eba949ccdcbfb38df0bd129b44b7273c3a6f41') {
  throw new Error('SheetJS 0.20.3 文件校验和不匹配。');
}
const license = read('vendor/LICENSE.sheetjs');
if (sha256(license) !== '4d2a38ac35cda06a555c84074a819d413339cd3691b822cae50f8f322fe01f64') {
  throw new Error('SheetJS 许可文件校验和不匹配。');
}
const escaped = text => text.replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/>/g, '&gt;');
const inline = text => text.replace(/<\/script/gi, '<\\/script');
let html = read('index.template.html')
  .replace('@@LICENSE@@', () => escaped(license))
  .replace('@@VENDOR@@', () => inline(vendor))
  .replace('@@CONVERTER@@', () => inline(read('converter.js')))
  .replace('@@APP@@', () => inline(read('app.js')));
const scripts = [...html.matchAll(/<script>([\s\S]*?)<\/script>/g)].map(match => match[1]);
const styles = [...html.matchAll(/<style>([\s\S]*?)<\/style>/g)].map(match => match[1]);
if (scripts.length !== 3 || styles.length !== 1) throw new Error('单文件模板的内联资源数量不正确。');
const cspHash = content => "'sha256-" + crypto.createHash('sha256').update(content).digest('base64') + "'";
const csp = "default-src 'none'; base-uri 'none'; form-action 'none'; connect-src 'none'; script-src "
  + scripts.map(cspHash).join(' ') + '; style-src ' + styles.map(cspHash).join(' ');
html = html.replace('@@CSP@@', () => csp);
if (/@@[A-Z_]+@@/.test(html) || /<(?:script|link)[^>]+(?:src|href)=/i.test(html)) {
  throw new Error('模板仍有占位符或外部资源引用。');
}
fs.mkdirSync(path.dirname(output), { recursive: true });
fs.writeFileSync(output, html);
const manifest = { version: '1.0.0', mode: preview ? 'preview' : 'release', sourceCommit,
  file: path.basename(output), sha256: sha256(html), bytes: Buffer.byteLength(html),
  dependencies: [{ name: 'SheetJS CE', version: '0.20.3', sha256: vendorHash, license: 'Apache-2.0',
    source: 'https://cdn.sheetjs.com/xlsx-0.20.3/package/dist/xlsx.full.min.js' }] };
fs.writeFileSync(output + '.manifest.json', JSON.stringify(manifest, null, 2) + '\n');
console.log(JSON.stringify(manifest, null, 2));
