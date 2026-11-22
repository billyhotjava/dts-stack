import { Alert, Button, Form, Select, Space, Tag, Typography } from "antd";
import type { FormInstance } from "antd/es/form";
import { useEffect, useId, useRef, useState } from "react";
import {
	getOdsTemplate,
	listOdsTemplates,
	type OdsTemplate,
	odsTemplateQualifiedTableName,
	toOdsTemplateRef,
} from "@/api/odsTemplateApi";
import type { AccessPlanFormValues } from "./accessPlan.types";
import { odsTemplateBusinessColumns } from "./shared/odsTemplateColumns";

function TemplateRefValue(_props: { value?: unknown; onChange?: unknown }) {
	return null;
}

export type OdsTemplatePickerProps = {
	form: FormInstance<AccessPlanFormValues>;
	/** Called once an ODS template is selected or cleared so file columns can align to it. */
	onTemplateSelected?: (template: OdsTemplate | null) => void;
	/** Optional initial templateId (e.g. deep-linked from Data Modeling ODS Templates view). */
	initialTemplateId?: string;
	label?: string;
	compact?: boolean;
};

export function OdsTemplateBindingPicker({
	form,
	onTemplateSelected,
	initialTemplateId,
	label = "按 ODS 模板建表 / 对齐字段（可选）",
	compact = false,
}: OdsTemplatePickerProps) {
	const templateRef = Form.useWatch("odsTemplateRef", { form, preserve: true }) as AccessPlanFormValues["odsTemplateRef"];
	const [templates, setTemplates] = useState<OdsTemplate[]>([]);
	const [selectedTemplate, setSelectedTemplate] = useState<OdsTemplate | null>(null);
	const [listState, setListState] = useState<"loading" | "ready" | "error">("loading");
	const [busy, setBusy] = useState(false);
	const [failure, setFailure] = useState("");
	const request = useRef(0);
	const appliedInitialRef = useRef<string>("");
	const selectId = useId();
	const [reload, setReload] = useState(0);

	// biome-ignore lint/correctness/useExhaustiveDependencies: reload only re-runs the template list request after a failure.
	useEffect(() => {
		let live = true;
		setListState("loading");
		void listOdsTemplates()
			.then((items) => {
				if (!live) return;
				setTemplates(Array.isArray(items) ? items : []);
				setListState("ready");
			})
			.catch(() => {
				if (live) setListState("error");
			});
		return () => {
			live = false;
			request.current += 1;
		};
	}, [reload]);

	const selectTemplate = async (id: string) => {
		const sequence = ++request.current;
		setBusy(true);
		setFailure("");
		try {
			const cached = templates.find((item) => item.id === id);
			const detail = cached?.columns?.length ? cached : await getOdsTemplate(id);
			if (sequence !== request.current) return;
			const ref = toOdsTemplateRef(detail);
			const qualifiedTable = odsTemplateQualifiedTableName(detail) || detail.tableName;
			setSelectedTemplate(detail);
			form.setFieldsValue({
				odsTemplateRef: ref,
				fileTargetTable: qualifiedTable,
				fileStructureMode: "manual",
				fileReferenceTable: undefined,
				fileLandingMode: "create_new",
				fileRecreateConfirmed: false,
			});
			onTemplateSelected?.(detail);
		} catch (error) {
			if (sequence === request.current) {
				setFailure(error instanceof Error && error.message ? error.message : "ODS 模板读取失败，请重试");
			}
		} finally {
			if (sequence === request.current) setBusy(false);
		}
	};

	const clearTemplate = () => {
		request.current += 1;
		setBusy(false);
		setFailure("");
		setSelectedTemplate(null);
		form.setFieldsValue({ odsTemplateRef: undefined });
		onTemplateSelected?.(null);
	};

	// Auto-apply deep-linked templateId from Data Modeling once templates finish loading.
	// biome-ignore lint/correctness/useExhaustiveDependencies: selectTemplate depends on loaded templates.
	useEffect(() => {
		if (!initialTemplateId || listState !== "ready" || appliedInitialRef.current === initialTemplateId) return;
		if (templateRef?.templateId === initialTemplateId) {
			appliedInitialRef.current = initialTemplateId;
			return;
		}
		const hit = templates.find((item) => item.id === initialTemplateId || item.code === initialTemplateId);
		if (hit) {
			appliedInitialRef.current = initialTemplateId;
			void selectTemplate(hit.id);
		}
	}, [initialTemplateId, listState, templates, templateRef?.templateId]);

	const activeTemplate =
		selectedTemplate && selectedTemplate.id === templateRef?.templateId
			? selectedTemplate
			: templates.find((item) => item.id === templateRef?.templateId) || null;
	const newerRevision = Boolean(templateRef && activeTemplate && activeTemplate.revision > templateRef.revision);

	const options = templates.map((item) => {
		const qualified = odsTemplateQualifiedTableName(item) || item.tableName;
		const title = item.displayName && item.displayName !== item.code ? `${item.displayName}（${item.code}）` : item.code;
		const meta = [qualified, `v${item.revision}`, item.packageKey ? `包 ${item.packageKey}` : null]
			.filter(Boolean)
			.join(" · ");
		return {
			value: item.id,
			label: `${title} · ${meta}`,
		};
	});

	if (templateRef && !templates.some((item) => item.id === templateRef.templateId)) {
		options.push({
			value: templateRef.templateId,
			label: `${templateRef.templateCode} · ${templateRef.tableName} · v${templateRef.revision}（当前参考模板）`,
		});
	}

	const businessCols = activeTemplate ? odsTemplateBusinessColumns(activeTemplate) : [];

	return (
		<div className="space-y-2">
			<Form.Item name="odsTemplateRef" hidden>
				<TemplateRefValue />
			</Form.Item>
			<div className="flex flex-wrap items-center justify-between gap-2">
				<label htmlFor={selectId} className="font-medium">
					{label}
				</label>
				<Typography.Text type="secondary">仅作建表与字段对齐参考，表建好后归数据集成维护，不绑定模型构建状态</Typography.Text>
			</div>
			<Select
				id={selectId}
				aria-label="ODS 模板"
				style={{ width: "100%" }}
				loading={busy || listState === "loading"}
				disabled={busy}
				allowClear
				showSearch
				optionFilterProp="label"
				placeholder="可选：选择模型包导入的 ODS 模板，自动填写表名并按中英文名对齐字段"
				value={templateRef?.templateId}
				options={options.map((option) => ({ ...option, title: option.label }))}
				optionRender={(option) => (
					<span style={{ whiteSpace: "normal", overflowWrap: "anywhere" }}>{option.label}</span>
				)}
				onChange={(id) => (id ? void selectTemplate(id) : clearTemplate())}
			/>
			{listState === "error" ? (
				<Alert
					type="warning"
					showIcon
					message="ODS 模板列表暂不可用，不影响直接填写目标表名并保存"
					action={
						<Button size="small" disabled={busy} onClick={() => setReload((n) => n + 1)}>
							重试列表
						</Button>
					}
				/>
			) : null}
			{failure ? <Alert type="error" showIcon message={failure} /> : null}
			{templateRef ? (
				<Alert
					type="info"
					showIcon
					message={
						<Space wrap size={6}>
							<span>
								已选参考模板：{templateRef.templateCode}（{templateRef.tableName} · v{templateRef.revision}）
							</span>
							{newerRevision ? <Tag color="orange">最新模板 v{activeTemplate?.revision}</Tag> : null}
						</Space>
					}
					description={
						compact || !businessCols.length
							? "字段已按模板英文名和中文名自动对齐，您仍可在下方继续调整或保留 Excel 新增列。"
							: `模板业务字段（${businessCols.length} 个）：${businessCols
									.slice(0, 8)
									.map((col) => `${col.name}${col.label ? `(${col.label})` : ""} ${col.dataType}`)
									.join("，")}${businessCols.length > 8 ? " 等" : ""}`
					}
				/>
			) : null}
		</div>
	);
}

/** Compatibility export name kept while transitioning callers to ODS templates. */
export const ModelTargetBindingPicker = OdsTemplateBindingPicker;
