import { ArrowDownOutlined, ArrowUpOutlined, DeleteOutlined } from "@ant-design/icons";
import { Button, ColorPicker, Input, InputNumber } from "antd";
import { useEffect, useId, useState } from "react";
import {
	ANNUAL_GANTT_DEFAULT_FIELDS,
	ANNUAL_GANTT_LABELS,
	ANNUAL_GANTT_LIMITS,
	type AnnualGanttColumn,
	type AnnualGanttSettings,
	parseAnnualGanttYearMonth,
	readAnnualGanttColor,
	readAnnualGanttSettings,
	resolveAnnualGanttFields,
	resolveAnnualGanttLabels,
} from "../../renderers/echarts/annualGanttSettings";

const BAR_COLOR_FIELDS = [
	{ key: "implementation", label: "实施条色" },
	{ key: "acceptance", label: "验收条色" },
	{ key: "ongoing", label: "进行中条色" },
] as const;
const SURFACE_COLOR_FIELDS = [
	{ key: "text", label: "主文字色" },
	{ key: "secondary", label: "辅助文字色" },
	{ key: "header", label: "表头与分组背景色" },
	{ key: "surface", label: "左列背景色" },
	{ key: "grid", label: "网格线色" },
	{ key: "tooltip", label: "提示背景色" },
	{ key: "tooltipBorder", label: "提示边框色" },
] as const;
const FIELD_BINDINGS = [
	{ key: "project", label: "项目字段" },
	{ key: "task", label: "事项字段" },
	{ key: "start", label: "开始月份字段" },
	{ key: "acceptance", label: "验收或完成月份字段" },
] as const;
const LEGEND_LABEL_FIELDS = [
	{ key: "implementation", label: "实施图例文字" },
	{ key: "acceptance", label: "验收图例文字" },
	{ key: "ongoing", label: "进行中图例文字" },
] as const;
const OTHER_LABEL_FIELDS = [
	{ key: "completed", label: "完成状态文字" },
	{ key: "missingAcceptance", label: "未完成月份文字" },
	{ key: "reportCutoff", label: "统计截至说明文字" },
	{ key: "leftHeader", label: "左侧默认表头" },
	{ key: "project", label: "提示项目名称" },
	{ key: "start", label: "提示开始月份名称" },
	{ key: "acceptanceMonth", label: "提示验收月份名称" },
	{ key: "status", label: "提示状态名称" },
	{ key: "countUnit", label: "数量单位" },
	{ key: "expandAll", label: "展开按钮文字" },
	{ key: "collapseAll", label: "收起按钮文字" },
	{ key: "empty", label: "无数据提示" },
	{ key: "monthSuffix", label: "月份后缀" },
] as const;
const DISPLAY_OPTIONS = [
	{ key: "showReportCutoff", label: "图例显示统计截至月" },
	{ key: "showGroupCounts", label: "显示分组数量" },
	{ key: "showGroupStatus", label: "显示分组状态" },
	{ key: "showTooltip", label: "显示悬停提示" },
	{ key: "showOngoingLabel", label: "显示进行中条内文字" },
	{ key: "showGridLines", label: "显示时间网格线" },
	{ key: "showFoldControls", label: "显示全部折叠按钮" },
	{ key: "freezeColumns", label: "冻结左侧列" },
	{ key: "freezeHeader", label: "冻结顶部表头" },
] as const;
const EXTRA_FONT_FIELDS = [
	{ key: "legendFontSize", label: "图例字号" },
	{ key: "tooltipFontSize", label: "提示字号" },
	{ key: "ongoingFontSize", label: "进行中文字号" },
] as const;
const YEAR_MONTH_FIELDS = [
	{ key: "startYearMonth", label: "显示起始年月", placeholder: "自动" },
	{ key: "endYearMonth", label: "显示结束年月", placeholder: "自动" },
	{ key: "reportYearMonth", label: "统计截至年月", placeholder: "显示结束年月" },
] as const;
const SELECT_CLASS = "min-w-0 w-full h-6 px-2 rounded border border-border-default bg-surface-card text-text-primary";
const SUMMARY_CLASS = "cursor-pointer font-semibold text-text-primary";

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

function TextSetting({
	label,
	value,
	placeholder,
	suggestions,
	validate,
	onChange,
}: {
	label: string;
	value?: string;
	placeholder: string;
	suggestions?: string[];
	validate?: (text: string | undefined) => string | undefined;
	onChange: (value?: string) => void;
}) {
	const listId = useId();
	const [draft, setDraft] = useState<string | null>(null);
	const [error, setError] = useState<string>();
	const hasSuggestions = Boolean(suggestions?.length);
	return (
		<label className="grid gap-1 min-w-0">
			<span className="text-text-secondary">{label}</span>
			<Input
				size="small"
				aria-label={label}
				placeholder={placeholder}
				list={hasSuggestions ? listId : undefined}
				status={error ? "error" : undefined}
				value={draft ?? value ?? ""}
				onChange={(event) => {
					setDraft(event.target.value);
					setError(undefined);
				}}
				onBlur={(event) => {
					const next = event.target.value.trim() || undefined;
					const message = validate?.(next);
					setError(message);
					if (message) return;
					setDraft(null);
					if (next !== value) onChange(next);
				}}
				onPressEnter={(event) => event.currentTarget.blur()}
			/>
			{hasSuggestions && (
				<datalist id={listId}>
					{suggestions?.map((option) => (
						<option key={option} value={option} />
					))}
				</datalist>
			)}
			{error && (
				<span role="alert" className="text-error">
					{error}
				</span>
			)}
		</label>
	);
}

export function AnnualGanttSettingsEditor({ config, onUpdate }: AnnualGanttSettingsEditorProps) {
	const settings = readAnnualGanttSettings(config.annualGantt);
	const collapsible = settings.collapsible === true;
	const crossYear = settings.periodMode === "year-month";
	const bindings = resolveAnnualGanttFields(settings.fields);
	const labelDefaults = resolveAnnualGanttLabels({ acceptance: settings.labels?.acceptance });
	const boundFields = Object.values(bindings);
	const headers = Array.isArray(config.header) ? config.header.map((header) => String(header ?? "").trim()) : [];
	const headerSuggestions = Array.from(new Set(headers.filter(Boolean)));
	const fields = headerSuggestions.length > 0 ? headerSuggestions : boundFields;
	const columns = settings.columns?.length ? settings.columns : [{ field: bindings.task }];
	const unusedFields = fields.filter((field) => !columns.some((column) => column.field === field));
	const extraFields = fields.filter((field) => !boundFields.includes(field) && field !== "状态");
	const projectIndex = headers.indexOf(bindings.project);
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
	const updateColor = (key: keyof NonNullable<AnnualGanttSettings["colors"]>, color?: string) =>
		onUpdate((current) => ({ ...current, colors: { ...current.colors, [key]: color } }));
	const updateBinding = (key: keyof typeof bindings, next?: string) =>
		onUpdate((current) => {
			const fields = { ...current.fields, [key]: next };
			if (key !== "task" || !current.columns) return { ...current, fields };
			const previousTask = resolveAnnualGanttFields(current.fields).task;
			const nextTask = resolveAnnualGanttFields(fields).task;
			const hasNextTask = current.columns.some((column) => column.field === nextTask);
			const columns = current.columns.map((column) => {
				if (column.field === nextTask || (!hasNextTask && column.field === previousTask)) {
					return { ...column, field: nextTask, hidden: undefined };
				}
				return column;
			});
			return { ...current, fields, columns };
		});
	const renderLabel = ({ key, label }: (typeof LEGEND_LABEL_FIELDS | typeof OTHER_LABEL_FIELDS)[number]) => (
		<TextSetting
			key={key}
			label={label}
			value={settings.labels?.[key]}
			placeholder={key === "acceptance" ? ANNUAL_GANTT_LABELS.acceptance : labelDefaults[key]}
			onChange={(next) => onUpdate((current) => ({ ...current, labels: { ...current.labels, [key]: next } }))}
		/>
	);

	return (
		<div data-testid="annual-gantt-settings" className="grid gap-4 text-xs">
			<section aria-label="图例" className="grid gap-2">
				<h3 className="font-semibold text-text-primary">图例</h3>
				<label className="flex items-center gap-2">
					<input
						type="checkbox"
						checked={settings.showLegend !== false}
						onChange={(event) => update({ showLegend: event.target.checked })}
					/>
					显示图例
				</label>
				{LEGEND_LABEL_FIELDS.map(renderLabel)}
				<span className="text-text-secondary">进行中文字也用于条内和状态提示。</span>
			</section>

			<details>
				<summary className={SUMMARY_CLASS}>字段对应</summary>
				<div className="mt-2 grid gap-2">
					{FIELD_BINDINGS.map(({ key, label }) => {
						const used = FIELD_BINDINGS.filter((binding) => binding.key !== key).map(
							(binding) => bindings[binding.key],
						);
						const defaultField = ANNUAL_GANTT_DEFAULT_FIELDS[key];
						return (
							<TextSetting
								key={key}
								label={label}
								value={settings.fields?.[key]}
								placeholder={defaultField}
								suggestions={headerSuggestions.filter((field) => !used.includes(field))}
								validate={(next) =>
									used.includes(next ?? defaultField) ? "该字段已用于其他列，请选择不同的字段。" : undefined
								}
								onChange={(next) => updateBinding(key, next)}
							/>
						);
					})}
					<span className="text-text-secondary">填写数据表中的原始列名。留空时使用默认列名。</span>
				</div>
			</details>

			<details>
				<summary className={SUMMARY_CLASS}>时间范围</summary>
				<div className="mt-2 grid grid-cols-2 gap-2">
					<label className="col-span-2 grid gap-1 text-text-secondary">
						周期模式
						<select
							aria-label="周期模式"
							className={SELECT_CLASS}
							value={crossYear ? "year-month" : "month"}
							onChange={(event) =>
								update({ periodMode: event.target.value === "year-month" ? "year-month" : undefined })
							}
						>
							<option value="month">年度月份</option>
							<option value="year-month">跨年年月</option>
						</select>
					</label>
					{crossYear ? (
						<>
							{YEAR_MONTH_FIELDS.map(({ key, label, placeholder }) => (
								<TextSetting
									key={key}
									label={label}
									placeholder={placeholder}
									value={settings[key]}
									validate={(next) =>
										next && parseAnnualGanttYearMonth(next) === null ? "请按 YYYY-MM 填写有效年月。" : undefined
									}
									onChange={(next) => update({ [key]: next })}
								/>
							))}
							<span className="col-span-2 text-text-secondary">
								事项和时间范围按 YYYY-MM 填写。显示起止年月留空时根据事项确定。
							</span>
						</>
					) : (
						<>
							<SizeSetting
								label="显示起始月"
								min={ANNUAL_GANTT_LIMITS.month.min}
								max={settings.endMonth ?? ANNUAL_GANTT_LIMITS.month.max}
								value={settings.startMonth ?? ANNUAL_GANTT_LIMITS.month.min}
								onChange={(startMonth) => update({ startMonth })}
							/>
							<SizeSetting
								label="显示结束月"
								min={settings.startMonth ?? ANNUAL_GANTT_LIMITS.month.min}
								max={ANNUAL_GANTT_LIMITS.month.max}
								value={settings.endMonth ?? ANNUAL_GANTT_LIMITS.month.max}
								onChange={(endMonth) => update({ endMonth })}
							/>
							<SizeSetting
								label="统计截至月"
								{...ANNUAL_GANTT_LIMITS.month}
								value={settings.reportMonth ?? ANNUAL_GANTT_LIMITS.month.max}
								onChange={(reportMonth) => update({ reportMonth })}
							/>
						</>
					)}
					<span className="col-span-2 text-text-secondary">显示范围决定可见月份，统计截至月决定进行中条的终点。</span>
				</div>
			</details>

			<details>
				<summary className={SUMMARY_CLASS}>显示文字</summary>
				<div className="mt-2 grid gap-2">
					{OTHER_LABEL_FIELDS.filter(({ key }) => !crossYear || key !== "monthSuffix").map(renderLabel)}
				</div>
			</details>

			<details>
				<summary className={SUMMARY_CLASS}>显示控制</summary>
				<div className="mt-2 grid gap-2">
					{DISPLAY_OPTIONS.map(({ key, label }) => (
						<label key={key} className="flex items-center gap-2">
							<input
								type="checkbox"
								checked={settings[key] !== false}
								onChange={(event) => update({ [key]: event.target.checked })}
							/>
							{label}
						</label>
					))}
				</div>
			</details>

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
					{EXTRA_FONT_FIELDS.map(({ key, label }) => (
						<SizeSetting
							key={key}
							label={label}
							{...ANNUAL_GANTT_LIMITS[key]}
							value={settings[key]}
							onChange={(size) => update({ [key]: size })}
						/>
					))}
				</div>
			</section>

			<section aria-label="左侧列" className="grid gap-2">
				<h3 className="font-semibold text-text-primary">左侧列</h3>
				{columns.map((column, index) => {
					const required = column.field === bindings.task;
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
				<div className="grid grid-cols-2 gap-2">
					<SizeSetting
						label="条形圆角"
						{...ANNUAL_GANTT_LIMITS.barRadius}
						value={settings.barRadius}
						onChange={(barRadius) => update({ barRadius })}
					/>
					<SizeSetting
						label="实施条不透明度（%）"
						{...ANNUAL_GANTT_LIMITS.implementationOpacity}
						value={settings.implementationOpacity}
						onChange={(implementationOpacity) => update({ implementationOpacity })}
					/>
				</div>
				{BAR_COLOR_FIELDS.map(({ key, label }) => (
					<ColorSetting
						key={key}
						label={label}
						value={settings.colors?.[key]}
						onChange={(color) => updateColor(key, color)}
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

			<details>
				<summary className={SUMMARY_CLASS}>界面配色</summary>
				<div className="mt-2 grid gap-2">
					{SURFACE_COLOR_FIELDS.map(({ key, label }) => (
						<ColorSetting
							key={key}
							label={label}
							value={settings.colors?.[key]}
							onChange={(color) => updateColor(key, color)}
						/>
					))}
				</div>
			</details>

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
