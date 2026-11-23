import assert from "node:assert/strict";
import test from "node:test";
import JSZip from "jszip";
import {
	SCREEN_PACKAGE_MANIFEST_FILE,
	SCREEN_PACKAGE_SCREEN_FILE,
	buildScreenPackageZip,
	parseScreenImportFile,
} from "./screenPackage";
import { buildScreenPayload, normalizeScreenConfig, validateScreenPayload } from "../screenSpec";

function asImportFile(name: string, blob: Blob): File {
	return Object.assign(blob, {
		name,
		lastModified: 0,
		webkitRelativePath: "",
	}) as File;
}

test("buildScreenPackageZip exports screen json, manifest, and internal image resources", async () => {
	const screenSpec = {
		name: "项目大屏",
		backgroundImage: "/api/infra/screen-images/bg.png",
		components: [
			{ id: "image-1", type: "image", config: { imageUrl: "/api/infra/screen-images/logo.jpg" } },
			{ id: "external", type: "image", config: { imageUrl: "https://example.com/keep.png" } },
		],
	};
	const fetched: string[] = [];

	const result = await buildScreenPackageZip({
		screenName: "项目大屏",
		screenSpec,
		fetchResource: async (url) => {
			fetched.push(url);
			return new Blob([`resource:${url}`], { type: url.endsWith(".jpg") ? "image/jpeg" : "image/png" });
		},
	});

	assert.equal(result.resourceCount, 2);
	assert.deepEqual(fetched, ["/api/infra/screen-images/bg.png", "/api/infra/screen-images/logo.jpg"]);

	const zip = await JSZip.loadAsync(await result.blob.arrayBuffer());
	assert.ok(zip.file(SCREEN_PACKAGE_SCREEN_FILE));
	assert.ok(zip.file(SCREEN_PACKAGE_MANIFEST_FILE));
	assert.ok(zip.file("resources/images/bg.png"));
	assert.ok(zip.file("resources/images/logo.jpg"));

	const manifest = JSON.parse((await zip.file(SCREEN_PACKAGE_MANIFEST_FILE)?.async("string")) ?? "{}") as {
		schema?: string;
		resources?: Array<{ originalUrl: string; path: string; contentType?: string }>;
	};
	assert.equal(manifest.schema, "dts.screen.package");
	assert.deepEqual(
		manifest.resources?.map((item) => item.originalUrl),
		["/api/infra/screen-images/bg.png", "/api/infra/screen-images/logo.jpg"],
	);

	const screenPayload = JSON.parse((await zip.file(SCREEN_PACKAGE_SCREEN_FILE)?.async("string")) ?? "{}") as {
		screenSpec?: typeof screenSpec;
		packagedResources?: number;
	};
	assert.equal(screenPayload.packagedResources, 2);
	assert.equal(screenPayload.screenSpec?.backgroundImage, "/api/infra/screen-images/bg.png");
});

test("parseScreenImportFile keeps legacy json import compatible", async () => {
	const file = asImportFile(
		"legacy.json",
		new Blob(
			[
				JSON.stringify({
					schema: "dts.screen.spec",
					resourcesInlined: true,
					screenSpec: { name: "旧包", backgroundImage: "data:image/png;base64,AAA=" },
				}),
			],
			{ type: "application/json" },
		),
	);

	const result = await parseScreenImportFile(file);

	assert.equal(result.kind, "json");
	assert.equal(result.resourcesInlined, true);
	assert.equal(result.restoredResourceCount, 0);
	assert.equal(result.source.backgroundImage, "data:image/png;base64,AAA=");
});

test("parseScreenImportFile restores zip resources by uploading images and replacing urls", async () => {
	const zip = new JSZip();
	zip.file(
		SCREEN_PACKAGE_SCREEN_FILE,
		JSON.stringify({
			schema: "dts.screen.spec",
			screenSpec: {
				name: "迁移包",
				backgroundImage: "/api/infra/screen-images/bg.png",
				components: [{ id: "img", type: "image", config: { imageUrl: "/api/infra/screen-images/logo.jpg" } }],
			},
		}),
	);
	zip.file(
		SCREEN_PACKAGE_MANIFEST_FILE,
		JSON.stringify({
			schema: "dts.screen.package",
			version: 1,
			resources: [
				{
					kind: "image",
					originalUrl: "/api/infra/screen-images/bg.png",
					path: "resources/images/bg.png",
					contentType: "image/png",
				},
				{
					kind: "image",
					originalUrl: "/api/infra/screen-images/logo.jpg",
					path: "resources/images/logo.jpg",
					contentType: "image/jpeg",
				},
			],
		}),
	);
	zip.file("resources/images/bg.png", "bg-binary");
	zip.file("resources/images/logo.jpg", "logo-binary");
	const file = asImportFile("screen.zip", await zip.generateAsync({ type: "blob", mimeType: "application/zip" }));
	const uploads: Array<{ fileName: string; contentType: string }> = [];

	const result = await parseScreenImportFile(file, {
		uploadImage: async (blob, fileName, contentType) => {
			uploads.push({ fileName, contentType });
			assert.ok(blob.size > 0);
			return `/api/infra/screen-images/restored-${fileName}`;
		},
	});

	assert.equal(result.kind, "zip");
	assert.equal(result.restoredResourceCount, 2);
	assert.deepEqual(uploads, [
		{ fileName: "bg.png", contentType: "image/png" },
		{ fileName: "logo.jpg", contentType: "image/jpeg" },
	]);
	assert.equal(result.source.backgroundImage, "/api/infra/screen-images/restored-bg.png");
	assert.equal(
		((result.source.components as Array<{ config: { imageUrl: string } }>)[0]).config.imageUrl,
		"/api/infra/screen-images/restored-logo.jpg",
	);
});

test("parseScreenImportFile turns a single-page html file into a full-canvas iframe screen", async () => {
	const html = "<!DOCTYPE html><html><body><script>window.x=1</script>项目驾驶舱</body></html>";
	const file = asImportFile("pm-home.html", new Blob([html], { type: "text/html" }));

	const result = await parseScreenImportFile(file);

	assert.equal(result.kind, "html");
	assert.equal(result.source.name, "pm-home");
	assert.equal(result.source.width, 1920);
	assert.equal(result.source.height, 1080);
	const components = result.source.components as Array<Record<string, unknown>>;
	assert.equal(components.length, 1);
	assert.equal(components[0].type, "iframe");
	assert.deepEqual(
		[components[0].x, components[0].y, components[0].width, components[0].height],
		[0, 0, 1920, 1080],
	);
	assert.deepEqual(components[0].config, { html });
});

test("html import survives normalize, payload build, and validation unchanged", async () => {
	const html = "<html><body><div id='app'></div><script>document.title='t'</script></body></html>";
	const result = await parseScreenImportFile(asImportFile("board.htm", new Blob([html])));

	const normalized = normalizeScreenConfig({ ...result.source, classification: "INTERNAL" }, { id: "" });
	const payload = buildScreenPayload(normalized.config);
	const validation = validateScreenPayload(payload);

	assert.deepEqual(validation.errors, []);
	assert.equal(payload.classification, "INTERNAL");
	assert.equal((payload.components[0].config as { html?: string }).html, html);
});

test("parseScreenImportFile rejects an empty html file", async () => {
	await assert.rejects(parseScreenImportFile(asImportFile("empty.html", new Blob(["  \n"]))), /empty/);
});
