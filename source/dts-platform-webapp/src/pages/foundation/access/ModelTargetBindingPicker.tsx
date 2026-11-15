import { Alert, Button, Form, Select } from "antd";
import type { FormInstance } from "antd/es/form";
import { isAxiosError } from "axios";
import { useEffect, useId, useRef, useState } from "react";
import {
	getModelIngestionTarget,
	listModelIngestionCandidates,
	type ModelIngestionTarget,
} from "@/api/modelIngestionTargetApi";
import type { ModelSpecView } from "@/features/modeling/contracts/modelSpecV2Contract";
import { statusLabel } from "@/utils/customerDisplayLabels";
import { formatDateTime } from "@/utils/format";
import type { AccessPlanFormValues } from "./accessPlan.types";
import { type ModelFieldLabels, modelFieldLabels } from "./shared/modelTargetFileColumns";

function bindingFailure(error: unknown): string {
	const body = isAxiosError(error) ? error.response?.data : undefined;
	const code = body?.errorCode || body?.error || body?.code;
	if (code === "MODEL_INGESTION_TARGET_ARCHIVED") return "该模型已归档，请改选当前可用的模型表";
	if (code === "MODEL_INGESTION_TARGET_NOT_MATERIALIZED")
		return "该模型还没有可用的贴源表构建记录，请先在数据建模中构建贴源表，并确认执行环境";
	if (code === "MODEL_INGESTION_TARGET_FORBIDDEN") return "只能关联本部门的模型表；院级数据角色可以关联全部模型表";
	return error instanceof Error ? error.message : "目标不可关联，请先构建模型";
}

function BindingValue(_props: { value?: unknown; onChange?: unknown }) {
	return null;
}
export function ModelTargetBindingPicker({
	form,
	onBound,
	onLabelsChange,
	label = "已有模型表（可选）",
	compact = false,
}: {
	form: FormInstance<AccessPlanFormValues>;
	/** Called once the bound model table is known, so file fields can follow its columns and Chinese names. */
	onBound?: (target: ModelIngestionTarget, labels: ModelFieldLabels) => void;
	/** The bound model's field Chinese names, also for a binding loaded with a saved task. */
	onLabelsChange?: (labels: ModelFieldLabels) => void;
	label?: string;
	/** Leave the column list out of the summary when the page shows the fields itself. */
	compact?: boolean;
}) {
	const binding = Form.useWatch("modelTarget", { form, preserve: true }) as AccessPlanFormValues["modelTarget"];
	const [models, setModels] = useState<ModelSpecView[]>([]);
	const [listState, setListState] = useState<"loading" | "ready" | "error">("loading");
	const [busy, setBusy] = useState(false),
		[failure, setFailure] = useState("");
	const request = useRef(0);
	const selectId = useId();
	const [reload, setReload] = useState(0);
	// biome-ignore lint/correctness/useExhaustiveDependencies: reload only re-runs the list request after a failure.
	useEffect(() => {
		let live = true;
		setListState("loading");
		void listModelIngestionCandidates()
			.then((items) => {
				if (live) {
					setModels(items.filter((item) => item.modelType === "SOURCE"));
					setListState("ready");
				}
			})
			.catch(() => {
				if (live) setListState("error");
			});
		return () => {
			live = false;
			request.current++;
		};
	}, [reload]);
	const boundModelId = binding?.modelSpecId;
	useEffect(() => {
		if (!onLabelsChange) return;
		onLabelsChange(modelFieldLabels(models.find((model) => model.id === boundModelId)?.fields));
	}, [models, boundModelId, onLabelsChange]);
	const bind = async (id: string) => {
		const sequence = ++request.current;
		setBusy(true);
		setFailure("");
		try {
			const target = await getModelIngestionTarget(id, binding?.environment || "dev");
			if (sequence !== request.current) return;
			form.setFieldsValue({
				modelTarget: target,
				targetDataSourceId: target.dataSourceId,
				fileTargetTable: `${target.schemaName}.${target.tableName}`,
				fileLandingMode: "create_new",
				fileRecreateConfirmed: false,
				tableSelectionMode: "manual",
				syncMode: "full_refresh",
			});
			onBound?.(target, modelFieldLabels(models.find((model) => model.id === id)?.fields));
		} catch (error) {
			if (sequence === request.current) setFailure(bindingFailure(error));
		} finally {
			if (sequence === request.current) setBusy(false);
		}
	};
	const boundModel = models.find((model) => model.id === boundModelId);
	const archivedBinding = boundModel?.status === "ARCHIVED";
	const missingBinding = Boolean(binding && listState === "ready" && !boundModel);
	const newerDefinition = Boolean(
		binding && boundModel && !archivedBinding && boundModel.revision > binding.modelRevision,
	);
	const bindingDescription = binding
		? [
				newerDefinition
					? `当前模型定义为 r${boundModel?.revision}，本任务继续写入已部署的 r${binding.modelRevision}。`
					: "",
				compact ? "" : `字段：${binding.columns.map((column) => `${column.name} ${column.dataType}`).join("，")}`,
			]
				.filter(Boolean)
				.join(" ") || undefined
		: undefined;
	// Saving waits until an archived binding is rebound or dropped; the wizard reads this flag.
	useEffect(() => {
		if (listState !== "ready") return;
		if (Boolean(form.getFieldValue("modelTargetArchived")) !== archivedBinding)
			form.setFieldsValue({ modelTargetArchived: archivedBinding });
	}, [form, listState, archivedBinding]);
	const clearBinding = () => {
		request.current++;
		setBusy(false);
		setFailure("");
		form.setFieldsValue({ modelTarget: undefined, modelTargetArchived: false });
		onLabelsChange?.({});
	};
	const available = models.filter((model) => model.status !== "ARCHIVED");
	const names = new Map<string, number>();
	for (const model of available) names.set(model.name, (names.get(model.name) || 0) + 1);
	const baseOptions = available.map((model) => ({
		value: model.id,
		label: `${model.name} · ${model.id === boundModelId && newerDefinition ? `写入 r${binding?.modelRevision} · 当前定义 r${model.revision}` : `r${model.revision}`} · ${statusLabel(model.status)}${(names.get(model.name) || 0) > 1 ? ` · 更新于 ${formatDateTime(model.updatedAt)}` : ""}`,
		disabled: false,
	}));
	const labels = new Map<string, number>();
	for (const option of baseOptions) labels.set(option.label, (labels.get(option.label) || 0) + 1);
	const options = baseOptions.map((option) => ({
		...option,
		label: (labels.get(option.label) || 0) > 1 ? `${option.label} · 标识 ${option.value}` : option.label,
	}));
	if (binding && (archivedBinding || !boundModel)) {
		options.push({
			value: binding.modelSpecId,
			label: archivedBinding
				? `${boundModel.name} · r${binding.modelRevision} · 已归档（当前绑定）`
				: `${binding.schemaName}.${binding.tableName} · r${binding.modelRevision} · 当前绑定（模型信息${listState === "loading" ? "读取中" : "不可读取"}）`,
			disabled: true,
		});
	}
	return (
		<div>
			<Form.Item name="modelTarget" hidden>
				<BindingValue />
			</Form.Item>
			<label htmlFor={selectId}>{label}</label>
			<Select
				id={selectId}
				aria-label="已有模型表"
				style={{ width: "100%" }}
				loading={busy || listState === "loading"}
				disabled={busy}
				allowClear={!compact}
				showSearch
				optionFilterProp="label"
				placeholder="选择已构建贴源表"
				value={binding?.modelSpecId}
				options={options.map((option) => ({ ...option, title: option.label }))}
				optionRender={(option) => (
					<span style={{ whiteSpace: "normal", overflowWrap: "anywhere" }}>{option.label}</span>
				)}
				onChange={(id) => (id ? void bind(id) : clearBinding())}
			/>
			{listState === "error" ? (
				<Alert
					type="error"
					message="模型列表读取失败，当前绑定保持不变，请重试"
					action={
						<Button disabled={busy} onClick={() => setReload((n) => n + 1)}>
							重试列表
						</Button>
					}
				/>
			) : null}
			{failure ? <Alert type="error" message={failure} /> : null}
			{archivedBinding || missingBinding ? (
				<Alert
					type="warning"
					showIcon
					message={
						archivedBinding
							? compact
								? "当前关联的模型已归档，请改选其他模型表，或把写入目标改为“新建目标表”；改好之前不能保存"
								: "当前关联的模型已归档，请改选其他模型表，或清除关联后写入新表；改好之前不能保存"
							: "当前绑定的模型不在可见列表中，可能已不可用或权限发生变化；原绑定已保留，请核对权限或选择其他模型"
					}
				/>
			) : null}
			{binding ? (
				<Alert
					type="info"
					showIcon
					message={`写入 ${binding.databaseName}.${binding.schemaName}.${binding.tableName}（r${binding.modelRevision}）`}
					description={bindingDescription}
				/>
			) : null}
		</div>
	);
}
