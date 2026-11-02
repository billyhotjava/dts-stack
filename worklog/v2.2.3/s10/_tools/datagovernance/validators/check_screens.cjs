// Use the branch's real import normalizer/validator. No application implementation is copied here.
const fs = require('fs');
const path = require('path');
const cp = require('child_process');
const Module = require('module');
const assert = require('assert/strict');
const repoRoot = cp.execFileSync('git', ['-C', __dirname, 'rev-parse', '--show-toplevel'], {encoding:'utf8'}).trim();
const root = path.join(repoRoot, 'worklog/v2.2.3/s10/datagovernance');
const repo = cp.execFileSync('git', ['-C', root, 'rev-parse', '--show-toplevel'], {encoding:'utf8'}).trim();
const typescript = require(process.env.TYPESCRIPT_PATH || path.join(repo, 'source/dts-platform-webapp/node_modules/typescript'));
require.extensions['.ts'] = (loaded, file) => loaded._compile(typescript.transpileModule(fs.readFileSync(file, 'utf8'), {compilerOptions:{module:typescript.ModuleKind.CommonJS, target:typescript.ScriptTarget.ES2020}}).outputText, file);
const filename = path.join(repo, 'source/dts-platform-webapp/src/analytics/pages/screens/screenSpec.ts');
const m = new Module(filename);
m.filename = filename;
m.paths = Module._nodeModulePaths(path.dirname(filename));
m._compile(typescript.transpileModule(fs.readFileSync(filename, 'utf8'), {compilerOptions:{module:typescript.ModuleKind.CommonJS, target:typescript.ScriptTarget.ES2020}}).outputText, filename);
const api = m.exports;
// Import → save → import again must write the same payload. The saved payload may differ from the file only in these
// places (sprint108 it/roundtrip-allowed-diff.md); anything else is content the import loses or rewrites.
const ALLOWED_DIFF = new Set([
  'removed $.id',                                  // the file id is not saved; F1 keeps it as the import source key
  'changed $.schemaVersion',                       // written as this frontend's SCREEN_SCHEMA_VERSION
  'added $.pages',                                 // single-page screens save an empty page list
  'added $.components[].dataSource.sourceType',    // copied from dataSource.type
  'added $.components[].config.smooth',            // line-chart default
  'added $.components[].config.startVariableKey',  // filter-date-range default dateFrom
  'added $.components[].config.endVariableKey',    // filter-date-range default dateTo
]);
function diffPaths(a, b, at, out) {
  if (a === b) return;
  const kind = v => Array.isArray(v) ? 'array' : v === null ? 'null' : typeof v;
  if (kind(a) !== kind(b)) return out.push((a === undefined ? 'added ' : b === undefined ? 'removed ' : 'changed ') + at);
  if (kind(a) === 'array') { for (let i = 0; i < Math.max(a.length, b.length); i++) diffPaths(a[i], b[i], at + '[]', out); return; }
  if (kind(a) === 'object') { for (const k of new Set([...Object.keys(a), ...Object.keys(b)])) diffPaths(a[k], b[k], at + '.' + k, out); return; }
  out.push('changed ' + at);
}
const index = JSON.parse(fs.readFileSync(path.join(root, '06-delivery/content-index.json')));
// Screens copied from 06patch (sync_screens_from_06patch.py) keep that branch's schema version.
const syncedPath = path.join(root, '06-delivery/provenance/screens-from-06patch.json');
const synced = fs.existsSync(syncedPath) ? JSON.parse(fs.readFileSync(syncedPath)).files : {};
let results=[];
for(const domain of Object.values(index.domains)) for(const item of domain.screens){
  const input=JSON.parse(fs.readFileSync(path.join(root,item.path)));
  const {config,warnings}=api.normalizeScreenConfig(input);
  const saved=JSON.parse(JSON.stringify(api.buildScreenPayload(config)));
  const after=api.validateScreenPayload(saved);
  const resaved=JSON.parse(JSON.stringify(api.buildScreenPayload(api.normalizeScreenConfig(saved).config)));
  assert.deepEqual(resaved, saved, item.path+' changes when saved again');
  const diffs=[]; diffPaths(input, saved, '$', diffs);
  assert.deepEqual(diffs.filter(d=>!ALLOWED_DIFF.has(d)), [], item.path+' loses or rewrites content on save');
  assert.equal(input.schemaVersion, synced[item.path] ? synced[item.path].schemaVersion : index.screenSchemaVersion, item.path);
  assert.deepEqual(after.errors, [], item.path);
  assert.deepEqual(config.components.map(c=>c.id), input.components.map(c=>c.id));
  for(let i=0;i<input.components.length;i++) {
    const original=input.components[i].dataSource?.sqlConfig;
    if(original) assert.deepEqual(config.components[i].dataSource?.sqlConfig, original, item.path+' SQL changed');
  }
  results.push({path:item.path,components:config.components.length,errors:[],inputSchemaVersion:input.schemaVersion,normalizedSchemaVersion:config.schemaVersion,warnings:[...warnings,...after.warnings],roundTrip:{stable:true,allowedDiffs:[...new Set(diffs)].sort()}});
}
console.log(JSON.stringify({status:'PASS',schemaVersion:api.SCREEN_SCHEMA_VERSION,validator:filename,validatorSha256:require('crypto').createHash('sha256').update(fs.readFileSync(filename)).digest('hex'),screens:results},null,2));
