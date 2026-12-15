import { Alert, Button, Form, Modal, Radio, Space, Spin, Steps, Tag, Typography } from "antd";
import { useEffect, useMemo, useRef, useState } from "react";
import { toast } from "sonner";
import { PageHeader } from "@/components/page-header";
import { useRouter, useSearchParams } from "@/routes/hooks";
import { AccessPlanReviewStep } from "./AccessPlanReviewStep";
import styles from "./AccessPlanWizardPage.module.css";
import { ApiAccessStep } from "./ApiAccessStep";
import { describeAccessPlanFileWrite, fileReferenceKey } from "./accessManagedFile";
import { ACCESS_KIND_LABELS, type AccessPlanFormValues, type AccessPlanStep } from "./accessPlan.types";
import { normalizeAccessKind, requireSafeApiResourcePath } from "./accessPlanPayload";
import { acquireSingleFlight, releaseSingleFlight } from "./accessSingleFlight";
import type { TargetInspectVerdict } from "./accessTargetInspect";
import { DatabaseAccessStep } from "./DatabaseAccessStep";
import { FileAccessStep } from "./FileAccessStep";
import { LandingScheduleStep } from "./LandingScheduleStep";
import { validateFileTargetColumns } from "./shared/fileTargetSchemaMapping";
import { safeAccessPlanErrorMessage, TargetInspectionBlockedError, useAccessPlanWizard } from "./useAccessPlanWizard";

const STEP_ITEMS = [{ title: "来源连接" }, { title: "资源定义" }, { title: "落地策略" }];

const initialValues: AccessPlanFormValues = {
	name: "",
	targetDataSourceId: "",
	tableSelectionMode: "all",
	selectedTables: [],
	syncMode: "full_refresh",
	scheduleType: "manual",
	scheduleIntervalMinutes: 60,
	airflowEnabled: true,
	runNow: false,
	apiMethod: "GET",
	apiPageSize: 100,
	apiCursorType: "field",
	fileClassification: "INTERNAL",
	fileStructureMode: "manual",
	fileLandingMode: "create_new",
	fileLoadMode: "replace",
	fileRecreateConfirmed: false,
	fileAutoId: true,
};

const parseEditId = (value: string | null) => {
	const parsed = Number(value);
	return Number.isInteger(parsed) && parsed > 0 ? parsed : undefined;
};

export default function AccessPlanWizardPage() {
	const searchParams = useSearchParams();
	const router = useRouter();
	const kind = useMemo(() => normalizeAccessKind(searchParams.get("kind")), [searchParams]);
	const editId = useMemo(() => parseEditId(searchParams.get("editId")), [searchParams]);
	const initialTemplateId = useMemo(() => searchParams.get("templateId")?.trim() || undefined, [searchParams]);
	const executeAfterSave = kind === "file" && editId !== undefined && searchParams.get("next") === "execute";
	const [currentStep, setCurrentStep] = useState<AccessPlanStep>(0);
	const [resMode, setResMode] = useState(
		kind === "file" && editId === undefined && searchParams.get("format") === "res",
	);
	const [submitError, setSubmitError] = useState("");
	const [pendingConfirm, setPendingConfirm] = useState<Extract<TargetInspectVerdict, { decision: "confirm" }> | null>(
		null,
	);
	const [form] = Form.useForm<AccessPlanFormValues>();
	const submitLockRef = useRef(false);
	const wizard = useAccessPlanWizard({ kind, editId, form });
	const watchedValues = Form.useWatch([], { form, preserve: true });
	const values = { ...initialValues, ...form.getFieldsValue(true), ...(watchedValues || {}) } as AccessPlanFormValues;
	const sourceName = wizard.sourceDataSources.find((item) => item.id === values.sourceDataSourceId)?.name;
	const targetName = wizard.targetDataSources.find((item) => item.id === values.targetDataSourceId)?.name;
	const discoveredTableNames = useMemo(
		() => (wizard.discoveredTables || []).map((table) => (table.schema ? `${table.schema}.${table.name}` : table.name)),
		[wizard.discoveredTables],
	);
	const listPath = kind === "file" ? "/foundation/data-sources/files" : `/foundation/data-sources/${kind}`;

	// biome-ignore lint/correctness/useExhaustiveDependencies: changing the route edit target or access kind must restart the wizard at its first step.
	useEffect(() => {
		setCurrentStep(0);
		setResMode(false);
		setPendingConfirm(null);
	}, [editId, kind]);

	const validateCurrentStep = async () => {
		if (wizard.uploadingFile) throw new Error("文件仍在上传解析，请等待完成后继续");
		if (kind === "file" && currentStep > 0) {
			const fileValues = form.getFieldsValue(true);
			if (fileValues.fileStructureMode === "reference_existing") {
				const referenceKey = fileReferenceKey(fileValues, wizard.fileUploadResult);
				if (!referenceKey || fileValues.fileVerifiedReferenceKey !== referenceKey) {
					throw new TargetInspectionBlockedError("请选用已有湖表并等待字段读取成功后继续");
				}
			}
		}
		if (currentStep === 0) {
			const fields: Array<keyof AccessPlanFormValues> =
				kind === "file" ? ["name", "fileClassification"] : ["name", "sourceDataSourceId"];
			await form.validateFields(fields);
			if (kind === "file" && !wizard.fileAdmission.ready) throw new Error(wizard.fileAdmission.reason);
			return;
		}
		if (currentStep === 1) {
			if (
				kind === "file" &&
				(values.fileLoadMode === "replace_scope" || (values.fileLoadMode === "append" && values.fileScopedAppend))
			) {
				await form.validateFields(["fileScopeCode", "filePeriodCode", "fileScopeConfirmed"]);
			}
			if (
				kind === "database" &&
				values.tableSelectionMode === "manual" &&
				!form.getFieldValue("selectedTables")?.length
			) {
				throw new Error("请选择需要接入的源表");
			}
			if (kind === "api") {
				await form.validateFields(["apiMethod", "apiResourcePath", "apiTargetTable"]);
				requireSafeApiResourcePath(values.apiResourcePath);
			}
			if (kind === "file") {
				await form.validateFields([
					"targetDataSourceId",
					"fileStructureMode",
					"fileReferenceTable",
					"fileLandingMode",
					"fileTargetTable",
					"fileRecreateConfirmed",
				]);
				const issue = validateFileTargetColumns(wizard.fileUploadResult?.columns || [])[0];
				if (issue) throw new Error(issue.message);
				if (values.fileLandingMode === "recreate_existing" && !values.fileRecreateConfirmed) {
					throw new Error("请确认全量重建原表");
				}
			}
			return;
		}
		const fields: Array<keyof AccessPlanFormValues> = ["targetDataSourceId", "scheduleType"];
		if (values.scheduleType === "cron") fields.push("scheduleCron");
		if (kind === "database" && values.syncMode === "incremental") fields.push("incrementalColumn");
		await form.validateFields(fields);
	};

	const next = async () => {
		try {
			await validateCurrentStep();
			setCurrentStep((previous) => Math.min(2, previous + 1) as AccessPlanStep);
		} catch (error: unknown) {
			toast.error(safeAccessPlanErrorMessage(error, "请完成当前步骤必填项"));
		}
	};

	const finishSave = (result: Awaited<ReturnType<typeof wizard.submit>>) => {
		toast.success(result.updated ? "接入计划已更新并生效" : "接入计划已保存并生效");
		if (result.taskId)
			router.push(`/foundation/data-sources/access/${result.taskId}${executeAfterSave ? "?confirm=execute" : ""}`);
		else router.push(listPath);
	};

	const executeConfirmedSave = async () => {
		if (!pendingConfirm || !acquireSingleFlight(submitLockRef)) return;
		setPendingConfirm(null);
		setSubmitError("");
		let result: Awaited<ReturnType<typeof wizard.submit>>;
		try {
			result = await wizard.submit(pendingConfirm.independentFileTarget);
		} catch (error: unknown) {
			const message = safeAccessPlanErrorMessage(error, "接入任务保存失败，请核对配置后重试；当前输入已保留。");
			setSubmitError(message);
			toast.error(message);
			return;
		} finally {
			releaseSingleFlight(submitLockRef);
		}
		finishSave(result);
	};

	const submit = async () => {
		let result: Awaited<ReturnType<typeof wizard.submit>>;
		if (!acquireSingleFlight(submitLockRef)) return;
		setSubmitError("");
		try {
			await validateCurrentStep();
			const verdict = wizard.inspectBeforeSave ? await wizard.inspectBeforeSave() : undefined;
			if (verdict?.decision === "block") {
				throw new TargetInspectionBlockedError(verdict.message);
			}
			if (verdict?.decision === "confirm") {
				setPendingConfirm(verdict);
				return;
			}
			if (verdict?.decision === "info" || (verdict?.decision === "allow" && verdict.notice)) {
				toast.info(verdict.notice);
			}
			result = await wizard.submit();
		} catch (error: unknown) {
			const message = safeAccessPlanErrorMessage(error, "接入任务保存失败，请核对配置后重试；当前输入已保留。");
			setSubmitError(message);
			toast.error(message);
			return;
		} finally {
			releaseSingleFlight(submitLockRef);
		}
		finishSave(result);
	};

	const sourceStep =
		kind === "database" ? (
			<DatabaseAccessStep
				form={form}
				phase="source"
				dataSources={wizard.sourceDataSources}
				discoveredTables={wizard.discoveredTables}
				discovering={wizard.discoveringTables}
				discoverError={wizard.discoverError}
				onDiscoveryInputChange={wizard.resetDatabaseDiscovery}
				onDiscover={() =>
					void wizard
						.discoverTables()
						.catch((error: unknown) => toast.error(safeAccessPlanErrorMessage(error, "源表发现失败")))
				}
			/>
		) : kind === "api" ? (
			<ApiAccessStep
				form={form}
				phase="source"
				dataSources={wizard.sourceDataSources}
				preview={wizard.apiPreview}
				previewing={wizard.apiPreviewing}
				onPreviewInputChange={wizard.resetApiPreview}
				onPreview={() =>
					void wizard
						.previewApi()
						.catch((error: unknown) => toast.error(safeAccessPlanErrorMessage(error, "API 预览失败")))
				}
			/>
		) : (
			<FileAccessStep
				resMode={resMode}
				targetDataSources={wizard.targetDataSources}
				form={form}
				phase="source"
				fileUploadResult={wizard.fileUploadResult}
				onFileUploadResultChange={wizard.setFileUploadResult}
				uploading={wizard.uploadingFile}
				userClassificationRank={wizard.userClassificationRank}
				onUpload={async (file) => {
					try {
						await wizard.uploadFile(file);
						toast.success("文件已加密上传并完成解析");
					} catch (error: unknown) {
						toast.error(safeAccessPlanErrorMessage(error, "文件上传失败"));
						throw error;
					}
				}}
				canSwitchSheet={wizard.canSelectFileSheet}
				onSheetChange={async (sheetIndex) => {
					try {
						await wizard.selectFileSheet(sheetIndex);
						toast.success("已按所选工作表重新解析");
					} catch (error: unknown) {
						toast.error(safeAccessPlanErrorMessage(error, "切换工作表失败"));
						throw error;
					}
				}}
			/>
		);

	const resourceStep =
		kind === "database" ? (
			<DatabaseAccessStep
				form={form}
				phase="resource"
				dataSources={wizard.sourceDataSources}
				discoveredTables={wizard.discoveredTables}
				discovering={wizard.discoveringTables}
				discoverError={wizard.discoverError}
				onDiscoveryInputChange={wizard.resetDatabaseDiscovery}
				onDiscover={() =>
					void wizard
						.discoverTables()
						.catch((error: unknown) => toast.error(safeAccessPlanErrorMessage(error, "源表发现失败")))
				}
			/>
		) : kind === "api" ? (
			<ApiAccessStep
				form={form}
				phase="resource"
				dataSources={wizard.sourceDataSources}
				preview={wizard.apiPreview}
				previewing={wizard.apiPreviewing}
				onPreviewInputChange={wizard.resetApiPreview}
				onPreview={() =>
					void wizard
						.previewApi()
						.catch((error: unknown) => toast.error(safeAccessPlanErrorMessage(error, "API 预览失败")))
				}
			/>
		) : (
			<FileAccessStep
				form={form}
				phase="resource"
				taskId={editId}
				fileUploadResult={wizard.fileUploadResult}
				onFileUploadResultChange={wizard.setFileUploadResult}
				uploading={wizard.uploadingFile}
				userClassificationRank={wizard.userClassificationRank}
				onUpload={async (file) => {
					await wizard.uploadFile(file);
				}}
				targetDataSources={wizard.targetDataSources}
				defaultDestination={wizard.defaultDestination}
				initialTemplateId={initialTemplateId}
			/>
		);

	if (wizard.loading) {
		return (
			<div className={styles.centerState}>
				<Spin tip={editId ? "正在加载接入任务" : "正在加载接入配置"} />
			</div>
		);
	}

	return (
		<div className={styles.page}>
			<div className={styles.shell}>
				<PageHeader
					title={`${editId ? "编辑" : "新建"} ${ACCESS_KIND_LABELS[kind]}计划`}
					actions={<Button onClick={() => router.push(listPath)}>返回</Button>}
				/>
				<div className={styles.contextBar}>
					<div className={styles.contextMeta}>
						<Tag color="blue">{ACCESS_KIND_LABELS[kind]}</Tag>
						{editId ? <Typography.Text>任务 #{editId}</Typography.Text> : null}
					</div>
				</div>
				{executeAfterSave ? (
					<Alert
						className="mb-4"
						type="info"
						showIcon
						message="上传新文件"
						description={`在第一步上传新文件，其余配置沿用原任务。保存后回到任务详情，确认即执行。当前写入方式为${describeAccessPlanFileWrite(values)}，可在第二步修改。`}
					/>
				) : null}
				{wizard.error ? (
					<Alert className="mb-4" type="error" showIcon message="接入配置加载失败" description={wizard.error} />
				) : null}
				{wizard.editError ? (
					<Alert className="mb-4" type="error" showIcon message="无法编辑当前任务" description={wizard.editError} />
				) : null}
				{submitError ? (
					<Alert className="mb-4" type="error" showIcon message="接入计划未完成生效" description={submitError} />
				) : null}
				<div className={styles.stepsPanel}>
					{kind === "file" && !editId && currentStep === 0 ? (
						<Radio.Group
							aria-label="离线文件类型"
							style={{ marginBottom: resMode ? 0 : 18 }}
							optionType="button"
							buttonStyle="solid"
							value={resMode ? "res" : "regular"}
							disabled={wizard.uploadingFile || Boolean(wizard.editError)}
							onChange={(event) => {
								wizard.setFileUploadResult(null);
								setResMode(event.target.value === "res");
								setSubmitError("");
							}}
							options={[
								{ label: "常规文件", value: "regular" },
								{ label: "设计仿真 RES", value: "res" },
							]}
						/>
					) : null}
					{!resMode ? <Steps current={currentStep} items={STEP_ITEMS} responsive /> : null}
				</div>
				<Form form={form} layout="vertical" initialValues={initialValues} disabled={Boolean(wizard.editError)}>
					<div className={styles.formPanel}>
						{currentStep === 0 ? sourceStep : null}
						{currentStep === 1 ? resourceStep : null}
						{currentStep === 2 ? (
							<Space direction="vertical" size={28} className="w-full">
								<LandingScheduleStep
									form={form}
									kind={kind}
									editing={editId !== undefined}
									targetDataSources={wizard.targetDataSources}
									defaultDestination={wizard.defaultDestination}
									onChangeModelTarget={() => setCurrentStep(1)}
								/>
								<AccessPlanReviewStep
									kind={kind}
									editing={editId !== undefined}
									values={values}
									sourceName={sourceName}
									targetName={targetName}
									fileUploadResult={wizard.fileUploadResult}
									apiPreview={wizard.apiPreview}
									discoveredTableNames={discoveredTableNames}
								/>
							</Space>
						) : null}
					</div>
					{!resMode ? (
						<div className={styles.footer}>
							<Typography.Text type="secondary">步骤 {currentStep + 1} / 3</Typography.Text>
							<Space>
								<Button
									disabled={currentStep === 0}
									onClick={() => setCurrentStep((previous) => Math.max(0, previous - 1) as AccessPlanStep)}
								>
									上一步
								</Button>
								{currentStep < 2 ? (
									<Button type="primary" onClick={() => void next()}>
										下一步
									</Button>
								) : (
									<Button type="primary" loading={wizard.saving} onClick={() => void submit()}>
										保存
									</Button>
								)}
							</Space>
						</div>
					) : null}
				</Form>
			</div>
			<Modal
				open={Boolean(pendingConfirm)}
				title={pendingConfirm?.title || "确认覆盖已有目标表"}
				width={680}
				okText={pendingConfirm?.independentFileTarget ? "作为独立来源保存" : "确认并保存"}
				okButtonProps={{
					danger: kind === "file" && values.fileLandingMode === "recreate_existing",
					loading: wizard.saving,
				}}
				cancelText="取消"
				onCancel={() => setPendingConfirm(null)}
				onOk={() => void executeConfirmedSave()}
			>
				{pendingConfirm ? (
					<Space direction="vertical" size={12} className="w-full">
						<Alert
							type={kind === "file" && values.fileLandingMode === "recreate_existing" ? "error" : "warning"}
							showIcon
							message={pendingConfirm.summary}
						/>
						<div className="max-h-80 space-y-3 overflow-y-auto">
							{pendingConfirm.items.map((item) => (
								<div key={item.target} className="rounded border border-gray-200 p-3 text-sm">
									<div className="font-medium">
										目标表：<Typography.Text code>{item.target}</Typography.Text>
									</div>
									{item.relatedTasks && item.relatedTasks.length > 0 ? (
										<div className="mt-1">
											<Typography.Text type="secondary">受影响的其他写入任务：</Typography.Text>
											<Space wrap size={[4, 4]} className="mt-1">
												{item.relatedTasks.map((related) => (
													<Tag key={related.taskId} color="orange">
														{related.displayLabel || related.taskName || `任务 #${related.taskId}`}（{related.status}）
													</Tag>
												))}
											</Space>
										</div>
									) : (
										<div className="mt-1 text-gray-500">当前无其他接入任务写入此表。</div>
									)}
									{item.activeExecutions && item.activeExecutions.length > 0 ? (
										<div className="mt-1">
											<Typography.Text type="danger">正在执行的写入：</Typography.Text>
											<Space wrap size={[4, 4]} className="mt-1">
												{item.activeExecutions.map((exec) => (
													<Tag key={exec.executionId} color="red">
														{exec.displayLabel || exec.taskName || `任务 #${exec.taskId}`} · 执行 #{exec.executionId}（
														{exec.status}）
													</Tag>
												))}
											</Space>
										</div>
									) : null}
									{item.downstreamModels && item.downstreamModels.length > 0 ? (
										<div className="mt-1">
											<Typography.Text type="secondary">引用此表的下游模型：</Typography.Text>
											<Space wrap size={[4, 4]} className="mt-1">
												{item.downstreamModels.map((model, idx) => (
													<Tag key={`${model.modelName}-${idx}`} color="blue">
														{model.modelName}
														{model.layer ? `（${model.layer}）` : ""}
													</Tag>
												))}
											</Space>
										</div>
									) : (
										<div className="mt-1 text-gray-500">未发现引用此表的下游模型（或下游暂未核实）。</div>
									)}
								</div>
							))}
						</div>
					</Space>
				) : null}
			</Modal>
		</div>
	);
}
