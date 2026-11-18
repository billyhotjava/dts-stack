import { Alert, Button, Form, Space, Spin, Steps, Tag, Typography } from "antd";
import { useEffect, useMemo, useRef, useState } from "react";
import { toast } from "sonner";
import { PageHeader } from "@/components/page-header";
import { useRouter, useSearchParams } from "@/routes/hooks";
import { AccessPlanReviewStep } from "./AccessPlanReviewStep";
import styles from "./AccessPlanWizardPage.module.css";
import { ApiAccessStep } from "./ApiAccessStep";
import { ACCESS_KIND_LABELS, type AccessPlanFormValues, type AccessPlanStep } from "./accessPlan.types";
import { normalizeAccessKind, requireSafeApiResourcePath } from "./accessPlanPayload";
import { acquireSingleFlight, releaseSingleFlight } from "./accessSingleFlight";
import { DatabaseAccessStep } from "./DatabaseAccessStep";
import { FileAccessStep } from "./FileAccessStep";
import { LandingScheduleStep } from "./LandingScheduleStep";
import { validateFileTargetColumns } from "./shared/fileTargetSchemaMapping";
import { ModelTargetColumnsError, modelTargetColumnIssues } from "./shared/modelTargetFileColumns";
import { MODEL_TARGET_UNAVAILABLE_MESSAGE, safeAccessPlanErrorMessage, useAccessPlanWizard } from "./useAccessPlanWizard";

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
	fileClassification: "INTERNAL",
	fileStructureMode: "manual",
	fileLandingMode: "create_new",
	fileLoadMode: "replace",
	fileRecreateConfirmed: false,
	fileAutoId: true,
	fileAppendToModel: false,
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
	const executeAfterSave = kind === "file" && editId !== undefined && searchParams.get("next") === "execute";
	const [currentStep, setCurrentStep] = useState<AccessPlanStep>(0);
	const [submitError, setSubmitError] = useState("");
	const [form] = Form.useForm<AccessPlanFormValues>();
	const submitLockRef = useRef(false);
	const wizard = useAccessPlanWizard({ kind, editId, form });
	const watchedValues = Form.useWatch([], form);
	const values = { ...initialValues, ...form.getFieldsValue(true), ...(watchedValues || {}) } as AccessPlanFormValues;
	const sourceName = wizard.sourceDataSources.find((item) => item.id === values.sourceDataSourceId)?.name;
	const targetName = wizard.targetDataSources.find((item) => item.id === values.targetDataSourceId)?.name;
	const listPath = kind === "file" ? "/foundation/data-sources/files" : `/foundation/data-sources/${kind}`;

	// biome-ignore lint/correctness/useExhaustiveDependencies: changing the route edit target or access kind must restart the wizard at its first step.
	useEffect(() => {
		setCurrentStep(0);
	}, [editId, kind]);

	const validateCurrentStep = async () => {
		if (wizard.uploadingFile) throw new Error("文件仍在上传解析，请等待完成后继续");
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
			if (kind === "database" && values.tableSelectionMode === "manual" && !values.selectedTables.length) {
				throw new Error("请选择需要接入的源表");
			}
			if (kind === "api") {
				await form.validateFields(["apiMethod", "apiResourcePath"]);
				requireSafeApiResourcePath(values.apiResourcePath);
			}
			if (values.modelTarget && values.modelTargetUnavailable) throw new Error(MODEL_TARGET_UNAVAILABLE_MESSAGE);
			if (kind === "file" && (values.fileAppendToModel || values.modelTarget)) {
				if (!values.modelTarget) throw new Error("请选择要追加写入的模型表");
				const columns = wizard.fileUploadResult?.columns || [];
				const issues = modelTargetColumnIssues(columns, values.modelTarget);
				if (issues.length) throw new ModelTargetColumnsError(issues);
				const issue = validateFileTargetColumns(columns)[0];
				if (issue) throw new Error(issue.message);
			} else if (kind === "file") {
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
		if (values.modelTarget && values.modelTargetUnavailable) throw new Error(MODEL_TARGET_UNAVAILABLE_MESSAGE);
		if (kind === "file" && values.modelTarget) {
			// Checked in step 2 already; repeated before saving in case the file was re-parsed since.
			const issues = modelTargetColumnIssues(wizard.fileUploadResult?.columns || [], values.modelTarget);
			if (issues.length) throw new ModelTargetColumnsError(issues);
		}
		const fields: Array<keyof AccessPlanFormValues> = ["targetDataSourceId", "scheduleType"];
		if (values.scheduleType === "cron") fields.push("scheduleCron");
		if (kind !== "file" && values.syncMode === "incremental") fields.push("incrementalColumn");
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

	const submit = async () => {
		let result: Awaited<ReturnType<typeof wizard.submit>>;
		if (!acquireSingleFlight(submitLockRef)) return;
		setSubmitError("");
		try {
			await validateCurrentStep();
			result = await wizard.submit();
		} catch (error: unknown) {
			const message = safeAccessPlanErrorMessage(error, "接入任务保存失败，请核对配置后重试；当前输入已保留。");
			setSubmitError(message);
			toast.error(message);
			return;
		} finally {
			releaseSingleFlight(submitLockRef);
		}
		toast.success(result.updated ? "接入计划已更新并生效" : "接入计划已保存并生效");
		if (result.taskId)
			router.push(`/foundation/data-sources/access/${result.taskId}${executeAfterSave ? "?confirm=execute" : ""}`);
		else router.push(listPath);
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
						description={`在第一步上传新文件，其余配置沿用原任务；保存后回到任务详情，确认即执行。当前写入方式：${
							values.fileLoadMode === "replace_scope"
								? "按业务范围和期次替换"
								: values.fileLoadMode === "append"
									? "追加（保留以前的文件）"
									: "替换（只替换本任务以前导入的数据）"
						}，可在第二步修改。`}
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
					<Steps current={currentStep} items={STEP_ITEMS} responsive />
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
								/>
							</Space>
						) : null}
					</div>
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
				</Form>
			</div>
		</div>
	);
}
