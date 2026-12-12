import { useEffect, useState, useCallback, useMemo, useRef } from 'react';
import { useLocation, useNavigate, useParams, useSearchParams } from 'react-router';
import { analyticsApi, HttpError, type ScreenViewerScope } from '../../api/analyticsApi';
import { ComponentRenderer } from './components/ComponentRenderer';
import { GlobalVariablePanel } from './components/GlobalVariablePanel';
import { PreviewScaleControl, type RuntimeTerminalPreset } from './components/PreviewScaleControl';
import { RuntimeActionPanel } from './components/RuntimeActionPanel';
import { buildInitialVisibilityMap, RuntimeTimerControl, ScreenRuntimeProvider, screenRuntimeMetaFor, ViewerScopeBadge } from './ScreenRuntimeContext';
import { RuntimeVisibilityGate } from './renderers/RuntimeVisibilityGate';
import { SharedStoreProvider } from './hooks/useSharedStore';
import type { ScreenConfig, ScreenTheme } from './types';
import { resolveScreenTheme } from './screenThemes';
import { applyThemeCssVariables } from './themes/screenCssVariables';
import { normalizeScreenConfig } from './screenSpec';
import { buildComponentMap, isComponentEffectivelyVisible } from './componentHierarchy';
import { safeCssBackgroundUrl } from './sanitize';
import { useScreenCarousel } from './hooks/useScreenCarousel';
import { useScreenVisitTracker } from './hooks/useScreenVisitTracker';
import { useScreenFontFaces } from './hooks/useScreenFontFaces';
import { resolveRuntimeScale } from './runtimeScale';
import { hasInteractiveRuntimeFilters, resolveRuntimeCanvasScaleStyle } from './runtimeCanvasStyle';
import { parseScaleMode, resolveEffectiveScaleMode, ScaleAdapter, type ScaleMode } from './renderers/ScaleAdapter';
import {
	isVisibleForDevice,
	parseForcedDeviceModeFromSearch,
	resolveDeviceModeByViewport,
	type DeviceMode,
} from './deviceMode';
import { resolveComponentAppearanceStyle } from './componentAppearance';
import { resolveScreenFontFamily } from './screenTypography';
import { PREVIEW_DEVICE_WIDTHS, projectResponsiveCanvas } from './screenCanvasLayout';
import './screenRuntimeKeyframes.css';

const PREVIEW_BATCH_SIZE = 20;

const ENTRY_ANIMATION_KEYFRAMES: Record<string, string> = {
	fadeIn: 'screen-anim-fadeIn',
	slideUp: 'screen-anim-slideUp',
	slideDown: 'screen-anim-slideDown',
	slideLeft: 'screen-anim-slideLeft',
	slideRight: 'screen-anim-slideRight',
	zoomIn: 'screen-anim-zoomIn',
	bounceIn: 'screen-anim-bounceIn',
	rotateIn: 'screen-anim-rotateIn',
};

function resolveEntryAnimationStyle(config: Record<string, unknown>): React.CSSProperties | undefined {
	const type = String(config.animationType ?? 'none');
	const animName = ENTRY_ANIMATION_KEYFRAMES[type];
	if (!animName) return undefined;
	const duration = Number(config.animationDuration ?? 600);
	const delay = Number(config.animationDelay ?? 0);
	const easing = String(config.animationEasing ?? 'ease');
	return {
		animation: `${animName} ${duration}ms ${easing} ${delay}ms both`,
	};
}

/* ── Theme-dependent inline style helpers ── */

const darkBg = 'radial-gradient(circle at top left, rgba(84, 123, 255, 0.18), transparent 26%), radial-gradient(circle at top right, rgba(34, 197, 94, 0.12), transparent 22%), linear-gradient(180deg, #0d1524 0%, #08101d 100%)';
const lightBg = 'radial-gradient(circle at top left, rgba(84, 123, 255, 0.1), transparent 26%), radial-gradient(circle at top right, rgba(34, 197, 94, 0.08), transparent 24%), linear-gradient(180deg, #f4f7fb 0%, #edf3f7 100%)';

const runtimeVarsLight = {
	'--runtime-border': 'rgba(148, 163, 184, 0.22)',
	'--runtime-control-bg': 'rgba(255, 255, 255, 0.9)',
	'--runtime-control-muted': 'rgba(244, 247, 251, 0.9)',
	'--runtime-control-shadow': '0 20px 40px rgba(15, 23, 42, 0.16)',
	'--runtime-control-text': 'rgba(15, 23, 42, 0.92)',
	'--runtime-control-text-muted': 'rgba(71, 85, 105, 0.72)',
} as React.CSSProperties;

const runtimeVarsDark = {
	'--runtime-border': 'rgba(255, 255, 255, 0.12)',
	'--runtime-control-bg': 'rgba(22, 32, 50, 0.92)',
	'--runtime-control-muted': 'rgba(255, 255, 255, 0.08)',
	'--runtime-control-shadow': '0 20px 40px rgba(0, 0, 0, 0.4)',
	'--runtime-control-text': 'rgba(255, 255, 255, 0.92)',
	'--runtime-control-text-muted': 'rgba(255, 255, 255, 0.5)',
} as React.CSSProperties;

function themeVars(isDark: boolean): React.CSSProperties {
	return isDark ? runtimeVarsDark : runtimeVarsLight;
}

function themeBg(isDark: boolean): string {
	return isDark ? darkBg : lightBg;
}

function themeColor(isDark: boolean): string {
	return isDark ? 'rgba(255, 255, 255, 0.92)' : 'rgba(15, 23, 42, 0.92)';
}

/* Badge style helpers */

function badgeStyle(isDark: boolean, variant?: 'info' | 'warning'): React.CSSProperties {
	if (variant === 'info') {
		return isDark
			? { background: 'rgba(111, 179, 242, 0.15)', color: '#7db8f0', borderColor: 'rgba(111, 179, 242, 0.25)' }
			: { borderColor: 'rgba(80, 158, 227, 0.24)', background: 'rgba(80, 158, 227, 0.12)', color: '#275e95' };
	}
	if (variant === 'warning') {
		return isDark
			? { background: 'rgba(245, 158, 11, 0.15)', color: '#f0c06e', borderColor: 'rgba(245, 158, 11, 0.25)' }
			: { borderColor: 'rgba(245, 158, 11, 0.22)', background: 'rgba(255, 244, 216, 0.92)', color: '#9a6700' };
	}
	return isDark
		? { background: 'rgba(255, 255, 255, 0.08)', color: 'rgba(255, 255, 255, 0.7)', borderColor: 'rgba(255, 255, 255, 0.12)' }
		: { background: 'rgba(255, 255, 255, 0.88)', color: 'var(--runtime-control-text-muted)', borderColor: 'var(--runtime-border)' };
}

/* FAB style helpers */

function fabPanelStyle(isDark: boolean): React.CSSProperties {
	return isDark
		? { background: 'rgba(15, 22, 36, 0.96)', borderColor: 'rgba(255, 255, 255, 0.1)', boxShadow: '0 20px 48px rgba(0, 0, 0, 0.5)' }
		: { borderColor: 'var(--runtime-border)', background: 'var(--runtime-control-bg, rgba(255, 255, 255, 0.95))', boxShadow: '0 20px 48px rgba(15, 23, 42, 0.2)' };
}

function fabTriggerStyle(isDark: boolean): React.CSSProperties {
	return isDark
		? { background: 'rgba(111, 179, 242, 0.85)' }
		: { background: 'rgba(80, 158, 227, 0.92)' };
}

function fabSectionTitleColor(isDark: boolean): string {
	return isDark ? 'rgba(255, 255, 255, 0.45)' : 'var(--runtime-control-text-muted)';
}

function fabInfoNameColor(isDark: boolean): string {
	return isDark ? 'rgba(255, 255, 255, 0.92)' : 'inherit';
}

function fabDividerBg(isDark: boolean): string {
	return isDark ? 'rgba(255, 255, 255, 0.08)' : 'var(--runtime-border)';
}

function previewStateCardStyle(isDark: boolean): React.CSSProperties {
	return isDark
		? {
			width: 'min(480px, 100%)',
			padding: 28,
			border: '1px solid rgba(255, 255, 255, 0.12)',
			borderRadius: 30,
			background: 'rgba(15, 22, 36, 0.96)',
			color: 'rgba(255, 255, 255, 0.92)',
			boxShadow: '0 20px 40px rgba(0, 0, 0, 0.4)',
		}
		: {
			width: 'min(480px, 100%)',
			padding: 28,
			border: '1px solid rgba(148, 163, 184, 0.22)',
			borderRadius: 30,
			background: 'rgba(255, 255, 255, 0.96)',
			color: 'rgba(15, 23, 42, 0.92)',
			boxShadow: '0 20px 40px rgba(15, 23, 42, 0.16)',
		};
}

function previewStateMessageColor(isDark: boolean): string {
	return isDark ? 'rgba(255, 255, 255, 0.72)' : 'rgba(71, 85, 105, 0.9)';
}

export default function ScreenPreviewPage() {
	const { id } = useParams<{ id: string }>();
	return <ScreenPreview key={id} id={id} />;
}

function ScreenPreview({ id }: { id?: string }) {
	const navigate = useNavigate();
	const location = useLocation();
	// A copied link opened in a new tab has no previous page ('default' key); go to the list instead.
	const goBack = () => (location.key === 'default' ? navigate('/bi/screens') : navigate(-1));
	const [runtimeParams] = useSearchParams();
	const explicitModeParam = runtimeParams.get('mode');
	const requestMode = explicitModeParam === 'draft' ? 'draft' : explicitModeParam === 'published' ? 'published' : 'preview';
	const [previewMode, setPreviewMode] = useState<'draft' | 'published'>(
		explicitModeParam === 'published' ? 'published' : 'draft',
	);
	const [viewerScope, setViewerScope] = useState<ScreenViewerScope | null>(null);
	const runtimeMeta = useMemo(() => {
		const base = screenRuntimeMetaFor(id);
		if (!base) return undefined;
		return {
			...base,
			accessMode: 'private' as const,
			screenMode: previewMode,
			...(viewerScope ? { viewerScope } : {}),
		};
	}, [id, previewMode, viewerScope]);
	const isEmbedded = runtimeParams.get('embed') === '1';
	const [screen, setScreen] = useState<ScreenConfig | null>(null);
	const runtimeDefinitions = useMemo(() => (screen?.globalVariables ?? []).map((definition) => ({
		...definition,
		defaultValue: runtimeParams.get(`var_${definition.key}`) ?? definition.defaultValue,
	})), [screen?.globalVariables, runtimeParams]);
	const [loading, setLoading] = useState(true);
	const [error, setError] = useState<string | null>(null);
	// Sprint-17/F2 — record a leader-overview visit once the user has stayed
	// on this preview for STAY_MS (3s). enabled=true only after data loads
	// so a quick mis-click on the route doesn't pollute "我常用的大屏".
	useScreenVisitTracker({
		screenId: id,
		title: screen?.name,
		classification: screen?.classification,
		enabled: !loading && !error && screen != null,
	});

	const [scale, setScale] = useState(1);
	const [autoScale, setAutoScale] = useState(1);
	const [manualScale, setManualScale] = useState<number | null>(null);
	const [deviceMode, setDeviceMode] = useState<DeviceMode>('pc');
	const [terminalPreset, setTerminalPreset] = useState<RuntimeTerminalPreset>('auto');
	const [viewportWidth, setViewportWidth] = useState(() => window.innerWidth);
	const forcedDeviceMode = parseForcedDeviceModeFromSearch(location.search);
	const [visibleCount, setVisibleCount] = useState(PREVIEW_BATCH_SIZE);
	const scaleModeParam = useMemo(
		() => parseScaleMode(runtimeParams.get('scaleMode')),
		[runtimeParams],
	);
	const [overrideScaleMode, setOverrideScaleMode] = useState<ScaleMode | null>(null);
	const defaultScaleMode = isEmbedded || explicitModeParam === 'published' ? screen?.scaleMode : 'stretch';
	const effectiveScaleMode = overrideScaleMode ?? resolveEffectiveScaleMode(scaleModeParam, defaultScaleMode);
	const initialVisibilityById = useMemo(() => buildInitialVisibilityMap(screen), [screen]);
	const [fabOpen, setFabOpen] = useState(false);
	const [fabNearCorner, setFabNearCorner] = useState(false);
	const scrollContainerRef = useRef<HTMLDivElement | null>(null);
	const fabRef = useRef<HTMLDivElement | null>(null);
	const fabTriggerRef = useRef<HTMLButtonElement | null>(null);

	useEffect(() => {
		if (!id) {
			setError('未找到大屏ID');
			setLoading(false);
			return;
		}

		let cancelled = false;
		setLoading(true);
		setError(null);
		(async () => {
			try {
				const data = await analyticsApi.getScreen(id, {
					mode: requestMode,
					fallbackDraft: explicitModeParam !== 'published',
				});
				if (cancelled) return;
				const actualMode: 'draft' | 'published' =
					data.sourceMode === 'published' || explicitModeParam === 'published' ? 'published' : 'draft';
				let resolvedScope: ScreenViewerScope | null = data.viewerScope ?? null;
				if (actualMode === 'published' && !resolvedScope && typeof analyticsApi.getScreenViewerScope === 'function') {
					resolvedScope = await analyticsApi.getScreenViewerScope(id);
				}
				if (cancelled) return;
				if (actualMode === 'published' && resolvedScope?.scope === 'NONE') {
					setError('当前账号在此大屏无可用部门数据范围，请联系管理员授权');
					setLoading(false);
					return;
				}
				const normalized = normalizeScreenConfig(data, { id: data.id });
				if (normalized.warnings.length > 0) {
					console.warn('[screen-spec] normalized with warnings:', normalized.warnings);
				}
				setPreviewMode(actualMode);
				setViewerScope(resolvedScope);
				setScreen(normalized.config);
				setLoading(false);
			} catch (err) {
				if (cancelled) return;
				if (err instanceof HttpError && err.status === 401 && err.code === 'SEC_AUTH_CONTEXT_STALE') {
					setError('登录态部门或角色已变更，请重新登录后再查看此大屏');
				} else if (err instanceof HttpError && err.status === 403) {
					setError('当前账号无权查看此大屏');
				} else {
					console.error('Failed to load screen:', err);
					setError('加载大屏失败');
				}
				setLoading(false);
			}
		})();

		return () => {
			cancelled = true;
		};
	}, [explicitModeParam, id, requestMode]);

	// Multi-page carousel support
	const carousel = useScreenCarousel(screen?.pages, screen?.components || [], screen?.carouselConfig);
	const components = carousel.currentPageComponents;
	const handleDrillViewChange = useCallback((viewId: string | null) => {
		const pages = screen?.pages ?? [];
		const targetIndex = viewId === null ? 0 : pages.findIndex((page) => page.id === viewId);
		if (targetIndex >= 0) carousel.goToPage(targetIndex);
	}, [carousel.goToPage, screen?.pages]);
	const handlePageSwitch = useCallback((pageId: string) => {
		const pages = screen?.pages ?? [];
		const targetIndex = pages.findIndex((page) => page.id === pageId || page.name === pageId);
		if (targetIndex >= 0) carousel.goToPage(targetIndex);
	}, [carousel.goToPage, screen?.pages]);

	const componentMap = useMemo(() => buildComponentMap(components), [components]);

	const effectiveDeviceMode: DeviceMode =
		terminalPreset === 'tablet' ? 'tablet' : terminalPreset === 'mobile' ? 'mobile' : terminalPreset === 'auto' ? deviceMode : 'pc';

	const deviceSortedComponents = useMemo(
		() => components
			.filter((c) => isVisibleForDevice(c, effectiveDeviceMode))
			.sort((a, b) => a.zIndex - b.zIndex),
		[components, effectiveDeviceMode],
	);

	const visibleSortedComponents = useMemo(
		() => deviceSortedComponents
			.filter((c) => c.visible && isComponentEffectivelyVisible(c, componentMap)),
		[componentMap, deviceSortedComponents],
	);
	const responsiveLayout = useMemo(() => screen ? projectResponsiveCanvas(
		screen, deviceSortedComponents, effectiveDeviceMode,
		terminalPreset === 'auto' && !forcedDeviceMode ? viewportWidth : PREVIEW_DEVICE_WIDTHS[effectiveDeviceMode],
	) : undefined, [screen, deviceSortedComponents, effectiveDeviceMode, terminalPreset, forcedDeviceMode, viewportWidth]);
	const isResponsive = Boolean(responsiveLayout);
	const renderedComponents = responsiveLayout?.components ?? deviceSortedComponents;

	const contentBounds = useMemo(() => {
		if (responsiveLayout) return { minLeft: 0, minTop: 0, width: responsiveLayout.width, height: responsiveLayout.height };
		const baseWidth = Math.max(1, screen?.width || 1920);
		const baseHeight = Math.max(1, screen?.height || 1080);
		let minLeft = 0;
		let minTop = 0;
		let maxRight = baseWidth;
		let maxBottom = baseHeight;
		for (const component of visibleSortedComponents) {
			const left = Number(component.x) || 0;
			const top = Number(component.y) || 0;
			const right = left + Math.max(0, Number(component.width) || 0);
			const bottom = top + Math.max(0, Number(component.height) || 0);
			if (left < minLeft) minLeft = left;
			if (top < minTop) minTop = top;
			if (right > maxRight) maxRight = right;
			if (bottom > maxBottom) maxBottom = bottom;
		}
		return {
			minLeft,
			minTop,
			width: Math.max(1, maxRight - minLeft),
			height: Math.max(1, maxBottom - minTop),
		};
	}, [screen, visibleSortedComponents, responsiveLayout]);

	const computeScale = useCallback(() => {
		if (!screen) return;
		const viewport = window.visualViewport;
		const vw = viewport?.width ?? window.innerWidth;
		const vh = viewport?.height ?? window.innerHeight;
		if (isResponsive) setViewportWidth(Math.floor(Math.min(vw, scrollContainerRef.current?.clientWidth || vw)));
		const nextMode = isResponsive && forcedDeviceMode ? forcedDeviceMode : resolveDeviceModeByViewport(vw);
		setDeviceMode(nextMode);
		const nextAutoScale = isResponsive ? 1 : resolveRuntimeScale({
			viewportWidth: vw,
			viewportHeight: vh,
			screenWidth: contentBounds.width,
			screenHeight: contentBounds.height,
			fullscreen: true,
			allowUpscale: true,
		}).scale;
		setAutoScale(nextAutoScale);
		if (manualScale === null) {
			setScale(nextAutoScale);
		}
	}, [manualScale, screen, contentBounds, isResponsive, forcedDeviceMode]);

	useEffect(() => {
		computeScale();
		window.addEventListener('resize', computeScale);
		return () => window.removeEventListener('resize', computeScale);
	}, [computeScale]);

	useEffect(() => {
		if (!renderedComponents.length) {
			setVisibleCount(PREVIEW_BATCH_SIZE);
			return;
		}

		setVisibleCount(Math.min(PREVIEW_BATCH_SIZE, renderedComponents.length));

		if (renderedComponents.length <= PREVIEW_BATCH_SIZE) {
			return;
		}

		let cancelled = false;
		const loadNextBatch = () => {
			if (cancelled) return;
			setVisibleCount((prev) => {
				const next = Math.min(prev + PREVIEW_BATCH_SIZE, renderedComponents.length);
				return next;
			});
		};

		const timer = window.setInterval(() => {
			if (cancelled) return;
			setVisibleCount((prev) => {
				if (prev >= renderedComponents.length) {
					window.clearInterval(timer);
					return prev;
				}
				return Math.min(prev + PREVIEW_BATCH_SIZE, renderedComponents.length);
			});
		}, 30);

		requestAnimationFrame(loadNextBatch);

		return () => {
			cancelled = true;
			window.clearInterval(timer);
		};
	}, [renderedComponents]);

	const clampScale = (value: number) => Math.max(0.2, Math.min(2, value));
	const setFitScale = useCallback(() => {
		setManualScale(null);
		setOverrideScaleMode('fit');
		setScale(autoScale);
	}, [autoScale]);
	const handleSelectScaleMode = useCallback((nextMode: ScaleMode) => {
		setManualScale(null);
		setOverrideScaleMode(nextMode);
		if (nextMode === 'fit') {
			setScale(autoScale);
		}
	}, [autoScale]);
	const handleSelectTerminalPreset = useCallback((preset: RuntimeTerminalPreset) => {
		setTerminalPreset(preset);
		setManualScale(null);
		if (preset === 'auto') {
			setOverrideScaleMode(null);
		} else if (preset === 'tv') {
			setOverrideScaleMode('fill');
		} else if (preset === 'ultrawide') {
			setOverrideScaleMode('stretch');
		} else {
			setOverrideScaleMode('fit');
			setScale(autoScale);
		}
	}, [autoScale]);
	const handleAdapterScaleChange = useCallback(({ scaleX, scaleY }: { scaleX: number; scaleY: number }) => {
		const next = Math.min(scaleX, scaleY);
		if (Number.isFinite(next) && next > 0) {
			setScale(next);
		}
	}, []);
	const setAbsoluteScale = useCallback((value: number) => {
		const next = clampScale(value);
		setManualScale(next);
		setScale(next);
	}, []);
	const adjustScale = useCallback((delta: number) => {
		const base = manualScale === null ? scale : manualScale;
		setAbsoluteScale(base + delta);
	}, [manualScale, scale, setAbsoluteScale]);

	useEffect(() => {
		const node = scrollContainerRef.current;
		if (!node) return;
		const handleWheel = (event: WheelEvent) => {
			if (!event.ctrlKey && !event.metaKey) {
				return;
			}
			event.preventDefault();
			const direction = event.deltaY > 0 ? -1 : 1;
			adjustScale(direction * 0.05);
		};
		node.addEventListener('wheel', handleWheel, { passive: false });
		return () => {
			node.removeEventListener('wheel', handleWheel);
		};
	}, [adjustScale]);

	useEffect(() => {
		const isTypingTarget = (target: EventTarget | null): boolean => {
			const node = target as HTMLElement | null;
			if (!node) return false;
			const tag = node.tagName;
			if (tag === 'INPUT' || tag === 'TEXTAREA' || tag === 'SELECT') return true;
			return node.isContentEditable;
		};
		const handleKeyDown = (event: KeyboardEvent) => {
			if (event.ctrlKey || event.metaKey || event.altKey) return;
			if (isTypingTarget(event.target)) return;
			const key = event.key;
			if (key === '0') {
				event.preventDefault();
				setAbsoluteScale(1);
				return;
			}
			if (key.toLowerCase() === 'f') {
				event.preventDefault();
				setFitScale();
				return;
			}
			if (key === '+' || key === '=' || key === 'NumpadAdd') {
				event.preventDefault();
				adjustScale(0.1);
				return;
			}
			if (key === '-' || key === '_' || key === 'NumpadSubtract') {
				event.preventDefault();
				adjustScale(-0.1);
			}
		};
		window.addEventListener('keydown', handleKeyDown);
		return () => window.removeEventListener('keydown', handleKeyDown);
	}, [adjustScale, setAbsoluteScale, setFitScale]);

	// Close FAB panel on click outside
	useEffect(() => {
		if (!fabOpen) return;
		const handleClick = (e: MouseEvent) => {
			if (fabRef.current && !fabRef.current.contains(e.target as Node)) {
				setFabOpen(false);
			}
		};
		document.addEventListener('mousedown', handleClick);
		return () => document.removeEventListener('mousedown', handleClick);
	}, [fabOpen]);

	// The fixed canvas uses ScaleAdapter for automatic sizing. Manual zoom remains proportional.
	const runtimeCanvasScaleStyle = useMemo(
		() => resolveRuntimeCanvasScaleStyle(scale, components),
		[scale, components],
	);

	const canvasRef = useRef<HTMLDivElement>(null);
	const rawTheme = (!loading && !error && screen) ? (screen as { theme?: string }).theme as ScreenTheme | undefined : undefined;
	const screenTheme = resolveScreenTheme(rawTheme, screen?.backgroundColor);
	const screenFontFamily = resolveScreenFontFamily(screen?.fontFamily ?? screen?.customTheme?.fontFamily);
	useScreenFontFaces();

	// Inject CSS Variables for theme — ensures theme switching takes effect immediately
	useEffect(() => {
		if (canvasRef.current) {
			applyThemeCssVariables(canvasRef.current, screenTheme, screen?.customTheme);
			canvasRef.current.style.setProperty('--screen-font-family', screenFontFamily);
		}
	}, [screen, loading, error, manualScale, screenTheme, screen?.customTheme, screenFontFamily]);

	const isDark = screenTheme !== 'glacier';

	// ── Early returns MUST be after all hooks ──
	if (loading) {
		return (
			<div
				className="fixed inset-0 overflow-hidden p-0 box-border"
				style={{ ...themeVars(isDark), background: themeBg(isDark), color: themeColor(isDark) }}
			>
				<div className="fixed inset-0 flex items-center justify-center p-6">
					<div
						data-testid="screen-preview-state-card"
						aria-live="polite"
						aria-busy="true"
						className="text-center"
						style={previewStateCardStyle(isDark)}
					>
						<h1 className="mb-2.5 text-[26px] font-bold tracking-tight" style={{ letterSpacing: '-0.04em' }}>正在加载预览</h1>
						<p className="m-0" style={{ color: previewStateMessageColor(isDark), lineHeight: 1.7 }}>正在准备大屏画布和设备适配信息。</p>
					</div>
				</div>
			</div>
		);
	}

	if (error || !screen) {
		return (
			<div
				className="fixed inset-0 overflow-hidden p-0 box-border"
				style={{ ...themeVars(isDark), background: themeBg(isDark), color: themeColor(isDark) }}
			>
				<div className="fixed inset-0 flex items-center justify-center p-6">
					<div
						data-testid="screen-preview-state-card"
						role="alert"
						className="text-center"
						style={previewStateCardStyle(isDark)}
					>
						{error === '当前账号无权查看此大屏' ? (
							<>
								<h1 className="mb-4 text-[26px] font-bold">{error}</h1>
								<button type="button" className="inline-block rounded border px-4 py-2 cursor-pointer" onClick={goBack}>返回</button>
							</>
						) : (
							<>
								<h1 className="mb-2.5 text-[26px] font-bold tracking-tight" style={{ letterSpacing: '-0.04em' }}>预览不可用</h1>
								<p className="m-0" style={{ color: previewStateMessageColor(isDark), lineHeight: 1.7 }}>{error || '未找到大屏'}</p>
							</>
						)}
					</div>
				</div>
			</div>
		);
	}

	const screenWidth = contentBounds.width;
	const screenHeight = contentBounds.height;
	const stageWidth = Math.max(1, screenWidth * scale);
	const stageHeight = Math.max(1, screenHeight * scale);
	const scalePercent = Math.round(scale * 100);
	const preferZoomForUniform = hasInteractiveRuntimeFilters(components);

	const renderCanvas = (extraStyle?: React.CSSProperties) => (
		<div
			ref={canvasRef}
			className="relative overflow-hidden origin-top-left"
			data-layout={isResponsive ? 'responsive' : undefined}
			style={{
				width: screenWidth,
				height: screenHeight,
				backgroundColor: carousel.currentPageBgColor || screen.backgroundColor || '#1e1f26',
				backgroundImage: safeCssBackgroundUrl(carousel.currentPageBgImage || screen.backgroundImage),
				backgroundSize: 'cover',
				backgroundPosition: 'center',
				backgroundRepeat: 'no-repeat',
				fontFamily: screenFontFamily,
				...extraStyle,
			}}
		>
			{renderedComponents
				.slice(0, visibleCount)
				.map((component) => (
					<RuntimeVisibilityGate key={component.id} component={component} componentMap={componentMap}>
					<div
						key={component.id}
						data-component-id={component.id}
						data-component-name={component.name}
						data-component-type={component.type}
						style={{
							position: 'absolute',
							left: component.x - contentBounds.minLeft,
							top: component.y - contentBounds.minTop,
							width: component.width,
							height: component.height,
							zIndex: component.zIndex,
							fontFamily: screenFontFamily,
							...resolveEntryAnimationStyle(component.config),
							...resolveComponentAppearanceStyle(component.config),
						}}
					>
						<ComponentRenderer
							component={component}
							mode="preview"
							theme={screenTheme}
							customTheme={screen.customTheme}
							fontFamily={screenFontFamily}
						/>
					</div>
					</RuntimeVisibilityGate>
				))}

			{visibleCount < renderedComponents.length && (
				<div
					className="absolute right-3.5 bottom-3.5 z-[1000] inline-flex items-center rounded-full text-xs font-semibold"
					style={{
						minHeight: 34,
						padding: '0 12px',
						border: '1px solid rgba(148, 163, 184, 0.18)',
						background: isDark ? 'rgba(22, 32, 50, 0.88)' : 'rgba(255, 255, 255, 0.88)',
						color: isDark ? 'rgba(255, 255, 255, 0.7)' : 'var(--runtime-control-text-muted)',
						borderColor: isDark ? 'rgba(255, 255, 255, 0.1)' : 'rgba(148, 163, 184, 0.18)',
					}}
				>
					组件加载中 {visibleCount}/{renderedComponents.length}
				</div>
			)}
		</div>
	);

	return (
		<ScreenRuntimeProvider
			definitions={runtimeDefinitions}
			runtimeMeta={runtimeMeta}
			initialVisibilityById={initialVisibilityById}
			onDrillViewChange={handleDrillViewChange}
			onPageSwitch={handlePageSwitch}
		>
		<SharedStoreProvider>
		<div
			data-testid="analytics-screen-preview"
			className="fixed inset-0 overflow-hidden p-0 box-border"
			style={{ ...themeVars(isDark), background: themeBg(isDark), color: themeColor(isDark) }}
			onPointerMove={(event) => {
				if (isEmbedded || event.pointerType === 'touch') return;
				const nearCorner = event.clientX >= window.innerWidth - 96 && event.clientY >= window.innerHeight - 96;
				if (fabNearCorner !== nearCorner) setFabNearCorner(nearCorner);
			}}
			onPointerLeave={() => setFabNearCorner(false)}
		>
			<div ref={scrollContainerRef} className="w-full h-full overflow-auto" style={isResponsive ? { overflowY: 'scroll' } : undefined}>
				{manualScale === null && !isResponsive ? (
				<ScaleAdapter
					designWidth={screenWidth}
					designHeight={screenHeight}
					mode={effectiveScaleMode}
					preferZoomForUniform={preferZoomForUniform}
					onScaleChange={handleAdapterScaleChange}
					className="min-w-full min-h-full flex items-center justify-center p-0 box-border"
				>
					{renderCanvas()}
				</ScaleAdapter>
				) : (
				<div className="min-w-full min-h-full flex items-center justify-center p-0 box-border">
					<div className="relative flex-none" style={{ width: stageWidth, height: stageHeight }}>
						<div className="relative w-full h-full overflow-hidden">
							{renderCanvas(runtimeCanvasScaleStyle)}
						</div>
					</div>
				</div>
				)}
				{/* Carousel page indicator */}
				{carousel.pageCount > 1 && (
					<div
						data-testid="screen-preview-pager"
						role="navigation"
						aria-label="大屏页面切换"
						className="fixed bottom-[18px] left-1/2 z-[10990] flex items-center gap-2.5 rounded-full backdrop-blur-[16px]"
						style={{
							minHeight: 50,
							padding: '8px 12px',
							border: '1px solid var(--runtime-border)',
							background: 'var(--runtime-control-bg)',
							color: 'var(--runtime-control-text)',
							boxShadow: 'var(--runtime-control-shadow)',
							transform: 'translateX(-50%)',
						}}
					>
						<button type="button" onClick={carousel.prevPage} className="runtime-control-btn screen-runtime__pager-nav">&#8249;</button>
						{Array.from({ length: carousel.pageCount }, (_, i) => (
							<button
								key={i}
								type="button"
								onClick={() => carousel.goToPage(i)}
								className={`runtime-control-btn screen-runtime__pager-dot ${i === carousel.pageIndex ? 'is-active' : ''}`}
								title={`第 ${i + 1} 页`}
							/>
						))}
						<button type="button" onClick={carousel.nextPage} className="runtime-control-btn screen-runtime__pager-nav">&#8250;</button>
						<button
							type="button"
							onClick={carousel.togglePlay}
							className="runtime-control-btn screen-runtime__pager-play"
							title={carousel.isPlaying ? '暂停自动轮播' : '开始自动轮播'}
						>
							<svg width="14" height="14" viewBox="0 0 16 16" fill="currentColor">
								{carousel.isPlaying
									? <><rect x="3" y="2" width="4" height="12" rx="1" /><rect x="9" y="2" width="4" height="12" rx="1" /></>
									: <path d="M4 2l10 6-10 6V2z" />
								}
							</svg>
						</button>
					</div>
				)}
				<RuntimeActionPanel />
			</div>

			{/* Floating controls FAB */}
			{!isEmbedded && (
				<div
					ref={fabRef}
					className="screen-preview-controls fixed bottom-6 right-6 z-[11000]"
					data-revealed={fabNearCorner || fabOpen}
					onPointerLeave={(event) => {
						if (event.pointerType !== 'touch' && !event.currentTarget.querySelector(':focus-visible')) {
							setFabOpen(false);
						}
					}}
					onKeyDown={(event) => {
						if (event.key === 'Escape' && fabOpen) {
							setFabOpen(false);
							fabTriggerRef.current?.focus();
						}
					}}
				>
				<button
					ref={fabTriggerRef}
					type="button"
					className="flex items-center justify-center w-12 h-12 border-none rounded-full text-white text-[22px] cursor-pointer transition-[background,transform,opacity] duration-200"
					style={{
						...fabTriggerStyle(isDark),
						boxShadow: '0 8px 24px rgba(15, 23, 42, 0.25)',
					}}
					onClick={() => setFabOpen((prev) => !prev)}
					aria-label="预览控制面板"
					aria-expanded={fabOpen}
					aria-controls={fabOpen ? 'screen-preview-control-panel' : undefined}
					title="预览控制面板"
				>
					&#9881;
				</button>
				{fabOpen && (
					<div
						id="screen-preview-control-panel"
						className="absolute bottom-full right-0 w-[300px] overflow-y-auto p-4 rounded-2xl backdrop-blur-[16px] grid gap-3"
						style={{
							maxHeight: 'min(80vh, 520px)',
							border: '1px solid',
							...fabPanelStyle(isDark),
						}}
					>
						<div>
							<div
								className="text-[11px] font-bold uppercase tracking-wide mb-1.5"
								style={{ letterSpacing: '0.06em', color: fabSectionTitleColor(isDark) }}
							>
								屏幕信息
							</div>
							<div
								className="text-[15px] font-semibold leading-snug mb-1.5"
								style={{ color: fabInfoNameColor(isDark) }}
							>
								{screen.name || '未命名大屏'}
							</div>
							<div className="flex flex-wrap gap-1.5">
								<span
									className="inline-flex items-center rounded-full text-xs font-semibold"
									style={{ minHeight: 34, padding: '0 12px', border: '1px solid', ...badgeStyle(isDark, 'info') }}
								>
									{previewMode === 'published' ? 'Published' : 'Draft preview'}
								</span>
								{viewerScope ? (
									<ViewerScopeBadge
										viewerScope={viewerScope}
										className="inline-flex items-center rounded-full text-xs font-semibold"
										style={{ minHeight: 34, padding: '0 12px', border: '1px solid', ...badgeStyle(isDark, 'info') }}
									/>
								) : null}
								<span
									className="inline-flex items-center rounded-full text-xs font-semibold"
									style={{ minHeight: 34, padding: '0 12px', border: '1px solid', ...badgeStyle(isDark) }}
								>
									{screenWidth} &times; {screenHeight}
								</span>
								<span
									className="inline-flex items-center rounded-full text-xs font-semibold"
									style={{ minHeight: 34, padding: '0 12px', border: '1px solid', ...badgeStyle(isDark) }}
								>
									{visibleSortedComponents.length} 组件
								</span>
								{carousel.pageCount > 1 ? (
									<span
										className="inline-flex items-center rounded-full text-xs font-semibold"
										style={{ minHeight: 34, padding: '0 12px', border: '1px solid', ...badgeStyle(isDark) }}
									>
										{carousel.pageIndex + 1}/{carousel.pageCount} 页
									</span>
								) : null}
							</div>
						</div>
						<div className="h-px" style={{ background: fabDividerBg(isDark) }} />
						<div>
							<div
								className="text-[11px] font-bold uppercase tracking-wide mb-1.5"
								style={{ letterSpacing: '0.06em', color: fabSectionTitleColor(isDark) }}
							>
								缩放
							</div>
							<PreviewScaleControl
								scalePercent={scalePercent}
								scaleMode={manualScale === null ? effectiveScaleMode : 'manual'}
								onSelectScaleMode={handleSelectScaleMode}
								deviceMode={effectiveDeviceMode}
								terminalPreset={terminalPreset}
								onSelectTerminalPreset={handleSelectTerminalPreset}
								onFit={setFitScale}
								onReset100={() => setAbsoluteScale(1)}
								onZoomOut={() => adjustScale(-0.1)}
								onZoomIn={() => adjustScale(0.1)}
								onSetScalePercent={(percent) => {
									const safePercent = Number.isFinite(percent) ? Math.max(20, Math.min(200, Math.round(percent))) : 100;
									setAbsoluteScale(safePercent / 100);
								}}
							/>
						</div>
						{deviceSortedComponents.some((comp) => (comp.actions ?? []).some((act) => act?.trigger === 'timer')) && (
							<>
								<div className="h-px" style={{ background: fabDividerBg(isDark) }} />
								<div>
									<div
										className="text-[11px] font-bold uppercase tracking-wide mb-1.5"
										style={{ letterSpacing: '0.06em', color: fabSectionTitleColor(isDark) }}
									>
										定时交互控制
									</div>
									<RuntimeTimerControl isDark={isDark} />
								</div>
							</>
						)}
						{runtimeDefinitions.length > 0 && (
							<>
								<div className="h-px" style={{ background: fabDividerBg(isDark) }} />
								<div>
									<div
										className="text-[11px] font-bold uppercase tracking-wide mb-1.5"
										style={{ letterSpacing: '0.06em', color: fabSectionTitleColor(isDark) }}
									>
										运行时变量
									</div>
									<GlobalVariablePanel />
								</div>
							</>
						)}
					</div>
				)}
				</div>
			)}
		</div>
		</SharedStoreProvider>
		</ScreenRuntimeProvider>
	);
}
