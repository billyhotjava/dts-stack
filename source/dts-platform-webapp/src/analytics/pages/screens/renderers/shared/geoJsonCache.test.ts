import { existsSync, readFileSync } from 'node:fs';
import { dirname, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import { MapChart } from 'echarts/charts';
import { GeoComponent } from 'echarts/components';
import * as echarts from 'echarts/core';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';

echarts.use([GeoComponent, MapChart]);
import {
    MAP_PRESET_URLS,
    PROVINCE_PRESETS,
    clearGeoJsonCache,
    fetchGeoJsonWithCache,
    resolveGeoJsonBaseUrl,
    resolvePresetMapUrl,
} from './geoJsonCache';

const CURRENT_DIR = dirname(fileURLToPath(import.meta.url));
const WEBAPP_ROOT = resolve(CURRENT_DIR, '../../../../../..');
const GEOJSON_DIR = resolve(WEBAPP_ROOT, 'public/assets/geojson');
const GEOJSON_CACHE_SOURCE = resolve(CURRENT_DIR, 'geoJsonCache.ts');

interface GeoJsonFeature {
    type?: unknown;
    properties?: { name?: unknown };
    geometry?: {
        type?: unknown;
        coordinates?: unknown;
    };
}

interface GeoJsonCollection {
    type?: unknown;
    features?: GeoJsonFeature[];
}

function assertValidRing(ring: unknown, label: string): void {
    if (!Array.isArray(ring) || ring.length < 4) {
        throw new Error(`${label}: ring must be an array with at least 4 points`);
    }
    for (let i = 0; i < ring.length; i += 1) {
        const pt = ring[i];
        if (!Array.isArray(pt) || pt.length < 2) {
            throw new Error(`${label}[${i}]: point must be [lon, lat]`);
        }
        const lon = pt[0];
        const lat = pt[1];
        if (
            typeof lon !== 'number' ||
            typeof lat !== 'number' ||
            !Number.isFinite(lon) ||
            !Number.isFinite(lat) ||
            lon < -180.5 ||
            lon > 180.5 ||
            lat < -90.5 ||
            lat > 90.5
        ) {
            throw new Error(`${label}[${i}]: invalid coordinate [${String(lon)}, ${String(lat)}]`);
        }
    }
    const first = ring[0] as [number, number];
    const last = ring[ring.length - 1] as [number, number];
    if (first[0] !== last[0] || first[1] !== last[1]) {
        throw new Error(`${label}: ring must be closed`);
    }
}

function assertValidGeoJson(data: GeoJsonCollection, presetLabel: string): void {
    expect(data.type, `${presetLabel}: type must be FeatureCollection`).toBe('FeatureCollection');
    expect(Array.isArray(data.features), `${presetLabel}: features must be array`).toBe(true);
    const features = data.features as GeoJsonFeature[];
    expect(features.length, `${presetLabel}: features must be non-empty`).toBeGreaterThan(0);

    for (let i = 0; i < features.length; i += 1) {
        const feat = features[i];
        const featLabel = `${presetLabel}#${i}`;
        expect(feat.type, `${featLabel}: feature type`).toBe('Feature');
        expect(
            typeof feat.properties?.name === 'string' && feat.properties.name.trim().length > 0,
            `${featLabel}: properties.name must be non-empty string`,
        ).toBe(true);

        const geomType = feat.geometry?.type;
        expect(
            geomType === 'Polygon' || geomType === 'MultiPolygon',
            `${featLabel}: geometry.type must be Polygon or MultiPolygon`,
        ).toBe(true);

        const coords = feat.geometry?.coordinates;
        expect(Array.isArray(coords), `${featLabel}: coordinates must be array`).toBe(true);

        if (geomType === 'Polygon') {
            const rings = coords as unknown[];
            expect(rings.length, `${featLabel}: polygon must have >= 1 ring`).toBeGreaterThan(0);
            for (const ring of rings) {
                assertValidRing(ring, featLabel);
            }
        } else {
            const polygons = coords as unknown[];
            expect(polygons.length, `${featLabel}: multipolygon must have >= 1 polygon`).toBeGreaterThan(0);
            for (const poly of polygons) {
                expect(Array.isArray(poly), `${featLabel}: polygon entry must be array`).toBe(true);
                const rings = poly as unknown[];
                expect(rings.length, `${featLabel}: polygon must have >= 1 ring`).toBeGreaterThan(0);
                for (const ring of rings) {
                    assertValidRing(ring, featLabel);
                }
            }
        }
    }
}

describe('geoJsonCache offline presets', () => {
    beforeEach(() => {
        clearGeoJsonCache();
    });

    afterEach(() => {
        clearGeoJsonCache();
        vi.unstubAllGlobals();
        vi.restoreAllMocks();
    });

    it('contains zero external http:// or https:// URLs in geoJsonCache.ts source', () => {
        const source = readFileSync(GEOJSON_CACHE_SOURCE, 'utf-8');
        expect(source).not.toMatch(/https?:\/\//i);
    });

    it('resolves every MAP_PRESET_URLS and PROVINCE_PRESETS entry to a local bundled /assets/geojson/*.json file', () => {
        const allPresets: Array<{ label: string; lookupKey: string; url: string }> = [
            ...Object.entries(MAP_PRESET_URLS).map(([key, url]) => ({
                label: `MAP_PRESET_URLS.${key}`,
                lookupKey: key,
                url,
            })),
            ...PROVINCE_PRESETS.map((p) => ({
                label: `PROVINCE_PRESETS.${p.code}(${p.name})`,
                lookupKey: p.code,
                url: p.url,
            })),
        ];

        // 2 global/national presets (china, world) + 34 provincial presets
        expect(Object.keys(MAP_PRESET_URLS)).toEqual(['china', 'world']);
        expect(PROVINCE_PRESETS).toHaveLength(34);
        expect(allPresets).toHaveLength(36);

        const echartsApi = echarts as unknown as {
            registerMap: (name: string, data: unknown) => void;
            getMap: (name: string) => unknown;
        };

        for (const preset of allPresets) {
            expect(preset.url, `${preset.label}: must not be external URL`).not.toMatch(/^https?:\/\//i);
            expect(preset.url, `${preset.label}: must start with /assets/geojson/`).toMatch(
                /^\/assets\/geojson\/[a-z0-9_-]+\.json$/,
            );
            expect(resolvePresetMapUrl(preset.lookupKey), `${preset.label}: resolvePresetMapUrl`).toBe(preset.url);

            const fileName = preset.url.replace(/^\/assets\/geojson\//, '');
            const filePath = resolve(GEOJSON_DIR, fileName);
            expect(existsSync(filePath), `${preset.label}: bundled file must exist at ${filePath}`).toBe(true);

            const parsed = JSON.parse(readFileSync(filePath, 'utf-8')) as GeoJsonCollection;
            assertValidGeoJson(parsed, preset.label);

            // Verify ECharts registerMap accepts every bundled asset without error
            const regName = `test-offline-${preset.lookupKey}`;
            echartsApi.registerMap(regName, parsed);
            expect(echartsApi.getMap(regName), `${preset.label}: echarts.getMap`).toBeTruthy();
        }
    });

    it('matches specialCharts default region names for china and world presets', () => {
        const china = JSON.parse(readFileSync(resolve(GEOJSON_DIR, 'china.json'), 'utf-8')) as GeoJsonCollection;
        const chinaNames = new Set((china.features || []).map((f) => String(f.properties?.name || '')));
        for (const name of ['北京市', '上海市', '广东省', '浙江省', '四川省', '湖北省', '台湾省']) {
            expect(chinaNames.has(name), `china.json missing ${name}`).toBe(true);
        }

        const world = JSON.parse(readFileSync(resolve(GEOJSON_DIR, 'world.json'), 'utf-8')) as GeoJsonCollection;
        const worldNames = new Set((world.features || []).map((f) => String(f.properties?.name || '')));
        for (const name of ['China', 'United States of America', 'Russia', 'India', 'Brazil', 'Australia']) {
            expect(worldNames.has(name), `world.json missing ${name}`).toBe(true);
        }
    });

    it('resolves presets by key, code, Chinese name, prefix, and runtime geoJsonBaseUrl override', () => {
        expect(resolveGeoJsonBaseUrl()).toBe('/assets/geojson/');
        expect(resolvePresetMapUrl('CHINA')).toBe('/assets/geojson/china.json');
        expect(resolvePresetMapUrl('100000')).toBe('/assets/geojson/china.json');
        expect(resolvePresetMapUrl('中国')).toBe('/assets/geojson/china.json');
        expect(resolvePresetMapUrl('world')).toBe('/assets/geojson/world.json');
        expect(resolvePresetMapUrl('世界')).toBe('/assets/geojson/world.json');
        expect(resolvePresetMapUrl('110000')).toBe('/assets/geojson/110000.json');
        expect(resolvePresetMapUrl('北京市')).toBe('/assets/geojson/110000.json');
        expect(resolvePresetMapUrl('广东')).toBe('/assets/geojson/440000.json');
        expect(resolvePresetMapUrl('710000')).toBe('/assets/geojson/710000.json');
        expect(resolvePresetMapUrl('')).toBeUndefined();
        expect(resolvePresetMapUrl('toString')).toBeUndefined();
        expect(resolvePresetMapUrl('nonexistent-region')).toBeUndefined();

        vi.stubGlobal('window', {
            __RUNTIME_CONFIG__: {
                geoJsonBaseUrl: '/platform/static/maps',
            },
        });
        expect(resolveGeoJsonBaseUrl()).toBe('/platform/static/maps/');
        expect(resolvePresetMapUrl('china')).toBe('/platform/static/maps/china.json');
        expect(resolvePresetMapUrl('310000')).toBe('/platform/static/maps/310000.json');
    });

    it('fetches from local /assets/geojson URL and caches successful responses cleanly', async () => {
        const sampleGeoJson = {
            type: 'FeatureCollection',
            features: [
                {
                    type: 'Feature',
                    properties: { name: '北京市' },
                    geometry: {
                        type: 'Polygon',
                        coordinates: [
                            [
                                [116.0, 39.5],
                                [117.0, 39.5],
                                [117.0, 40.5],
                                [116.0, 39.5],
                            ],
                        ],
                    },
                },
            ],
        };

        const fetchMock = vi.fn().mockResolvedValue({
            ok: true,
            status: 200,
            json: async () => sampleGeoJson,
        });
        vi.stubGlobal('fetch', fetchMock);

        const url = resolvePresetMapUrl('china')!;
        expect(url).toBe('/assets/geojson/china.json');

        const first = await fetchGeoJsonWithCache(url);
        const second = await fetchGeoJsonWithCache(url);

        expect(first).toEqual(sampleGeoJson);
        expect(second).toBe(first);
        expect(fetchMock).toHaveBeenCalledTimes(1);
        expect(fetchMock).toHaveBeenCalledWith('/assets/geojson/china.json', { credentials: 'same-origin' });
    });

    it('evicts failed fetch from cache so subsequent retries can succeed', async () => {
        const warnSpy = vi.spyOn(console, 'warn').mockImplementation(() => {});
        const sample = { type: 'FeatureCollection', features: [] };
        const fetchMock = vi
            .fn()
            .mockResolvedValueOnce({ ok: false, status: 503, json: async () => null })
            .mockResolvedValueOnce({ ok: true, status: 200, json: async () => sample });
        vi.stubGlobal('fetch', fetchMock);

        const first = await fetchGeoJsonWithCache('/assets/geojson/world.json');
        expect(first).toBeNull();

        const second = await fetchGeoJsonWithCache('/assets/geojson/world.json');
        expect(second).toEqual(sample);
        expect(fetchMock).toHaveBeenCalledTimes(2);
        expect(warnSpy).toHaveBeenCalledTimes(1);
    });
});
