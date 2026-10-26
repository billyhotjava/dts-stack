// Use the branch's real import normalizer/validator. No application implementation is copied here.
const fs = require('fs');
const path = require('path');
const cp = require('child_process');
const Module = require('module');
const assert = require('assert/strict');
const root = __dirname;
const repo = cp.execFileSync('git', ['-C', root, 'rev-parse', '--show-toplevel'], {encoding:'utf8'}).trim();
const typescript = require(process.env.TYPESCRIPT_PATH || path.join(repo, 'source/dts-platform-webapp/node_modules/typescript'));
require.extensions['.ts'] = (loaded, file) => loaded._compile(typescript.transpileModule(fs.readFileSync(file, 'utf8'), {compilerOptions:{module:typescript.ModuleKind.CommonJS, target:typescript.ScriptTarget.ES2020}}).outputText, file);
const filename = path.join(repo, 'source/dts-platform-webapp/src/analytics/pages/screens/screenSpec.ts');
const m = new Module(filename);
m.filename = filename;
m.paths = Module._nodeModulePaths(path.dirname(filename));
m._compile(typescript.transpileModule(fs.readFileSync(filename, 'utf8'), {compilerOptions:{module:typescript.ModuleKind.CommonJS, target:typescript.ScriptTarget.ES2020}}).outputText, filename);
const api = m.exports;
const index = JSON.parse(fs.readFileSync(path.join(root, 'content-index.json')));
// Screens copied from 06patch (sync_screens_from_06patch.py) keep that branch's schema version.
const syncedPath = path.join(root, 'screens-from-06patch.json');
const synced = fs.existsSync(syncedPath) ? JSON.parse(fs.readFileSync(syncedPath)).files : {};
let results=[];
for(const domain of Object.values(index.domains)) for(const item of domain.screens){
  const input=JSON.parse(fs.readFileSync(path.join(root,item.path)));
  const {config,warnings}=api.normalizeScreenConfig(input);
  const after=api.validateScreenPayload(api.buildScreenPayload(config));
  assert.equal(input.schemaVersion, synced[item.path] ? synced[item.path].schemaVersion : index.screenSchemaVersion, item.path);
  assert.deepEqual(after.errors, [], item.path);
  assert.deepEqual(config.components.map(c=>c.id), input.components.map(c=>c.id));
  for(let i=0;i<input.components.length;i++) {
    const original=input.components[i].dataSource?.sqlConfig;
    if(original) assert.deepEqual(config.components[i].dataSource?.sqlConfig, original, item.path+' SQL changed');
  }
  results.push({path:item.path,components:config.components.length,errors:[],inputSchemaVersion:input.schemaVersion,normalizedSchemaVersion:config.schemaVersion,warnings:[...warnings,...after.warnings]});
}
console.log(JSON.stringify({status:'PASS',schemaVersion:api.SCREEN_SCHEMA_VERSION,validator:filename,validatorSha256:require('crypto').createHash('sha256').update(fs.readFileSync(filename)).digest('hex'),screens:results},null,2));
