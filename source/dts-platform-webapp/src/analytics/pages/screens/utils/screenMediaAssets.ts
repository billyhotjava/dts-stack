import { isSafeSrcUrl } from "../sanitize";

export type ScreenMediaKind = "video" | "geojson";
export const SCREEN_MEDIA_FILE_LIMIT = 8 * 1024 * 1024;
export const SCREEN_MEDIA_TOTAL_LIMIT = 16 * 1024 * 1024;

const GEOJSON_TYPE = "application/geo+json";
const FORMATS: Record<string, { kind: ScreenMediaKind; contentType: string }> = {
	mp4: { kind: "video", contentType: "video/mp4" },
	webm: { kind: "video", contentType: "video/webm" },
	ogg: { kind: "video", contentType: "video/ogg" },
	ogv: { kind: "video", contentType: "video/ogg" },
	json: { kind: "geojson", contentType: GEOJSON_TYPE },
	geojson: { kind: "geojson", contentType: GEOJSON_TYPE },
};
const mediaHeader = /^data:(video\/(?:mp4|webm|ogg)|application\/geo\+json);base64,/;

export function isRelativeScreenAssetUrl(value: string): boolean {
	return Boolean(value && !value.startsWith("//") && !value.startsWith("#") && !value.startsWith("?")
		&& !/^[a-z][a-z0-9+.-]*:/i.test(value) && !/[\u0000-\u001f\\]/.test(value));
}

export function screenMediaFormat(fileName: string) {
	const extension = fileName.split(/[?#]/, 1)[0]?.match(/\.([a-z0-9]+)$/i)?.[1].toLowerCase();
	return extension && Object.prototype.hasOwnProperty.call(FORMATS, extension) ? FORMATS[extension] : undefined;
}

export function embeddedMediaType(url: unknown): string | undefined {
	return typeof url === "string" && url.length <= Math.ceil(SCREEN_MEDIA_FILE_LIMIT / 3) * 4 + 40
		? mediaHeader.exec(url)?.[1]
		: undefined;
}

export function isSafeScreenVideoSource(url: unknown): url is string {
	return Boolean(embeddedMediaType(url)?.startsWith("video/") || isSafeSrcUrl(url)
		|| (typeof url === "string" && isRelativeScreenAssetUrl(url.trim())));
}

function encodedByteLength(url: string) {
	const padding = url.endsWith("==") ? 2 : url.endsWith("=") ? 1 : 0;
	return Math.max(0, Math.floor((url.length - url.indexOf(",") - 1) * 3 / 4) - padding);
}

export function assertScreenMediaBudget(components: readonly { config?: Record<string, unknown> }[]) {
	let total = 0;
	for (const component of components) {
		for (const value of [component.config?.src, component.config?.geoJsonUrl]) {
			if (typeof value !== "string" || !mediaHeader.test(value)) continue;
			const size = encodedByteLength(value);
			if (size > SCREEN_MEDIA_FILE_LIMIT) throw new Error("单个本地视频或 GeoJSON 不能超过 8 MB。");
			total += size;
		}
	}
	if (total > SCREEN_MEDIA_TOTAL_LIMIT) throw new Error("同一大屏内嵌的视频和 GeoJSON 合计不能超过 16 MB。");
}

export function embeddedScreenMediaBytes(url: string): Uint8Array<ArrayBuffer> {
	if (!embeddedMediaType(url) || encodedByteLength(url) > SCREEN_MEDIA_FILE_LIMIT) {
		throw new Error("内嵌素材的格式或大小不正确。");
	}
	return Uint8Array.from(atob(url.slice(url.indexOf(",") + 1)), char => char.charCodeAt(0));
}

export function parseScreenGeoJson(bytes: Uint8Array): Record<string, unknown> {
	const data: unknown = JSON.parse(new TextDecoder("utf-8", { fatal: true }).decode(bytes));
	if (!isFeatureCollection(data)) throw new Error("GeoJSON 必须包含非空的 FeatureCollection 和可绘制的区域或线几何。");
	return data;
}

function validCoordinates(value: unknown, depth: number): boolean {
	if (!Array.isArray(value) || !value.length) return false;
	if (depth === 0) return value.length >= 2 && value.every(coordinate => typeof coordinate === "number" && Number.isFinite(coordinate));
	return value.every(coordinates => validCoordinates(coordinates, depth - 1));
}

function isFeatureCollection(data: unknown): data is Record<string, unknown> {
	if (!data || typeof data !== "object" || !("type" in data) || data.type !== "FeatureCollection" || !("features" in data) || !Array.isArray(data.features)) return false;
	const depths = new Map([['Polygon', 2], ['MultiPolygon', 3], ['LineString', 1], ['MultiLineString', 2]]);
	let drawable = false;
	for (const feature of data.features) {
		if (feature?.type !== "Feature") return false;
		if (feature.geometry === null) continue;
		const depth = depths.get(feature.geometry?.type);
		if (depth === undefined || !validCoordinates(feature.geometry.coordinates, depth)) return false;
		if (feature.properties && typeof feature.properties === "object" && !Array.isArray(feature.properties)) drawable = true;
	}
	return drawable;
}

function validVideoHeader(bytes: Uint8Array, contentType: string): boolean {
	if (contentType === "video/mp4") return bytes[4] === 0x66 && bytes[5] === 0x74 && bytes[6] === 0x79 && bytes[7] === 0x70;
	if (contentType === "video/webm") return bytes[0] === 0x1a && bytes[1] === 0x45 && bytes[2] === 0xdf && bytes[3] === 0xa3;
	return bytes[0] === 0x4f && bytes[1] === 0x67 && bytes[2] === 0x67 && bytes[3] === 0x53;
}

export function validateScreenMedia(bytes: Uint8Array, kind: ScreenMediaKind, fileName: string): string {
	const format = screenMediaFormat(fileName);
	if (!format || format.kind !== kind) {
		throw new Error(kind === "video" ? "请选择 MP4、WebM 或 OGG 视频。" : "请选择 JSON 或 GeoJSON 文件。");
	}
	if (!bytes.length || bytes.length > SCREEN_MEDIA_FILE_LIMIT) throw new Error("本地素材必须为非空文件，且不能超过 8 MB。");
	if (kind === "geojson") parseScreenGeoJson(bytes);
	else if (!validVideoHeader(bytes, format.contentType)) throw new Error("文件内容与视频格式不符。");
	return format.contentType;
}

export function encodeScreenMedia(bytes: Uint8Array, kind: ScreenMediaKind, fileName: string): string {
	const contentType = validateScreenMedia(bytes, kind, fileName);
	let binary = "";
	for (let start = 0; start < bytes.length; start += 16384) {
		binary += String.fromCharCode(...bytes.subarray(start, start + 16384));
	}
	return `data:${contentType};base64,${btoa(binary)}`;
}
