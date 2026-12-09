import { ArrowDownOutlined, ArrowUpOutlined, DeleteOutlined } from "@ant-design/icons";
import { Button, ColorPicker, Input, InputNumber } from "antd";
import { useEffect, useState } from "react";
import { ANNUAL_GANTT_HEADERS } from "../../renderers/echarts/annualGanttModel";
import {
	ANNUAL_GANTT_LIMITS,
	type AnnualGanttColumn,
	type AnnualGanttSettings,
	readAnnualGanttColor,
	readAnnualGanttSettings,
} from "../../renderers/echarts/annualGanttSettings";

const [PROJECT_FIELD, TASK_FIELD] = ANNUAL_GANTT_HEADERS;
const DEFAULT_COLUMNS: AnnualGanttColumn[] = [{ field: TASK_FIELD }];
const BAR_COLOR_FIELDS = [
	{ key: "implementation", label: "实施条色" },
	{ key: "acceptance", label: "验收条色" },
	{ key: "ongoing", label: "进行中条色" },
] as const;
const SELECT_CLASS = "min-w-0 w-full h-6 px-2 rounded border border-border-default bg-surface-card text-text-primary";

type UpdateSettings = (update: (current: AnnualGanttSettings) => AnnualGanttSettings) => void;

interface AnnualGanttSettingsEditorProps {
	config: Record<string, unknown>;
	onUpdate: UpdateSettings;
}

function ColorSetting({
	label,
	value,
	onChange,
}: {
	label: string;
	value?: string;
	onChange: (color?: string) => void;
}) {
	const [draft, setDraft] = useState(value ?? "");
	const [invalid, setInvalid] = useState(false);
	useEffect(() => {
		setDraft(value ?? "");
		setInvalid(false);
	}, [value]);

	const commit = () => {
		const color = readAnnualGanttColor(draft);
		const invalid = Boolean(draft.trim() && !color);
		setInvalid(invalid);
		if (!invalid && color !== value) onChange(color);
	};

	return (
		<div className="grid gap-1">
			<span className="text-text-secondary break-words">{label}</span>
			<div className="flex items-center gap-1">
				<ColorPicker
					size="small"
					value={value}
					allowClear
					onChangeComplete={(color) => onChange(color.toHexString())}
					onClear={() => onChange(undefined)}
				/>
				<Input
					size="small"
					className="min-w-0 flex-1"
					aria-label={label}
					placeholder="默认色"
					status={invalid ? "error" : undefined}
					value={draft}
					onChange={(event) => {
						setDraft(event.target.value);
						setInvalid(false);
					}}
					onBlur={commit}
					onPressEnter={commit}
				/>
			</div>
			{invalid && (
				<span role="alert" className="text-error">
					请填写十六进制颜色，如 #4B78DE
				</span>
			)}
		</div>
	);
}

function SizeSetting({
	label,
	value,
	min,
	max,
	onChange,
}: {
	label: string;
	value?: number;
	min: number;
	max: number;
	onChange: (value?: number) => void;
}) {
	return (
		<label className="grid gap-1 min-w-0">
			<span className="text-text-secondary">{label}</span>
			<InputNumber
				size="small"
				className="w-full"
				aria-label={label}
				min={min}
				max={max}
				precision={0}
				value={value ?? null}
				placeholder="自动"
				onChange={(next) => onChange(next ?? undefined)}
			/>
		</label>
	);
}

export function AnnualGanttSettingsEditor({ config, onUpdate }: AnnualGanttSettingsEditorProps) {
	const settings = readAnnualGanttSettings(config.annualGantt);
	const collapsible = settings.collapsible === true;
	const headers = Array.isArray(config.header)
		? config.header.map((header) => String(header ?? "").trim())
		: [...ANNUAL_GANTT_HEADERS];
	const fields = Array.from(new Set(headers.filter(Boolean)));
	const columns = settings.columns?.length ? settings.columns : DEFAULT_COLUMNS;
	const unusedFields = fields.filter((field) => !columns.some((column) => column.field === field));
	const extraFields = fields.filter((field) => !(ANNUAL_GANTT_HEADERS as readonly string[]).includes(field));
	const projectIndex = headers.indexOf(PROJECT_FIELD);
	const projectColors = new Map(Object.entries(settings.projectColors ?? {}));
	const projects = new Set<string>();
	if (projectIndex >= 0 && Array.isArray(config.data)) {
		for (const row of config.data) {
			const project = Array.isArray(row) ? String(row[projectIndex] ?? "").trim() : "";
			if (project) projects.add(project);
		}
	}
	for (const project of projectColors.keys()) projects.add(project);

	const update = (patch: Partial<AnnualGanttSettings>) => onUpdate((current) => ({ ...current, ...patch }));
	const updateColumn = (field: string, patch: Partial<AnnualGanttColumn>) =>
		update({ columns: columns.map((column) => (column.field === field ? { ...column, ...patch } : column)) });
	const moveColumn = (index: number, direction: -1 | 1) => {
		const reordered = [...columns];
		const target = index + direction;
		[reordered[index], reordered[target]] = [reordered[target], reordered[index]];
		update({ columns: reordered });
	};

	return (
		<div data-testid="annual-gantt-settings" className="grid gap-4 text-xs">
			<section aria-label="滚动设置" className="grid gap-2">
				<h3 className="font-semibold text-text-primary">滚动设置</h3>
				<label className="grid gap-1 text-text-secondary">
					时间轴宽度
					<select
						aria-label="时间轴宽度"
						className={SELECT_CLASS}
						value={settings.viewMode ?? "fit"}
						onChange={(event) => update({ viewMode: event.target.value === "scroll" ? "scroll" : "fit" })}
					>
						<option value="fit">适应宽度</option>
						<option value="scroll">固定月宽</option>
					</select>
				</label>
				{settings.viewMode === "scroll" && (
					<SizeSetting
						label="月宽"
						min={ANNUAL_GANTT_LIMITS.monthWidth.min}
						max={ANNUAL_GANTT_LIMITS.monthWidth.max}
						value={settings.monthWidth ?? ANNUAL_GANTT_LIMITS.monthWidth.defaultValue}
						onChange={(monthWidth) => update({ monthWidth })}
					/>
				)}
				<div className="grid grid-cols-2 gap-2">
					<SizeSetting
						label="行高"
						{...ANNUAL_GANTT_LIMITS.rowHeight}
						value={settings.rowHeight}
						onChange={(rowHeight) => update({ rowHeight })}
					/>
					<SizeSetting
						label="条高"
						{...ANNUAL_GANTT_LIMITS.barHeight}
						value={settings.barHeight}
						onChange={(barHeight) => update({ barHeight })}
					/>
				</div>
			</section>

			<section aria-label="字号" className="grid gap-2">
				<h3 className="font-semibold text-text-primary">字号（px）</h3>
				<div className="grid grid-cols-2 gap-2">
					<SizeSetting
						label="项目与事项字号"
						{...ANNUAL_GANTT_LIMITS.taskFontSize}
						value={settings.taskFontSize}
						onChange={(taskFontSize) => update({ taskFontSize })}
					/>
					<SizeSetting
						label="月份表头字号"
						{...ANNUAL_GANTT_LIMITS.monthFontSize}
						value={settings.monthFontSize}
						onChange={(monthFontSize) => update({ monthFontSize })}
					/>
				</div>
			</section>

			<section aria-label="左侧列" className="grid gap-2">
				<h3 className="font-semibold text-text-primary">左侧列</h3>
				{columns.map((column, index) => {
					const required = column.field === TASK_FIELD;
					return (
						<div
							key={column.field}
							data-annual-gantt-column={column.field}
							className="grid gap-2 rounded border border-border-default p-2"
						>
							<div className="flex justify-between items-center gap-1">
								<span className="min-w-0 break-words text-text-secondary">{column.field}</span>
								<div className="flex gap-1">
									<Button
										size="small"
										type="text"
										aria-label="上移"
										title="上移"
										icon={<ArrowUpOutlined />}
										disabled={index === 0}
										onClick={() => moveColumn(index, -1)}
									/>
									<Button
										size="small"
										type="text"
										aria-label="下移"
										title="下移"
										icon={<ArrowDownOutlined />}
										disabled={index === columns.length - 1}
										onClick={() => moveColumn(index, 1)}
									/>
									<Button
										size="small"
										type="text"
										aria-label="移除列"
										title="移除列"
										icon={<DeleteOutlined />}
										disabled={required}
										onClick={() => update({ columns: columns.filter((item) => item.field !== column.field) })}
									/>
								</div>
							</div>
							<div className="grid grid-cols-2 gap-2">
								<label className="grid gap-1 min-w-0">
									<span className="text-text-secondary">列标题</span>
									<Input
										key={column.title ?? ""}
										size="small"
										aria-label="列标题"
										defaultValue={column.title}
										placeholder={column.field}
										onBlur={(event) => updateColumn(column.field, { title: event.target.value.trim() || undefined })}
										onPressEnter={(event) => event.currentTarget.blur()}
									/>
								</label>
								<SizeSetting
									label="列宽"
									{...ANNUAL_GANTT_LIMITS.columnWidth}
									value={column.width}
									onChange={(width) => updateColumn(column.field, { width })}
								/>
							</div>
							<label className="flex items-center gap-2">
								<input
									type="checkbox"
									checked={required || !column.hidden}
									disabled={required}
									onChange={(event) => updateColumn(column.field, { hidden: !event.target.checked })}
								/>
								显示此列
							</label>
						</div>
					);
				})}
				<select
					className={SELECT_CLASS}
					aria-label="添加左侧列"
					disabled={unusedFields.length === 0}
					value=""
					onChange={(event) => update({ columns: [...columns, { field: event.target.value }] })}
				>
					<option value="" disabled>
						添加左侧列
					</option>
					{unusedFields.map((field) => (
						<option key={field} value={field}>
							{field}
						</option>
					))}
				</select>
			</section>

			<section aria-label="条形配色" className="grid gap-2">
				<h3 className="font-semibold text-text-primary">条形配色</h3>
				{BAR_COLOR_FIELDS.map(({ key, label }) => (
					<ColorSetting
						key={key}
						label={label}
						value={settings.colors?.[key]}
						onChange={(color) => onUpdate((current) => ({ ...current, colors: { ...current.colors, [key]: color } }))}
					/>
				))}
				<span className="text-text-secondary">阶段颜色留空时沿用项目配色。</span>
				{Array.from(projects, (project) => (
					<ColorSetting
						key={project}
						label={`${project} 项目配色`}
						value={projectColors.get(project)}
						onChange={(color) =>
							onUpdate((current) => {
								const projectColors = { ...current.projectColors };
								if (color) return { ...current, projectColors: { ...projectColors, [project]: color } };
								delete projectColors[project];
								return { ...current, projectColors };
							})
						}
					/>
				))}
			</section>

			<section aria-label="提示与折叠" className="grid gap-2">
				<h3 className="font-semibold text-text-primary">提示与折叠</h3>
				<label className="flex items-center gap-2">
					<input
						type="checkbox"
						checked={collapsible}
						onChange={(event) => update({ collapsible: event.target.checked })}
					/>
					允许折叠
				</label>
				<label className={`flex items-center gap-2${collapsible ? "" : " text-text-secondary"}`}>
					<input
						type="checkbox"
						checked={settings.defaultCollapsed === true}
						disabled={!collapsible}
						onChange={(event) => update({ defaultCollapsed: event.target.checked })}
					/>
					默认全部收起
				</label>
				{extraFields.length > 0 && (
					<fieldset className="grid gap-1">
						<legend className="text-text-secondary mb-1">提示附加字段</legend>
						{extraFields.map((field) => (
							<label className="flex items-center gap-2" key={field}>
								<input
									type="checkbox"
									checked={settings.tooltipFields?.includes(field) === true}
									onChange={(event) => {
										const checked = event.target.checked;
										onUpdate((current) => {
											const fields = current.tooltipFields ?? [];
											return {
												...current,
												tooltipFields: checked ? [...fields, field] : fields.filter((item) => item !== field),
											};
										});
									}}
								/>
								{field}
							</label>
						))}
					</fieldset>
				)}
			</section>
		</div>
	);
}
