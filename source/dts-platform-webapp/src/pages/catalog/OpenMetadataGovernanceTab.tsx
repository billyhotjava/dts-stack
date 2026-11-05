import { Alert, Button, Collapse, Descriptions, Form, Input, message, Select, Tag } from "antd";
import { useEffect, useMemo, useRef, useState } from "react";
import { getGovernanceControlPolicy } from "@/api/governanceControlPolicyApi";
import {
	type ClassificationFactView,
	getCatalogClassificationFacts,
	raiseCatalogClassificationManualFloor,
	updateCatalogAssetV2Governance,
} from "@/api/platformApi";
import { type DeptDto, listDepartments } from "@/api/services/deptService";
import { resolveDirectoryUser, searchUsers, type UserDirectoryEntry } from "@/api/services/userDirectoryService";
import { AssetTagPanel } from "@/components/catalog/tags/AssetTagPanel";
import type { CatalogDomainOption } from "@/hooks/useCatalogDomainOptions";
import { useUserInfo } from "@/store/userStore";
import { LIFECYCLE_STATUS_DICT, resolveEnumLabel } from "./assets/assetEnumLabels";
import { classificationText } from "./assets/assetPageShared";
import { ASSET_WAREHOUSE_LAYER_SELECT_OPTIONS } from "./assets/assetWarehouseLayers";
import {
	defaultOwnerFields,
	deptForOwner,
	deptSelectOptions,
	isServiceOwner,
	normalizeOwnerDept,
	ownerLeavesDept,
	ownerSelectOptions,
} from "./governanceOwnerModel";

const LEVELS = [
	{ label: "公开", value: "PUBLIC" },
	{ label: "内部", value: "INTERNAL" },
	{ label: "秘密", value: "SECRET" },
	{ label: "机密", value: "CONFIDENTIAL" },
];
const LEVEL_RANK: Record<string, number> = {
	PUBLIC: 1,
	INTERNAL: 2,
	SECRET: 3,
	CONFIDENTIAL: 4,
};

type Props = {
	assetType: string;
	assetKey: string;
	canTag: boolean;
	dataset: Record<string, any>;
	domainOptions: CatalogDomainOption[];
	domainLoading: boolean;
	domainError: unknown;
	onChanged: (next: Record<string, any>) => void;
	onOpenLifecycle: () => void;
};

export function OpenMetadataGovernanceTab({
	assetType,
	assetKey,
	canTag,
	dataset,
	domainOptions,
	domainLoading,
	domainError,
	onChanged,
	onOpenLifecycle,
}: Props) {
	const [form] = Form.useForm();
	const [saving, setSaving] = useState(false);
	const [relaxed, setRelaxed] = useState<boolean | null>(null);
	const [policyError, setPolicyError] = useState(false);
	useEffect(() => {
		let live = true;
		void getGovernanceControlPolicy()
			.then((policy) => {
				if (live) setRelaxed(policy.relaxed);
			})
			.catch(() => {
				if (live) setPolicyError(true);
			});
		return () => {
			live = false;
		};
	}, []);
	const [raisingFloor, setRaisingFloor] = useState(false);
	const [fact, setFact] = useState<ClassificationFactView | null>(null);
	const [floorDraft, setFloorDraft] = useState("");
	const [floorReason, setFloorReason] = useState("");
	const userInfo = useUserInfo();
	const [departments, setDepartments] = useState<DeptDto[]>([]);
	const [directoryUsers, setDirectoryUsers] = useState<UserDirectoryEntry[]>([]);
	const [directoryLoading, setDirectoryLoading] = useState(true);
	const [directoryError, setDirectoryError] = useState(false);
	const [directoryRetry, setDirectoryRetry] = useState(0);
	const initialized = useRef({ asset: "", owner: false });
	const ownershipEdited = useRef(false);
	const loadedDirectory = useRef("");
	// Contract metadata reloads after saves; only a different asset resets this draft.
	const assetIdentity = String(dataset.id);
	const selectedDept = Form.useWatch("ownerDept", form);
	const selectedOwner = Form.useWatch("businessOwner", form);

	useEffect(() => {
		if (initialized.current.asset !== assetIdentity) {
			initialized.current = { asset: assetIdentity, owner: false };
			ownershipEdited.current = false;
			form.resetFields();
			form.setFieldsValue({
				domainId: dataset.domainId,
				warehouseLayer: dataset.warehouseLayer,
				businessOwner: isServiceOwner(dataset.owner) ? undefined : dataset.owner,
				ownerDept: dataset.ownerDept,
				securityPolicyRefs: dataset.securityPolicyRefs,
			});
		}
		if (
			!initialized.current.owner &&
			!directoryLoading &&
			!directoryError &&
			userInfo.username &&
			loadedDirectory.current === `${assetIdentity}:${userInfo.username}`
		) {
			form.setFieldsValue(defaultOwnerFields(dataset, userInfo, directoryUsers, departments));
			initialized.current.owner = true;
		}
	}, [assetIdentity, dataset, form, userInfo, directoryUsers, departments, directoryLoading, directoryError]);

	useEffect(() => {
		let cancelled = false;
		setDirectoryLoading(true);
		setDirectoryError(false);
		const principalKeys = [
			...new Set(
				[dataset.owner, userInfo.username].filter((key): key is string => Boolean(key?.trim()) && !isServiceOwner(key)),
			),
		];
		void Promise.all([
			listDepartments(undefined, { strict: true }),
			searchUsers(undefined, { strict: true }),
			Promise.all(principalKeys.map((key) => resolveDirectoryUser(key))),
		])
			.then(([depts, users, exact]) => {
				if (cancelled) return;
				if (!depts.length) throw new Error("No organization directory available");
				const byName = new Map(users.map((user) => [user.username, user]));
				for (const user of exact)
					if (user && !byName.has(user.username)) byName.set(user.username, { ...user, disabled: true });
				loadedDirectory.current = `${assetIdentity}:${userInfo.username}`;
				setDepartments(depts);
				setDirectoryUsers([...byName.values()]);
			})
			.catch(() => {
				if (!cancelled) setDirectoryError(true);
			})
			.finally(() => {
				if (!cancelled) setDirectoryLoading(false);
			});
		return () => {
			cancelled = true;
		};
	}, [assetIdentity, userInfo.username, directoryRetry]);

	const deptOptions = useMemo(
		() => deptSelectOptions(departments, selectedDept, directoryUsers),
		[departments, selectedDept, directoryUsers],
	);
	const ownerOptions = useMemo(
		() => ownerSelectOptions(directoryUsers, selectedDept, selectedOwner, departments),
		[directoryUsers, selectedDept, selectedOwner, departments],
	);
	const searchOwners = async (keyword: string) => {
		try {
			const found = await searchUsers(keyword, { strict: true });
			setDirectoryUsers((current) => [
				...current,
				...found.filter((user) => !current.some((known) => known.username === user.username)),
			]);
		} catch {
			message.error("人员搜索暂不可用，请稍后重试；已选人员已保留。");
		}
	};
	const onOwnerFieldsChange = (changed: Record<string, unknown>) => {
		if ("businessOwner" in changed || "ownerDept" in changed) ownershipEdited.current = true;
		if ("businessOwner" in changed) {
			const dept = deptForOwner(directoryUsers, changed.businessOwner as string | undefined, departments);
			if (changed.businessOwner) form.setFieldValue("ownerDept", dept);
		}
		if (
			"ownerDept" in changed &&
			ownerLeavesDept(directoryUsers, form.getFieldValue("businessOwner"), changed.ownerDept as string, departments)
		) {
			form.setFieldValue("businessOwner", undefined);
		}
	};

	useEffect(() => {
		if (!assetKey) {
			setFact(null);
			setFloorDraft("");
			return;
		}
		let cancelled = false;
		void getCatalogClassificationFacts([{ subjectType: "ASSET", subjectKey: assetKey }])
			.then((facts) => {
				if (cancelled) return;
				const next = Array.isArray(facts) ? facts[0] || null : null;
				setFact(next);
				setFloorDraft(String(next?.manualFloor || ""));
			})
			.catch(() => {
				if (!cancelled) {
					setFact(null);
					setFloorDraft("");
				}
			});
		return () => {
			cancelled = true;
		};
	}, [assetKey]);

	const saveGovernance = async () => {
		const values = await form.validateFields();
		const writeOwnership = ownershipEdited.current || (!dataset.owner?.trim() && !directoryError);
		if (writeOwnership) {
			if (directoryError || directoryLoading) {
				message.error("人员及部门目录尚未就绪，请重试后再修改归属。");
				return;
			}
			if (
				values.businessOwner &&
				ownerLeavesDept(directoryUsers, values.businessOwner, values.ownerDept, departments)
			) {
				message.error("业务负责人与归属部门不匹配，请重新选择。");
				return;
			}
			values.businessOwner = values.businessOwner?.trim() || "";
			values.ownerDept = normalizeOwnerDept(departments, values.ownerDept) || values.ownerDept?.trim() || "";
		} else {
			delete values.businessOwner;
			delete values.ownerDept;
		}
		setSaving(true);
		try {
			const detail: any = await updateCatalogAssetV2Governance(String(dataset.id), values);
			const asset = detail?.asset || {};
			const nextDomainId = asset.domainId ?? values.domainId ?? dataset.domainId;
			const nextDomainName = domainOptions.find((option) => option.key === nextDomainId)?.name;
			const nextOwner = Object.prototype.hasOwnProperty.call(asset, "owner")
				? asset.owner
				: Object.prototype.hasOwnProperty.call(asset, "businessOwner")
					? asset.businessOwner
					: writeOwnership
						? values.businessOwner || null
						: dataset.owner;
			const nextDept = Object.prototype.hasOwnProperty.call(asset, "ownerDept")
				? asset.ownerDept
				: writeOwnership
					? values.ownerDept || null
					: dataset.ownerDept;
			onChanged({
				...dataset,
				domainId: nextDomainId,
				domainName: nextDomainName ?? dataset.domainName,
				warehouseLayer: asset.warehouseLayer ?? values.warehouseLayer ?? dataset.warehouseLayer,
				ownerDept: nextDept,
				owner: nextOwner,
				governanceStatus: asset.governanceStatus ?? dataset.governanceStatus,
				securityPolicyRefs: asset.securityPolicyRefs ?? values.securityPolicyRefs ?? dataset.securityPolicyRefs,
			});
			form.setFieldsValue({
				businessOwner: isServiceOwner(nextOwner) ? undefined : nextOwner || undefined,
				ownerDept: nextDept || undefined,
			});
			ownershipEdited.current = false;
			message.success("治理信息已保存");
		} finally {
			setSaving(false);
		}
	};

	const effectiveLevel = String(fact?.effectiveLevel || dataset.classification || "").toUpperCase();
	const raiseManualFloor = async () => {
		const candidate = floorDraft.trim().toUpperCase();
		if (!assetKey || !fact?.sealed) {
			message.error("当前资产缺少已封存的密级事实，不能提升人工下限");
			return;
		}
		if (!candidate) {
			message.warning("请选择新的人工密级下限");
			return;
		}
		if ((LEVEL_RANK[candidate] || 0) < (LEVEL_RANK[effectiveLevel] || 0)) {
			message.error("人工密级下限不能低于当前有效密级");
			return;
		}
		if (floorReason.trim().length < 5) {
			message.warning("升密原因至少填写 5 个字符");
			return;
		}
		setRaisingFloor(true);
		try {
			const result = await raiseCatalogClassificationManualFloor({
				subjectType: "ASSET",
				subjectKey: assetKey,
				candidateLevel: candidate,
				triggerRef: "asset-detail-governance",
				evidenceJson: JSON.stringify({ reason: floorReason.trim(), source: "DatasetDetailPage" }),
			});
			setFact((current) => ({
				subjectType: "ASSET",
				subjectKey: assetKey,
				sealed: true,
				...current,
				manualFloor: candidate,
				effectiveLevel: result.effectiveLevel,
				snapshotId: result.sealId,
				snapshotVersion: result.snapshotVersion,
				sealedAt: result.sealedAt,
				propagationStatus: result.propagationStatus,
			}));
			onChanged({ ...dataset, classification: result.effectiveLevel });
			setFloorReason("");
			message.success(`人工密级下限已提升，有效密级为 ${classificationText(result.effectiveLevel)}`);
		} catch (error) {
			if ((error as { response?: { status?: number } })?.response?.status === 409) {
				try {
					const facts = await getCatalogClassificationFacts([{ subjectType: "ASSET", subjectKey: assetKey }]);
					const current = facts[0] || null;
					setFact(current);
					setFloorDraft(current?.effectiveLevel || "");
					message.warning("密级已发生变化，请按当前有效密级重新选择；其他输入已保留。");
				} catch {
					setFact(null);
					setFloorDraft("");
					message.error("当前密级读取失败，请刷新后重试。");
				}
			} else {
				message.error("人工密级下限保存失败，请检查权限后重试。");
			}
		} finally {
			setRaisingFloor(false);
		}
	};

	return (
		<div className="space-y-4 py-2">
			<section className="rounded-xl border border-slate-200 bg-white p-4 sm:p-5">
				<div className="mb-4">
					<h3 className="text-base font-semibold text-slate-900">治理归属</h3>
					<p className="mt-1 text-sm text-slate-500">维护资产在目录中的业务归属、负责人和数仓分层。</p>
				</div>
				{domainError ? (
					<Alert
						type="warning"
						showIcon
						className="mb-4"
						message="业务归属数据域暂时无法加载"
						description="请稍后刷新页面重试；其他治理信息仍可继续维护。"
					/>
				) : null}
				{directoryError ? (
					<Alert
						type="warning"
						showIcon
						message="人员及部门目录暂不可用，已有归属已保留。"
						action={
							<Button size="small" onClick={() => setDirectoryRetry((value) => value + 1)}>
								重试
							</Button>
						}
					/>
				) : null}
				{!ownershipEdited.current &&
				(isServiceOwner(dataset.owner) ||
					(!directoryLoading &&
						!directoryError &&
						dataset.owner &&
						!directoryUsers.some((user) => user.username === dataset.owner || user.id === dataset.owner))) ? (
					<Alert type="warning" showIcon message="历史负责人不是有效的目录人员，请确认并选择业务负责人。" />
				) : null}
				{selectedOwner &&
				selectedDept &&
				!directoryLoading &&
				!directoryError &&
				ownerLeavesDept(directoryUsers, selectedOwner, selectedDept, departments) ? (
					<Alert type="warning" showIcon message="业务负责人与归属部门不匹配，请重新选择后保存。" />
				) : null}
				<Form form={form} layout="vertical" onValuesChange={onOwnerFieldsChange}>
					<div className="grid gap-x-4 md:grid-cols-2">
						<Form.Item
							label="业务归属数据域"
							name="domainId"
							extra="用于资产目录归属、检索筛选和治理统计；不等同于数据建模中的应用主题域。"
						>
							<Select
								showSearch
								optionFilterProp="label"
								loading={domainLoading}
								disabled={Boolean(domainError)}
								placeholder="请选择资产所属数据域"
								options={domainOptions.map((option) => ({ label: option.label, value: option.key }))}
								notFoundContent={domainLoading ? "正在加载数据域..." : "暂无可用数据域"}
							/>
						</Form.Item>
						<Form.Item
							label="业务负责人"
							name="businessOwner"
							extra="未指定时默认当前登录人；已保存的负责人保持不变。选择人员会同步其所属部门。"
						>
							<Select
								allowClear
								showSearch
								optionFilterProp="label"
								loading={directoryLoading}
								disabled={directoryLoading || directoryError}
								placeholder="请选择业务负责人"
								options={ownerOptions}
								onSearch={(keyword) => void searchOwners(keyword)}
								notFoundContent={directoryLoading ? "正在加载人员..." : "该部门下暂无可选人员"}
							/>
						</Form.Item>
						<Form.Item label="归属部门" name="ownerDept" extra="切换部门后，业务负责人只列出该部门人员。">
							<Select
								allowClear
								showSearch
								optionFilterProp="label"
								loading={directoryLoading}
								disabled={directoryLoading || directoryError}
								placeholder="请选择归属部门"
								options={deptOptions}
								notFoundContent={directoryLoading ? "正在加载部门..." : "暂无可选部门"}
							/>
						</Form.Item>
						<Form.Item
							label="仓库分层"
							name="warehouseLayer"
							extra="资产分层与数仓规划分层的对应关系见选项括号内说明。"
						>
							<Select allowClear placeholder="请选择数仓分层" options={ASSET_WAREHOUSE_LAYER_SELECT_OPTIONS} />
						</Form.Item>
					</div>
					<Form.Item label="权限、脱敏与行过滤引用" name="securityPolicyRefs">
						<Input.TextArea rows={3} placeholder="例如 grant:<id>, masking:<id>, row-filter:<id>，或 JSON 引用清单" />
					</Form.Item>
					<Button type="primary" onClick={() => void saveGovernance()} loading={saving} disabled={directoryLoading}>
						保存治理信息
					</Button>
				</Form>
			</section>
			{assetType && assetKey ? (
				<AssetTagPanel assetType={assetType} assetKey={assetKey} canEdit={canTag} />
			) : (
				<Alert
					type="info"
					showIcon
					message="业务数据标签暂不可维护"
					description="资产身份合同尚未就绪，请先完成资产同步或映射。"
				/>
			)}
			<Alert
				type="info"
				showIcon
				message={
					policyError
						? "生命周期处理策略读取失败，请进入工作台重试"
						: relaxed === null
							? "正在读取生命周期处理策略"
							: relaxed
								? "生命周期变更由有权限者确认执行"
								: "生命周期变更需要审批"
				}
				description={`当前状态：${resolveEnumLabel(LIFECYCLE_STATUS_DICT, dataset.lifecycleStatus, "未设置")}。归档、临时销毁、恢复和永久销毁需进入统一工作台。`}
				action={<Button onClick={onOpenLifecycle}>打开密级与生命周期</Button>}
			/>
			<Collapse
				items={[
					{
						key: "classification-floor",
						label: "高级治理：提升人工密级下限",
						children: (
							<div className="space-y-3">
								<Descriptions bordered size="small" column={2}>
									<Descriptions.Item label="来源声明">{classificationText(fact?.declaredLevel)}</Descriptions.Item>
									<Descriptions.Item label="当前有效密级">
										<Tag color={effectiveLevel ? "orange" : "red"}>{classificationText(effectiveLevel)}</Tag>
									</Descriptions.Item>
									<Descriptions.Item label="当前人工下限">
										{fact?.manualFloor ? classificationText(fact.manualFloor) : "未设置"}
									</Descriptions.Item>
									<Descriptions.Item label="快照版本">v{fact?.snapshotVersion ?? 0}</Descriptions.Item>
								</Descriptions>
								{fact ? null : (
									<Alert
										type="warning"
										showIcon
										message="密级事实暂不可用"
										description="请先完成资产映射与密级封存；在事实加载成功前不能设置人工密级下限。"
									/>
								)}
								<div className="grid gap-3 md:grid-cols-2">
									<div className="space-y-1">
										<span className="text-sm text-slate-700">人工密级下限</span>
										<Select
											className="w-full"
											value={floorDraft || undefined}
											placeholder="只能选择当前有效密级或更高级别"
											disabled={!fact?.sealed || raisingFloor}
											onChange={setFloorDraft}
											options={LEVELS.map((option) => ({
												...option,
												disabled: (LEVEL_RANK[option.value] || 0) < (LEVEL_RANK[effectiveLevel] || 0),
											}))}
										/>
									</div>
									<div className="space-y-1">
										<span className="text-sm text-slate-700">升密原因</span>
										<Input.TextArea
											rows={2}
											maxLength={200}
											showCount
											value={floorReason}
											placeholder="说明业务依据和影响范围，至少 5 个字符"
											onChange={(event) => setFloorReason(event.target.value)}
										/>
									</div>
								</div>
								<Button
									type="primary"
									loading={raisingFloor}
									disabled={!fact?.sealed || !floorDraft || floorDraft === fact?.manualFloor}
									onClick={() => void raiseManualFloor()}
								>
									确认提升人工下限
								</Button>
							</div>
						),
					},
				]}
			/>
			{dataset.__legacyDatasetId ? (
				<Alert type="info" showIcon message="质量运行、治理健康和关联指标已移到“质量与SLA”页。" />
			) : (
				<Alert type="warning" showIcon message="未映射到 legacy dataset，治理健康和质量规则暂不可用。" />
			)}
		</div>
	);
}
