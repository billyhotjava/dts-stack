import React, { useMemo } from 'react';

interface WaterLevelProps {
  value?: number;
  wavePercent?: number;
  subtitle?: string;
  shape?: string;
  color?: string[];
  textColor?: string;
  backgroundColor?: string;
  width: number;
  height: number;
}

const WAVE_STYLE: React.CSSProperties = {
  animation: 'waterlevel-wave var(--wl-duration, 3s) linear infinite',
};

export const WaterLevel: React.FC<WaterLevelProps> = ({
  value = 0,
  wavePercent,
  subtitle,
  shape = 'round',
  color,
  textColor,
  backgroundColor,
  width,
  height,
}) => {
  const clamped = Math.max(0, Math.min(100, Number.isFinite(Number(value)) ? Number(value) : 0));
  const effectiveWave = wavePercent !== undefined && Number.isFinite(Number(wavePercent))
    ? Math.max(8, Math.min(92, Number(wavePercent)))
    : clamped;
  const primary = color?.[0] ?? '#409eff';
  const secondary = color?.[1] ?? primary;

  const borderRadius = shape === 'round' ? '50%' : '8px';

  const wavePath = useMemo(() => {
    const w = width * 2;
    const amplitude = 6;
    const waterY = height * (1 - effectiveWave / 100);
    return [
      `M0,${waterY}`,
      `Q${w / 8},${waterY - amplitude} ${w / 4},${waterY}`,
      `Q${w * 3 / 8},${waterY + amplitude} ${w / 2},${waterY}`,
      `Q${w * 5 / 8},${waterY - amplitude} ${w * 3 / 4},${waterY}`,
      `Q${w * 7 / 8},${waterY + amplitude} ${w},${waterY}`,
      `L${w},${height}`,
      `L0,${height}`,
      'Z',
    ].join(' ');
  }, [width, height, effectiveWave]);

  const keyframesId = 'waterlevel-wave';

  return (
    <div
      style={{
        position: 'relative',
        width,
        height,
        borderRadius,
        overflow: 'hidden',
        border: `1px solid ${primary}40`,
        background: backgroundColor || 'rgba(0,0,0,0.1)',
      }}
    >
      <style>{`
        @keyframes ${keyframesId} {
          from { transform: translateX(0); }
          to { transform: translateX(-50%); }
        }
      `}</style>
      <svg
        width={width * 2}
        height={height}
        viewBox={`0 0 ${width * 2} ${height}`}
        style={WAVE_STYLE}
      >
        <defs>
          <linearGradient id="wl-grad" x1="0" y1="0" x2="0" y2="1">
            <stop offset="0%" stopColor={primary} stopOpacity={0.8} />
            <stop offset="100%" stopColor={secondary} stopOpacity={0.5} />
          </linearGradient>
        </defs>
        <path d={wavePath} fill="url(#wl-grad)" />
      </svg>
      <div
        style={{
          position: 'absolute',
          inset: 0,
          display: 'flex',
          flexDirection: 'column',
          alignItems: 'center',
          justifyContent: 'center',
          color: textColor || '#fff',
          fontSize: Math.min(width, height) * 0.19,
          fontWeight: 800,
          textShadow: textColor ? 'none' : '0 1px 4px rgba(0,0,0,0.4)',
          zIndex: 1,
          pointerEvents: 'none',
          lineHeight: 1.2,
        }}
      >
        <span>{clamped}%</span>
        {subtitle ? (
          <span style={{ fontSize: Math.max(11, Math.min(width, height) * 0.105), fontWeight: 600, opacity: 0.78, marginTop: 2 }}>
            {subtitle}
          </span>
        ) : null}
      </div>
    </div>
  );
};
