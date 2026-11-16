import { Alert, Button, Checkbox, Form, Input, Space, Switch } from "antd";
import type { FormInstance } from "antd/es/form";
import { useEffect, useRef, useState } from "react";
import { type FileScopePreview, previewFileScope } from "@/api/fileScope";
import type { ManagedFileUploadResult } from "@/api/ingestion";
import type { AccessPlanFormValues } from "./accessPlan.types";
import { safeAccessPlanErrorMessage } from "./useAccessPlanWizard";

const codeRule = {
	required: true,
	pattern: /^[A-Za-z0-9][A-Za-z0-9._:-]{0,127}$/,
	message: "请输入1～128位字母、数字或._:-组成的编码",
};

export function FileScopeFields({
	form,
	taskId,
	file,
}: {
	form: FormInstance<AccessPlanFormValues>;
	taskId?: number;
	file: ManagedFileUploadResult | null;
}) {
	const values = Form.useWatch([], form) as Partial<AccessPlanFormValues> | undefined;
	const mode = values?.fileLoadMode;
	const enabled = mode === "replace_scope" || (mode === "append" && values?.fileScopedAppend === true);
	const dataSourceId = values?.modelTarget?.dataSourceId || values?.targetDataSourceId || "";
	const targetTable = values?.modelTarget
		? values.modelTarget.schemaName + "." + values.modelTarget.tableName
		: values?.fileTargetTable || "";
	const scopeCode = values?.fileScopeCode?.trim() || "";
	const periodCode = values?.filePeriodCode?.trim() || "";
	const key = JSON.stringify([
		enabled,
		taskId,
		dataSourceId,
		targetTable,
		scopeCode,
		periodCode,
		mode,
		values?.modelTarget?.physicalVersion,
		file?.fileId,
		file?.fileHash,
		file?.sheetIndex,
		file?.columns,
	]);
	const liveKey = useRef("");
	const inFlight = useRef(false);
	const [preview, setPreview] = useState<FileScopePreview | null>(null);
	const [loading, setLoading] = useState(false);
	const [error, setError] = useState("");
	useEffect(() => {
		liveKey.current = key;
		setPreview(null);
		setError("");
		form.setFieldsValue({ fileScopeConfirmed: false, fileExpectedBatchId: undefined, fileExpectedObjectId: undefined });
		return () => {
			liveKey.current = "";
		};
	}, [form, key]);

	const loadPreview = async () => {
		if (inFlight.current) return;
		const requestedKey = key;
		inFlight.current = true;
		setLoading(true);
		setError("");
		form.setFieldValue("fileScopeConfirmed", false);
		try {
			await form.validateFields(["fileScopeCode", "filePeriodCode"]);
			if (!dataSourceId || !targetTable.trim()) throw new Error("请先选择目标数据源并填写目标表");
			const result = await previewFileScope({ taskId, dataSourceId, targetTable, scopeCode, periodCode });
			if (liveKey.current !== requestedKey) return;
			setPreview(result);
			form.setFieldsValue({ fileExpectedBatchId: result.currentBatchId, fileExpectedObjectId: result.objectId });
		} catch (failure: unknown) {
			if (liveKey.current === requestedKey) {
				setPreview(null);
				form.setFieldsValue({ fileExpectedBatchId: undefined, fileExpectedObjectId: undefined });
				setError(safeAccessPlanErrorMessage(failure, "范围预览失败"));
			}
		} finally {
			inFlight.current = false;
			if (liveKey.current) setLoading(false);
		}
	};

	if (mode !== "append" && mode !== "replace_scope") return null;
	return (
		<Space direction="vertical" className="w-full">
			{mode === "append" ? (
				<Form.Item name="fileScopedAppend" label="按业务范围和期次管理追加文件" valuePropName="checked">
					<Switch />
				</Form.Item>
			) : null}
			{enabled ? (
				<>
					<Form.Item name="fileScopeCode" label="业务范围编码" rules={[codeRule]}>
						<Input maxLength={128} />
					</Form.Item>
					<Form.Item name="filePeriodCode" label="业务期次编码" rules={[codeRule]}>
						<Input maxLength={128} />
					</Form.Item>
					<Button loading={loading} onClick={() => void loadPreview()}>
						预览当前范围批次
					</Button>
					{error ? <Alert type="error" showIcon message={error} /> : null}
					{preview ? (
						<Alert
							type={preview.blockedReason ? "warning" : "info"}
							showIcon
							message={
								preview.blockedReason || scopeCode + " / " + periodCode + "：当前 " + preview.currentRows + " 行"
							}
							description={
								preview.blockedReason
									? undefined
									: preview.currentBatchId
										? "当前批次：" + preview.currentBatchId
										: "该范围尚无已提交批次"
							}
						/>
					) : null}
					<Form.Item
						name="fileScopeConfirmed"
						valuePropName="checked"
						rules={[
							{
								validator: async (_, confirmed) => {
									if (!confirmed || !preview || preview.blockedReason || loading)
										throw new Error("请预览当前范围批次并确认写入");
								},
							},
						]}
					>
						<Checkbox disabled={!preview || Boolean(preview.blockedReason) || loading}>
							{mode === "append" ? "确认在该范围和期次追加新文件" : "确认替换该范围和期次内本任务的数据"}
						</Checkbox>
					</Form.Item>
				</>
			) : null}
		</Space>
	);
}
