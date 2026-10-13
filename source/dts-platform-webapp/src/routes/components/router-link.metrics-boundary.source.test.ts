import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import test from "node:test";

const SOURCE = readFileSync(new URL("./router-link.tsx", import.meta.url), "utf8");

test("retired /metrics paths stay inside the platform React router", () => {
	assert.doesNotMatch(SOURCE, /startsWith\("\/metrics/);
	assert.doesNotMatch(SOURCE, /isSameOriginProxyEscape/);
	assert.match(SOURCE, /href\.startsWith\("\/dashboards"\) \|\| href\.startsWith\("\/screen"\)/);
});
