import { lazy, Suspense } from "react";
import { FieldMappingPanel, isMappable } from "../FieldMappingPanel";
import type { FieldMapping, ScreenComponent, ScreenConfig } from "../../types";
import { resolveBoundTableData } from "../../renderers/shared/tableUtils";
import { CardSourceColumnBindingsEditor } from "./CardSourceColumnBindingsEditor";
import type { ColumnEntry } from "./types";

const ComponentRenderer = lazy(() => import("../ComponentRenderer").then(module => ({ default: module.ComponentRenderer })));

export type StaticDataPreviewStyle = Pick<ScreenConfig, "theme" | "customTheme" | "fontFamily">;

export function StaticDataReviewPanel({ component, headers, rows, style, nativeTable, onConfig }: {
	component: ScreenComponent;
	headers: string[];
	rows: string[][];
	style?: StaticDataPreviewStyle;
	nativeTable: boolean;
	onConfig: (patch: Record<string, unknown>) => void;
}) {
	const sourceCols = [...new Set(headers.filter(Boolean))].map(name => ({ name, displayName: name }));
	const { config } = component;
	const width = Math.max(1, Math.min(component.width, 320));
	const height = Math.max(1, Math.min(component.height, 220));
	const sample: ScreenComponent = {
		...component, width, height, id: `${component.id}:static-preview`,
		config: { ...config, header: headers, data: rows, exports: undefined, ...(nativeTable ? { _sourceColumns: undefined } : {}) },
		dataSource: { type: "static" }, actions: undefined, interaction: undefined, drillDown: undefined,
	};
	const { columnMeta } = nativeTable ? resolveBoundTableData(sample.config) : { columnMeta: [] };
	const rawColumns = config.columns;
	const columns = Array.isArray(rawColumns) ? columnMeta.map((column, index): ColumnEntry => ({
		...rawColumns[index] as ColumnEntry,
		source: /^\d+$/.test(column.key) ? headers[Number(column.key)] || column.key : column.key,
		alias: column.title,
	})) : undefined;

	return <aside className="static-data-review min-w-0 space-y-3" aria-label="字段匹配与预览">
		<section className="rounded border border-border-default p-2">
			<h4 className="mb-2 mt-0 text-xs font-semibold">组件预览</h4>
			<div style={{ width, height, maxWidth: "100%", overflow: "auto" }}>
				<Suspense fallback={<span className="text-xs text-text-muted">正在加载预览…</span>}>
					<ComponentRenderer component={sample} mode="designer" {...style} />
				</Suspense>
			</div>
		</section>
		{nativeTable ? <CardSourceColumnBindingsEditor title="显示列与源字段" sourceCols={sourceCols} columns={columns}
			defaultAlign="left" onColumnsChange={next => onConfig({ columns: next })} /> : isMappable(component.type) ? (
			<section aria-label="字段匹配">
				<h4 className="mb-2 mt-0 text-xs font-semibold">字段匹配</h4>
				<FieldMappingPanel componentType={component.type} sourceColumns={sourceCols}
					mapping={(config._fieldMapping as FieldMapping | undefined) ?? {}}
					onChange={mapping => onConfig({ _fieldMapping: mapping, _useFieldMapping: true })} />
			</section>
		) : null}
	</aside>;
}
