import { Alert, Button, Form, Select } from "antd";
import type { FormInstance } from "antd/es/form";
import { useEffect, useId, useRef, useState } from "react";
import { getModelIngestionTarget, type ModelIngestionTarget } from "@/api/modelIngestionTargetApi";
import { listModelSpecs } from "@/api/modelSpecApi";
import type { ModelSpecView } from "@/features/modeling/contracts/modelSpecV2Contract";
import type { AccessPlanFormValues } from "./accessPlan.types";
import { type ModelFieldLabels, modelFieldLabels } from "./shared/modelTargetFileColumns";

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
	const [busy, setBusy] = useState(false),
		[failure, setFailure] = useState("");
	const request = useRef(0);
	const selectId = useId();
	const [reload, setReload] = useState(0);
	// biome-ignore lint/correctness/useExhaustiveDependencies: reload only re-runs the list request after a failure.
	useEffect(() => {
		let live = true;
		void listModelSpecs({ modelType: "SOURCE" })
			.then((items) => {
				if (live) setModels(items.filter((item) => item.modelType === "SOURCE"));
			})
			.catch(() => {
				if (live) setFailure("模型列表读取失败，请重试");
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
			if (sequence === request.current)
				setFailure(error instanceof Error ? error.message : "目标不可关联，请先构建模型");
		} finally {
			if (sequence === request.current) setBusy(false);
		}
	};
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
				loading={busy}
				disabled={busy}
				showSearch
				optionFilterProp="label"
				placeholder="选择已构建贴源表"
				value={binding?.modelSpecId}
				options={models.map((model) => ({ value: model.id, label: `${model.name} · r${model.revision}` }))}
				onChange={(id) => void bind(id)}
			/>
			{failure ? (
				<Alert
					type="error"
					message={failure}
					action={
						<Button
							onClick={() => {
								setFailure("");
								setReload((n) => n + 1);
							}}
						>
							重试列表
						</Button>
					}
				/>
			) : null}
			{binding ? (
				<Alert
					type="info"
					showIcon
					message={`写入 ${binding.databaseName}.${binding.schemaName}.${binding.tableName}（r${binding.modelRevision}）`}
					description={
						compact
							? "采集结果仅追加到已有模型表，不清空、重建或补列；主键和平台技术字段由平台填写。"
							: `采集结果仅追加到已有模型表，不清空、重建或补列。绑定版本 r${binding.modelRevision}；字段：${binding.columns.map((column) => `${column.name} ${column.dataType}`).join("，")}。字段不匹配时执行会停止，请返回模型修订。`
					}
				/>
			) : null}
		</div>
	);
}
