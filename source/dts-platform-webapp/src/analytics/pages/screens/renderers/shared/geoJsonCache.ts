/** GeoJSON fetch cache with LRU eviction for offline-first map-chart components. */

const MAX_GEO_CACHE = 16;
const DEFAULT_GEOJSON_BASE_PATH = '/assets/geojson/';
const geoJsonCache = new Map<string, Promise<unknown | null>>();

function normalizeBaseUrl(raw: string): string {
    const trimmed = raw.trim();
    if (!trimmed) return DEFAULT_GEOJSON_BASE_PATH;
    return trimmed.endsWith('/') ? trimmed : `${trimmed}/`;
}

/**
 * Resolve the base URL for locally bundled static GeoJSON assets.
 * Precedence: runtime config (`window.__RUNTIME_CONFIG__.geoJsonBaseUrl`)
 * -> Vite build base path (`import.meta.env.BASE_URL` + `assets/geojson/`)
 * -> default same-origin `/assets/geojson/`.
 */
export function resolveGeoJsonBaseUrl(): string {
    try {
        const runtimeBase =
            typeof window !== 'undefined'
                ? (window as unknown as { __RUNTIME_CONFIG__?: { geoJsonBaseUrl?: string } }).__RUNTIME_CONFIG__
                      ?.geoJsonBaseUrl
                : undefined;
        if (typeof runtimeBase === 'string' && runtimeBase.trim()) {
            return normalizeBaseUrl(runtimeBase);
        }
    } catch {
        // Ignore restricted window access in non-browser runtimes.
    }

    try {
        const viteBase = (import.meta as { env?: { BASE_URL?: string } }).env?.BASE_URL;
        if (typeof viteBase === 'string' && viteBase.trim() && viteBase.trim() !== '/') {
            const normalizedViteBase = viteBase.trim().endsWith('/') ? viteBase.trim() : `${viteBase.trim()}/`;
            return `${normalizedViteBase}assets/geojson/`;
        }
    } catch {
        // Ignore when import.meta.env is unavailable.
    }

    return DEFAULT_GEOJSON_BASE_PATH;
}

function buildPresetAssetUrl(fileName: string): string {
    const cleanFile = fileName.replace(/^\/+/, '');
    return `${resolveGeoJsonBaseUrl()}${cleanFile}`;
}

const MAP_PRESET_FILES: Record<string, string> = {
    china: 'china.json',
    world: 'world.json',
};

export const MAP_PRESET_URLS: Record<string, string> = {
    china: buildPresetAssetUrl(MAP_PRESET_FILES.china),
    world: buildPresetAssetUrl(MAP_PRESET_FILES.world),
};

const PROVINCE_PRESET_DEFS: Array<{ name: string; code: string }> = [
    { name: '北京市', code: '110000' },
    { name: '天津市', code: '120000' },
    { name: '河北省', code: '130000' },
    { name: '山西省', code: '140000' },
    { name: '内蒙古自治区', code: '150000' },
    { name: '辽宁省', code: '210000' },
    { name: '吉林省', code: '220000' },
    { name: '黑龙江省', code: '230000' },
    { name: '上海市', code: '310000' },
    { name: '江苏省', code: '320000' },
    { name: '浙江省', code: '330000' },
    { name: '安徽省', code: '340000' },
    { name: '福建省', code: '350000' },
    { name: '江西省', code: '360000' },
    { name: '山东省', code: '370000' },
    { name: '河南省', code: '410000' },
    { name: '湖北省', code: '420000' },
    { name: '湖南省', code: '430000' },
    { name: '广东省', code: '440000' },
    { name: '广西壮族自治区', code: '450000' },
    { name: '海南省', code: '460000' },
    { name: '重庆市', code: '500000' },
    { name: '四川省', code: '510000' },
    { name: '贵州省', code: '520000' },
    { name: '云南省', code: '530000' },
    { name: '西藏自治区', code: '540000' },
    { name: '陕西省', code: '610000' },
    { name: '甘肃省', code: '620000' },
    { name: '青海省', code: '630000' },
    { name: '宁夏回族自治区', code: '640000' },
    { name: '新疆维吾尔自治区', code: '650000' },
    { name: '台湾省', code: '710000' },
    { name: '香港特别行政区', code: '810000' },
    { name: '澳门特别行政区', code: '820000' },
];

/** Province-level GeoJSON presets (adcode -> bundled static GeoJSON asset path). */
export const PROVINCE_PRESETS: Array<{ name: string; code: string; url: string }> = PROVINCE_PRESET_DEFS.map(
    (item) => ({
        name: item.name,
        code: item.code,
        url: buildPresetAssetUrl(`${item.code}.json`),
    }),
);

export function resolvePresetMapUrl(scope?: string): string | undefined {
    const key = String(scope || '').trim().toLowerCase();
    if (!key) return undefined;
    if (Object.prototype.hasOwnProperty.call(MAP_PRESET_FILES, key)) {
        return buildPresetAssetUrl(MAP_PRESET_FILES[key]);
    }
    if (key === '100000' || key === '中国') {
        return buildPresetAssetUrl(MAP_PRESET_FILES.china);
    }
    if (key === '世界') {
        return buildPresetAssetUrl(MAP_PRESET_FILES.world);
    }
    // Check province presets by code or name
    const province = PROVINCE_PRESETS.find(
        (p) => p.code === key || p.name === key || p.name.startsWith(key),
    );
    return province ? buildPresetAssetUrl(`${province.code}.json`) : undefined;
}

export function clearGeoJsonCache(): void {
    geoJsonCache.clear();
}

export function fetchGeoJsonWithCache(url: string): Promise<unknown | null> {
    const key = String(url || '').trim();
    if (!key) return Promise.resolve(null);
    const cached = geoJsonCache.get(key);
    if (cached) return cached;
    // LRU eviction: remove oldest entry when cache is full
    if (geoJsonCache.size >= MAX_GEO_CACHE) {
        const oldest = geoJsonCache.keys().next().value;
        if (oldest) geoJsonCache.delete(oldest);
    }
    const task = fetch(key, { credentials: 'same-origin' })
        .then((response) => {
            if (!response.ok) {
                throw new Error(`geojson fetch failed: ${response.status}`);
            }
            return response.json() as Promise<unknown>;
        })
        .catch((error) => {
            if (geoJsonCache.get(key) === task) {
                geoJsonCache.delete(key);
            }
            console.warn('[map-chart] failed to load geojson:', key, error);
            return null;
        });
    geoJsonCache.set(key, task);
    return task;
}
