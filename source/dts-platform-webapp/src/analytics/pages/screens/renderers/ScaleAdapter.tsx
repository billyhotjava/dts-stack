/**
 * ScaleAdapter — runtime component that scales a fixed-dimension canvas
 * to fit/fill the actual viewport. Used in preview and public pages.
 *
 * Does NOT change the editor's absolute positioning model.
 * Works by wrapping the canvas in a container that applies transform: scale().
 *
 * Chrome 95 compatible (transform: scale supported since Chrome 4).
 */
import { useState, useEffect, useRef, useCallback, type ReactNode } from 'react';
import type { ScreenScaleMode } from '../types';

export type ScaleMode = ScreenScaleMode;

export function parseScaleMode(raw: string | null | undefined): ScaleMode | null {
    const normalized = String(raw ?? '').trim().toLowerCase();
    if (normalized === 'fit' || normalized === 'fill' || normalized === 'stretch') {
        return normalized;
    }
    return null;
}

export function resolveEffectiveScaleMode(
    urlScaleMode: string | null | undefined,
    configScaleMode?: string | null | undefined,
): ScaleMode {
    return parseScaleMode(urlScaleMode) ?? parseScaleMode(configScaleMode) ?? 'fit';
}

interface ScaleAdapterProps {
    /** Design canvas width (default 1920) */
    designWidth: number;
    /** Design canvas height (default 1080) */
    designHeight: number;
    /** Scaling mode */
    mode?: ScaleMode;
    /** Use CSS zoom instead of transform for uniform modes so native controls stay interactive on Chrome 95. */
    preferZoomForUniform?: boolean;
    /** Optional callback fired whenever computed scale changes. */
    onScaleChange?: (scale: { scaleX: number; scaleY: number }) => void;
    /** Children — the canvas content */
    children: ReactNode;
    /** Additional className for the wrapper */
    className?: string;
}

export function computeScale(
    containerW: number,
    containerH: number,
    designW: number,
    designH: number,
    mode: ScaleMode,
): { scaleX: number; scaleY: number } {
    if (containerW <= 0 || containerH <= 0 || designW <= 0 || designH <= 0) {
        return { scaleX: 1, scaleY: 1 };
    }

    const ratioX = containerW / designW;
    const ratioY = containerH / designH;

    switch (mode) {
        case 'fit': {
            // Show full content, may have letterbox
            const s = Math.min(ratioX, ratioY);
            return { scaleX: s, scaleY: s };
        }
        case 'fill': {
            // Fill container, may crop
            const s = Math.max(ratioX, ratioY);
            return { scaleX: s, scaleY: s };
        }
        case 'stretch':
            // Stretch to fill exactly (aspect ratio changes)
            return { scaleX: ratioX, scaleY: ratioY };
        default:
            return { scaleX: 1, scaleY: 1 };
    }
}

export function ScaleAdapter({
    designWidth,
    designHeight,
    mode = 'fit',
    preferZoomForUniform = false,
    onScaleChange,
    children,
    className,
}: ScaleAdapterProps) {
    const containerRef = useRef<HTMLDivElement>(null);
    const onScaleChangeRef = useRef(onScaleChange);
    onScaleChangeRef.current = onScaleChange;
    const [scale, setScale] = useState({ scaleX: 1, scaleY: 1 });

    const updateScale = useCallback(() => {
        const el = containerRef.current;
        if (!el) return;
        const rect = el.getBoundingClientRect();
        const containerW = rect.width > 0 ? rect.width : (typeof window !== 'undefined' ? window.innerWidth : 0);
        const containerH = rect.height > 0 ? rect.height : (typeof window !== 'undefined' ? window.innerHeight : 0);
        const next = computeScale(containerW, containerH, designWidth, designHeight, mode);
        setScale(next);
        onScaleChangeRef.current?.(next);
    }, [designWidth, designHeight, mode]);

    useEffect(() => {
        updateScale();
        let observer: ResizeObserver | null = null;
        if (typeof ResizeObserver !== 'undefined' && containerRef.current) {
            observer = new ResizeObserver(updateScale);
            observer.observe(containerRef.current);
        }
        if (typeof window !== 'undefined') {
            window.addEventListener('resize', updateScale);
        }
        return () => {
            observer?.disconnect();
            if (typeof window !== 'undefined') {
                window.removeEventListener('resize', updateScale);
            }
        };
    }, [updateScale]);

    const useUniformZoom = preferZoomForUniform && mode !== 'stretch' && scale.scaleX === scale.scaleY;

    return (
        <div
            ref={containerRef}
            data-testid="screen-scale-adapter"
            data-scale-mode={mode}
            className={className}
            style={{
                width: '100%',
                height: '100%',
                overflow: 'hidden',
                display: 'flex',
                alignItems: 'center',
                justifyContent: 'center',
            }}
        >
            <div
                data-testid="screen-scale-adapter-stage"
                data-scale-mode={mode}
                data-scale-x={String(scale.scaleX)}
                data-scale-y={String(scale.scaleY)}
                style={{
                    width: designWidth,
                    height: designHeight,
                    ...(useUniformZoom
                        ? { zoom: scale.scaleX }
                        : {
                            transform: `scale(${scale.scaleX}, ${scale.scaleY})`,
                            transformOrigin: 'center center',
                        }),
                    flexShrink: 0,
                }}
            >
                {children}
            </div>
        </div>
    );
}
