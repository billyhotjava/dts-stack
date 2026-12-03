/**
 * Captures a mounted screen canvas DOM element into a PNG data URL suitable for
 * server-side snapshot sealing (`server-snapshot-seal-v1`) as well as browser export fallback.
 *
 * Chrome 95 compatible: relies only on XMLSerializer, Blob, URL.createObjectURL,
 * Image, and HTMLCanvasElement.toDataURL.
 */

const DATA_IMAGE_URI_PATTERN = /^data:image\/(png|jpeg|jpg|gif|webp|bmp);base64,([A-Za-z0-9+/=\s]+)$/i;
/**
 * Keep both decoded bytes and the full base64 data URL safely below Jackson's
 * default 20,000,000-character StreamReadConstraints string length ceiling
 * (as well as ScreenServerRenderExportService's 20 MB decoded byte cap).
 */
export const MAX_SNAPSHOT_DECODED_BYTES = 14 * 1024 * 1024;
export const MAX_SNAPSHOT_DATA_URL_CHARS = 19_000_000;
const JPEG_FALLBACK_QUALITIES = [0.92, 0.82, 0.72];
const MAX_SNAPSHOT_EDGE_WIDTH = 3840;
const MAX_SNAPSHOT_EDGE_HEIGHT = 2160;
const DEFAULT_CAPTURE_TIMEOUT_MS = 5000;

export const DESIGNER_CANVAS_SELECTOR = '[data-testid="analytics-screen-canvas"]';

export const DEFAULT_DESIGNER_EXCLUDE_SELECTORS = [
	'.canvas-grid',
	'[data-testid="marquee-selection"]',
	'.canvas-snap-guide',
	'.canvas-selection-handle',
];

export interface CaptureCanvasOptions {
	excludeSelectors?: string[];
	timeoutMs?: number;
	allowJpegFallback?: boolean;
}

export interface TryCaptureSnapshotOptions extends CaptureCanvasOptions {
	element?: HTMLElement | null;
	selector?: string;
	width: number;
	height: number;
}

export function isValidServerSnapshotDataUrl(value: unknown): value is string {
	if (typeof value !== 'string') {
		return false;
	}
	const trimmed = value.trim();
	if (!trimmed || trimmed.length > MAX_SNAPSHOT_DATA_URL_CHARS) {
		return false;
	}
	const match = DATA_IMAGE_URI_PATTERN.exec(trimmed);
	if (!match) {
		return false;
	}
	const base64Body = match[2].replace(/\s+/g, '');
	if (!base64Body) {
		return false;
	}
	const estimatedBytes = Math.floor((base64Body.length * 3) / 4);
	return estimatedBytes > 0 && estimatedBytes <= MAX_SNAPSHOT_DECODED_BYTES;
}

function resolveOutputDimensions(width: number, height: number): { outWidth: number; outHeight: number } {
	const safeW = Math.max(1, Math.round(Number.isFinite(width) ? width : 1920));
	const safeH = Math.max(1, Math.round(Number.isFinite(height) ? height : 1080));
	const scale = Math.min(1, MAX_SNAPSHOT_EDGE_WIDTH / safeW, MAX_SNAPSHOT_EDGE_HEIGHT / safeH);
	return {
		outWidth: Math.max(1, Math.round(safeW * scale)),
		outHeight: Math.max(1, Math.round(safeH * scale)),
	};
}

function buildClonedXhtmlForCapture(
	element: HTMLElement,
	width: number,
	height: number,
	excludeSelectors: string[],
): HTMLElement {
	const clone = element.cloneNode(true) as HTMLElement;

	// Inline bitmap content of live <canvas> nodes (e.g. ECharts) BEFORE removing any excluded
	// overlay nodes so original/clone querySelectorAll indices align 1-to-1.
	const sourceCanvases = element.querySelectorAll('canvas');
	const clonedCanvases = clone.querySelectorAll('canvas');
	const count = Math.min(sourceCanvases.length, clonedCanvases.length);
	for (let i = 0; i < count; i += 1) {
		const srcCanvas = sourceCanvases[i];
		const dstCanvas = clonedCanvases[i];
		if (!srcCanvas || !dstCanvas || srcCanvas.width <= 0 || srcCanvas.height <= 0) {
			continue;
		}
		try {
			const bitmapUrl = srcCanvas.toDataURL('image/png');
			if (!bitmapUrl || !bitmapUrl.startsWith('data:image/')) {
				continue;
			}
			const img = document.createElement('img');
			img.setAttribute('src', bitmapUrl);
			const existingStyle = dstCanvas.getAttribute('style') || '';
			if (existingStyle) {
				img.setAttribute('style', existingStyle);
			}
			if (!img.style.width) {
				img.style.width = `${srcCanvas.clientWidth || srcCanvas.width}px`;
			}
			if (!img.style.height) {
				img.style.height = `${srcCanvas.clientHeight || srcCanvas.height}px`;
			}
			img.style.display = 'block';
			if (dstCanvas.parentNode) {
				dstCanvas.parentNode.replaceChild(img, dstCanvas);
			}
		} catch {
			// Skip individual tainted canvases without aborting the rest of the capture.
		}
	}

	for (const selector of excludeSelectors) {
		if (!selector) continue;
		try {
			const nodes = clone.querySelectorAll(selector);
			for (let i = 0; i < nodes.length; i += 1) {
				const node = nodes[i];
				if (node.parentNode) {
					node.parentNode.removeChild(node);
				}
			}
		} catch {
			// Ignore invalid selector
		}
	}

	// Remove designer viewport zoom transform so the snapshot captures full design coordinates.
	clone.style.transform = 'none';
	clone.style.transformOrigin = 'top left';
	clone.style.width = `${width}px`;
	clone.style.height = `${height}px`;
	clone.setAttribute('xmlns', 'http://www.w3.org/1999/xhtml');
	return clone;
}

export async function captureElementAsPngDataUrl(
	element: HTMLElement,
	width: number,
	height: number,
	options?: CaptureCanvasOptions,
): Promise<string> {
	if (typeof document === 'undefined' || typeof XMLSerializer === 'undefined' || typeof Image === 'undefined') {
		throw new Error('当前环境不支持画布截图');
	}
	const safeW = Math.max(1, Math.round(Number.isFinite(width) ? width : 1920));
	const safeH = Math.max(1, Math.round(Number.isFinite(height) ? height : 1080));
	const { outWidth, outHeight } = resolveOutputDimensions(safeW, safeH);
	const excludeSelectors = options?.excludeSelectors ?? [];
	const timeoutMs = options?.timeoutMs ?? DEFAULT_CAPTURE_TIMEOUT_MS;

	const clone = buildClonedXhtmlForCapture(element, safeW, safeH, excludeSelectors);
	const serialized = new XMLSerializer().serializeToString(clone);
	const svg = [
		`<svg xmlns="http://www.w3.org/2000/svg" width="${safeW}" height="${safeH}">`,
		'<foreignObject width="100%" height="100%">',
		serialized,
		'</foreignObject>',
		'</svg>',
	].join('');
	const blob = new Blob([svg], { type: 'image/svg+xml;charset=utf-8' });
	const url = URL.createObjectURL(blob);
	try {
		const image = await new Promise<HTMLImageElement>((resolve, reject) => {
			let settled = false;
			const timer = window.setTimeout(() => {
				if (settled) return;
				settled = true;
				reject(new Error('导出画布快照超时'));
			}, timeoutMs);
			const img = new Image();
			img.onload = () => {
				if (settled) return;
				settled = true;
				window.clearTimeout(timer);
				resolve(img);
			};
			img.onerror = (err) => {
				if (settled) return;
				settled = true;
				window.clearTimeout(timer);
				reject(err instanceof Error ? err : new Error('导出画布快照渲染失败'));
			};
			img.src = url;
		});
		const out = document.createElement('canvas');
		out.width = outWidth;
		out.height = outHeight;
		const ctx = out.getContext('2d');
		if (!ctx) {
			throw new Error('导出上下文初始化失败');
		}
		ctx.drawImage(image, 0, 0, outWidth, outHeight);
		const pngDataUrl = out.toDataURL('image/png');
		if (!options?.allowJpegFallback || isValidServerSnapshotDataUrl(pngDataUrl)) {
			return pngDataUrl;
		}
		for (let i = 0; i < JPEG_FALLBACK_QUALITIES.length; i += 1) {
			const jpegDataUrl = out.toDataURL('image/jpeg', JPEG_FALLBACK_QUALITIES[i]);
			if (isValidServerSnapshotDataUrl(jpegDataUrl)) {
				return jpegDataUrl;
			}
		}
		return pngDataUrl;
	} finally {
		URL.revokeObjectURL(url);
	}
}

export async function tryCaptureScreenCanvasSnapshot(
	options: TryCaptureSnapshotOptions,
): Promise<string | undefined> {
	try {
		const target = options.element
			?? (options.selector && typeof document !== 'undefined'
				? document.querySelector<HTMLElement>(options.selector)
				: null);
		if (!target) {
			return undefined;
		}
		const dataUrl = await captureElementAsPngDataUrl(target, options.width, options.height, {
			excludeSelectors: options.excludeSelectors,
			timeoutMs: options.timeoutMs,
			allowJpegFallback: options.allowJpegFallback ?? true,
		});
		return isValidServerSnapshotDataUrl(dataUrl) ? dataUrl : undefined;
	} catch {
		return undefined;
	}
}
