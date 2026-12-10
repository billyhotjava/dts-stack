import JSZip from "jszip";
import { describe, expect, it, vi } from "vitest";
import {
	assertScreenMediaBudget,
	embeddedScreenMediaBytes,
	encodeScreenMedia,
	isSafeScreenVideoSource,
	parseScreenGeoJson,
	SCREEN_MEDIA_FILE_LIMIT,
} from "./screenMediaAssets";
import { buildScreenPackageZip, parseScreenImportFile } from "./screenPackage";
import { buildScreenPayload, normalizeScreenConfig, validateScreenPayload } from "../screenSpec";

const geoJson = { type: "FeatureCollection", features: [{
	type: "Feature", properties: { name: "演示区域" }, geometry: {
		type: "Polygon", coordinates: [[[120, 30], [121, 30], [121, 31], [120, 30]]],
	},
}] };
const polygon = new TextEncoder().encode(JSON.stringify(geoJson));
const mp4 = Uint8Array.of(0, 0, 0, 12, 0x66, 0x74, 0x79, 0x70, 0x69, 0x73, 0x6f, 0x6d);
const screen = (video: string, mapConfig: Record<string, unknown>) => ({
	name: "离线素材大屏", width: 1920, height: 1080, classification: "INTERNAL",
	components: [
		{ id: "movie", type: "video", x: 0, y: 0, width: 200, height: 160, config: { src: video, controls: true } },
		{ id: "area", type: "map3D-chart", x: 200, y: 0, width: 320, height: 240, config: mapConfig },
	],
});

describe("offline video and GeoJSON media", () => {
	it("validates the authored binary and map geometry without accepting arbitrary data sources", () => {
		const url = encodeScreenMedia(mp4, "video", "clip.mp4");
		expect(embeddedScreenMediaBytes(url)).toEqual(mp4);
		expect(isSafeScreenVideoSource(url)).toBe(true);
		expect(isSafeScreenVideoSource("data:text/html;base64,AAAA")).toBe(false);
		expect(encodeScreenMedia(polygon, "geojson", "campus.geojson")).toMatch(/^data:application\/geo\+json;base64,/);
		expect(() => encodeScreenMedia(polygon, "video", "invalid.mp4")).toThrow("文件内容与视频格式不符");
		expect(() => encodeScreenMedia(new TextEncoder().encode('{"type":"FeatureCollection","features":[]}'), "geojson", "invalid.json"))
			.toThrow("可绘制的区域或线几何");
		const oversizedUrl = `data:video/mp4;base64,${"A".repeat(Math.ceil(SCREEN_MEDIA_FILE_LIMIT / 3) * 4 + 4)}`;
		expect(() => assertScreenMediaBudget([{ config: { src: oversizedUrl } }])).toThrow("不能超过 8 MB");
	});

	it("round-trips local assets through ZIP resources and the saved screen spec without a network call", async () => {
		const video = encodeScreenMedia(mp4, "video", "clip.mp4");
		const original = screen(video, { geoJson, mapName: "campus" });
		const fetchResource = vi.fn();
		const uploadImage = vi.fn();
		const pack = await buildScreenPackageZip({ screenName: original.name, screenSpec: original, fetchResource });
		expect(pack.warnings).toEqual([]);
		expect(pack.resourceCount).toBe(2);
		expect(fetchResource).not.toHaveBeenCalled();
		const zip = await JSZip.loadAsync(await pack.blob.arrayBuffer());
		const manifest = JSON.parse(await zip.file("manifest.json")!.async("string"));
		expect(manifest.version).toBe(2);
		expect(manifest.resources.map(({ kind, path }: { kind: string; path: string }) => [kind, path])).toEqual([
			["video", "resources/videos/1-asset.mp4"], ["geojson", "resources/geojson/2-asset.geojson"],
		]);
		expect(await zip.file(manifest.resources[0].path)!.async("uint8array")).toEqual(mp4);
		expect(await zip.file("screen.json")!.async("string")).not.toContain("base64");
		expect(original.components[0].config.src).toBe(video);
		const restored = await parseScreenImportFile(new File([pack.blob], "screen.zip"), { uploadImage });
		expect(uploadImage).not.toHaveBeenCalled();
		expect(restored.restoredResourceCount).toBe(2);
		const result = buildScreenPayload(normalizeScreenConfig(restored.source, { id: "" }).config);
		expect(result.components[0].config).toMatchObject({ src: video, controls: true });
		const mapUrl = result.components[1].config.geoJsonUrl;
		expect(typeof mapUrl).toBe("string");
		expect(parseScreenGeoJson(embeddedScreenMediaBytes(String(mapUrl)))).toEqual(geoJson);
	});

	it("fetches same-origin references for offline migration and leaves remote media links alone", async () => {
		const original = screen("/media/demo.mp4", { geoJsonUrl: "/maps/demo.geojson" });
		original.components.push({ ...original.components[0], id: "remote", config: { src: "//external.invalid/video.mp4" } });
		const fetchResource = vi.fn(async (url: string) => new Blob([url.endsWith(".mp4") ? mp4 : polygon]));
		const pack = await buildScreenPackageZip({ screenName: original.name, screenSpec: original, fetchResource });
		expect(fetchResource.mock.calls).toEqual([["/media/demo.mp4"], ["/maps/demo.geojson"]]);
		const restored = await parseScreenImportFile(new File([pack.blob], "screen.zip"));
		expect(restored.source.components).toEqual([
			{ ...original.components[0], config: { controls: true, src: encodeScreenMedia(mp4, "video", "demo.mp4") } },
			{ ...original.components[1], config: { geoJsonUrl: encodeScreenMedia(polygon, "geojson", "demo.geojson") } },
			original.components[2],
		]);
	});

	it("packages the active page and mirrored pages without duplicating files", async () => {
		const video = encodeScreenMedia(mp4, "video", "clip.mp4");
		const base = screen(video, { geoJson, mapName: "campus" });
		const original = { ...base, pages: [
			{ id: "first", name: "第一页", components: base.components },
			{ id: "second", name: "第二页", components: [{ ...base.components[0], id: "movie-2" }] },
		] };
		const pack = await buildScreenPackageZip({ screenName: original.name, screenSpec: original });
		expect(pack.resourceCount).toBe(2);
		const restored = await parseScreenImportFile(new File([pack.blob], "screen.zip"));
		const payload = buildScreenPayload(normalizeScreenConfig(restored.source, { id: "" }).config);
		expect(payload.pages[0].components).toEqual(payload.components);
		expect(payload.pages[1].components[0].config.src).toBe(video);
		expect(validateScreenPayload(payload).errors).toEqual([]);
	});
});
