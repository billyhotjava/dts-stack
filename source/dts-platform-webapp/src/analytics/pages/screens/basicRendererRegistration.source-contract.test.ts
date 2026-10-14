import assert from "node:assert/strict";
import { readFile } from "node:fs/promises";
import test from "node:test";

const basicRendererPath = new URL("./renderers/BasicRenderer.tsx", import.meta.url);
const componentRendererPath = new URL("./components/ComponentRenderer.tsx", import.meta.url);
const screenSpecPath = new URL("./screenSpec.ts", import.meta.url);

test("every basic renderer type is dispatched at runtime and kept by spec normalization", async () => {
	const [basic, dispatcher, spec] = await Promise.all([
		readFile(basicRendererPath, "utf8"),
		readFile(componentRendererPath, "utf8"),
		readFile(screenSpecPath, "utf8"),
	]);
	const types = [...new Set([...basic.matchAll(/case '([a-z0-9-]+)':/g)].map((match) => match[1]))];
	const allowList = spec.slice(spec.indexOf("const COMPONENT_TYPES"), spec.indexOf("]);", spec.indexOf("const COMPONENT_TYPES")));

	assert.ok(types.includes("section-panel"));
	assert.deepEqual(types.filter((type) => !dispatcher.includes(`case '${type}':`)), []);
	assert.deepEqual(types.filter((type) => !allowList.includes(`"${type}"`)), []);
});
