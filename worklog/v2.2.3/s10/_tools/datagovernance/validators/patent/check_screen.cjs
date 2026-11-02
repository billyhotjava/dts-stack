// Exercise the branch's actual import/save functions; no validation implementation is copied.
const fs = require("node:fs");
const path = require("node:path");
const cp = require("node:child_process");
const assert = require("node:assert/strict");
const repo = cp.execFileSync("git", ["rev-parse", "--show-toplevel"], {cwd: __dirname, encoding: "utf8"}).trim();
const ts = require(path.join(repo, "source/dts-platform-webapp/node_modules/typescript"));
require.extensions[".ts"] = (module, filename) => module._compile(ts.transpileModule(fs.readFileSync(filename, "utf8"), {
    compilerOptions: {module: ts.ModuleKind.CommonJS, target: ts.ScriptTarget.ES2020}
}).outputText, filename);
const validator = path.join(repo, "source/dts-platform-webapp/src/analytics/pages/screens/screenSpec.ts");
const api = require(validator);
const filename = process.argv[2] || path.join(repo, "worklog/v2.2.3/s10/datagovernance/05-applications/patent/current/s10-patent-overview.json");
const input = JSON.parse(fs.readFileSync(filename, "utf8"));
const normalized = api.normalizeScreenConfig(input);
const saved = JSON.parse(JSON.stringify(api.buildScreenPayload(normalized.config)));
const result = api.validateScreenPayload(saved);
assert.deepEqual(result.errors, []);
const resaved = JSON.parse(JSON.stringify(api.buildScreenPayload(api.normalizeScreenConfig(saved).config)));
assert.deepEqual(resaved, saved, "import/save round trip changes the second payload");
assert.deepEqual(saved.components.map(c => c.id), input.components.map(c => c.id));
for (let i = 0; i < input.components.length; i++) {
    assert.deepEqual(saved.components[i].config, input.components[i].config, input.components[i].id + " config lost on import");
    assert.deepEqual(saved.components[i].dataSource?.sqlConfig, input.components[i].dataSource?.sqlConfig,
                     input.components[i].id + " query lost on import");
}
console.log(JSON.stringify({status:"PASS", inputSchema:input.schemaVersion, savedSchema:saved.schemaVersion,
    components:saved.components.length, queries:saved.components.filter(c => c.dataSource).length,
    warnings:[...normalized.warnings, ...result.warnings], roundTripStable:true}, null, 2));
