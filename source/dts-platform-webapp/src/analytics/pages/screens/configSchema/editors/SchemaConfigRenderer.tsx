import React, { useMemo } from 'react';
import { Collapse } from 'antd';

import type { ComponentConfigSchema, ConfigField, ConfigGroup } from '../types';
import { STANDARD_GROUPS } from '../types';
import type { ScreenThemeTokens } from '../../screenThemes';
import { getThemeTokens } from '../../screenThemes';
import type { ScreenCustomTheme, ScreenTheme } from '../../types';

import FieldEditor from './FieldEditor';
import ColorArrayEditor from './ColorArrayEditor';
import AxisConfigEditor from './AxisConfigEditor';
import LegendConfigEditor from './LegendConfigEditor';
import ColumnStyleEditor from './ColumnStyleEditor';
import { resolveColumnStyleSourceColumns } from './columnStyleSourceColumns';
import { GanttDetailFieldsEditor } from './GanttDetailFieldsEditor';
import { GanttFieldMapEditor } from './GanttFieldMapEditor';

import type { AxisConfigValue } from './AxisConfigEditor';
import type { LegendConfig } from './LegendConfigEditor';
import type { ColumnConfig } from './ColumnStyleEditor';

// ---------------------------------------------------------------------------
// Props
// ---------------------------------------------------------------------------

export interface SchemaConfigRendererProps {
  schema: ComponentConfigSchema;
  config: Record<string, unknown>;
  onChange: (key: string, value: unknown) => void;
  theme?: string;
  customTheme?: ScreenCustomTheme;
  /** 仅渲染指定 group(白名单)。与 hideGroups 互斥。 */
  onlyGroups?: string[];
  /** 排除指定 group(黑名单)。 */
  hideGroups?: string[];
}

// ---------------------------------------------------------------------------
// Helpers
// ---------------------------------------------------------------------------

function resolveNestedValue(obj: Record<string, unknown>, path: string): unknown {
  const parts = path.split('.');
  let cur: unknown = obj;
  for (const p of parts) {
    if (cur == null || typeof cur !== 'object') return undefined;
    cur = (cur as Record<string, unknown>)[p];
  }
  return cur;
}

function resolveTokenValue(tokens: ScreenThemeTokens | undefined, tokenKey: string | undefined): string | undefined {
  if (!tokens || !tokenKey) return undefined;
  const parts = tokenKey.split('.');
  let cur: unknown = tokens;
  for (const p of parts) {
    if (cur == null || typeof cur !== 'object') return undefined;
    cur = (cur as Record<string, unknown>)[p];
  }
  return typeof cur === 'string' ? cur : undefined;
}

// ---------------------------------------------------------------------------
// FieldRow — label + content wrapper for simple fields
// ---------------------------------------------------------------------------

const FieldRow: React.FC<{ label: string; children: React.ReactNode; fullWidth?: boolean }> = ({
  label,
  children,
  fullWidth = false,
}) => {
  if (fullWidth) {
    return (
      <div style={{ display: 'grid', gap: 6, marginBottom: 10 }}>
        <span
          style={{
            fontSize: 12,
            color: 'var(--color-text-secondary)',
            lineHeight: '18px',
          }}
        >
          {label}
        </span>
        <div style={{ width: '100%', minWidth: 0 }}>{children}</div>
      </div>
    );
  }

  return (
    <div style={{ display: 'flex', alignItems: 'flex-start', marginBottom: 8 }}>
      <span
        style={{
          width: 80,
          flexShrink: 0,
          fontSize: 12,
          color: 'var(--color-text-secondary)',
          lineHeight: '28px',
        }}
      >
        {label}
      </span>
      <div style={{ flex: 1, minWidth: 0 }}>{children}</div>
    </div>
  );
};

// ---------------------------------------------------------------------------
// Component
// ---------------------------------------------------------------------------

const SchemaConfigRenderer: React.FC<SchemaConfigRendererProps> = ({ schema, config, onChange, theme, customTheme, onlyGroups, hideGroups }) => {
  const tokens = useMemo(() => getThemeTokens(theme as ScreenTheme, customTheme), [theme, customTheme]);

  const groupFilter = useMemo(() => {
    if (onlyGroups && onlyGroups.length > 0) {
      const allow = new Set(onlyGroups);
      return (g: string) => allow.has(g);
    }
    if (hideGroups && hideGroups.length > 0) {
      const deny = new Set(hideGroups);
      return (g: string) => !deny.has(g);
    }
    return () => true;
  }, [onlyGroups, hideGroups]);

  // Group fields
  const groupOrder: ConfigGroup[] = useMemo(() => {
    let baseGroups: ConfigGroup[];
    if (schema.groups && schema.groups.length > 0) {
      baseGroups = schema.groups.some((g) => g.key === 'data') || !schema.fields.some((f) => f.group === 'data')
        ? schema.groups
        : [...schema.groups, STANDARD_GROUPS.data];
    } else {
      // Derive from STANDARD_GROUPS in insertion order
      const groupKeys = new Set<string>();
      for (const f of schema.fields) {
        groupKeys.add(f.group ?? 'content');
      }
      const result: ConfigGroup[] = [];
      for (const key of Object.keys(STANDARD_GROUPS)) {
        if (groupKeys.has(key)) result.push(STANDARD_GROUPS[key]);
      }
      for (const key of groupKeys) {
        if (!STANDARD_GROUPS[key]) result.push({ key, label: key, defaultOpen: false });
      }
      baseGroups = result;
    }
    return baseGroups.filter((g) => groupFilter(g.key));
  }, [schema, groupFilter]);

  const fieldsByGroup = useMemo(() => {
    const map = new Map<string, ConfigField[]>();
    for (const f of schema.fields) {
      const gk = f.group ?? 'content';
      if (!map.has(gk)) map.set(gk, []);
      map.get(gk)!.push(f);
    }
    return map;
  }, [schema]);

  const renderField = (field: ConfigField) => {
    // showIf check
    if (field.showIf && !field.showIf(config)) return null;

    const val = resolveNestedValue(config, field.key);
    const themeDefault = resolveTokenValue(tokens, field.themeTokenKey);

    // Complex editors
    if (field.type === 'axis-config') {
      const axis = val as AxisConfigValue | undefined;
      return (
        <AxisConfigEditor
          key={field.key}
          value={!Array.isArray(axis) && typeof config.axisFontSize === 'number' ? { labelFontSize: config.axisFontSize, ...axis } : axis}
          onChange={(v) => onChange(field.key, v)}
          label={field.label}
        />
      );
    }

    if (field.type === 'color-array') {
      return (
        <FieldRow key={field.key} label={field.label}>
          <ColorArrayEditor
            value={(val as string[]) ?? []}
            onChange={(v) => onChange(field.key, v)}
          />
        </FieldRow>
      );
    }

    if (field.type === 'legend-config') {
      const position = config.legendPosition;
      const legend: LegendConfig = {
        show: config.legendDisplay === 'show' ? true : config.legendDisplay === 'hide' ? false : undefined,
        position: position === 'top' || position === 'bottom' || position === 'left' || position === 'right' ? position : undefined,
        fontSize: typeof config.legendFontSize === 'number' ? config.legendFontSize : undefined,
        ...(val as LegendConfig | undefined),
      };
      return (
        <FieldRow key={field.key} label={field.label}>
          <LegendConfigEditor
            value={legend}
            onChange={(v) => onChange(field.key, v)}
          />
        </FieldRow>
      );
    }

    if (field.type === 'column-style') {
      // 动态数据源优先消费 ComponentRenderer 回写的 _sourceColumns。
      // 静态表格没有回写列信息时,从 header/data 推导同一份列元数据,让样式 Tab 也能同步和选择列。
      const sourceColumns = resolveColumnStyleSourceColumns(config);
      const defaultWrap = String(config.renderMode ?? '').trim().toLowerCase() === 'scroll'
        ? config.wrapText === true
        : config.wrapText !== false;
      return (
        <FieldRow key={field.key} label={field.label}>
          <ColumnStyleEditor
            value={val as ColumnConfig[] | undefined}
            onChange={(v) => onChange(field.key, v)}
            sourceColumns={sourceColumns}
            defaultWrap={defaultWrap}
          />
        </FieldRow>
      );
    }

    if (field.type === 'gantt-detail-fields') {
      return (
        <FieldRow key={field.key} label={field.label} fullWidth>
          <GanttDetailFieldsEditor config={config} onChange={(v) => onChange(field.key, v)} />
        </FieldRow>
      );
    }

    if (field.type === 'gantt-field-map') {
      return (
        <FieldRow key={field.key} label={field.label} fullWidth>
          <GanttFieldMapEditor config={config} onChange={(v) => onChange(field.key, v)} />
        </FieldRow>
      );
    }

    // Default — FieldEditor
    return (
      <FieldRow key={field.key} label={field.label} fullWidth={field.type === 'image-url'}>
        <FieldEditor
          field={field}
          value={val}
          onChange={(v) => onChange(field.key, v)}
          themeDefault={themeDefault}
        />
      </FieldRow>
    );
  };

  // Build collapse items
  const collapseItems = useMemo(() => {
    const items: { key: string; label: string; children: React.ReactNode }[] = [];
    for (const group of groupOrder) {
      const fields = fieldsByGroup.get(group.key);
      if (!fields || fields.length === 0) continue;
      items.push({
        key: group.key,
        label: group.label,
        children: <div>{fields.map(renderField)}</div>,
      });
    }
    return items;
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [groupOrder, fieldsByGroup, config, tokens]);

  const defaultActiveKey = useMemo(
    () => groupOrder.filter((g) => g.defaultOpen !== false).map((g) => g.key),
    [groupOrder],
  );

  // 2026-05 视觉对齐:用 ghost 模式去掉 Collapse 外层 border + 圆角,
  // 让"图表/外观/布局/行为"等子分组与上方的"组件外观"、"位置与尺寸"等顶级 section
  // 视觉风格一致(深色平铺,不再有"卡片中的卡片"的视觉嵌套感)。
  return (
    <Collapse
      size="small"
      ghost
      bordered={false}
      items={collapseItems}
      defaultActiveKey={defaultActiveKey}
      className="schema-config-collapse"
    />
  );
};

export default SchemaConfigRenderer;
