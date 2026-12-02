import { useEffect, useMemo, useRef, useState } from "react";
import { confirmDataMart, createDataMart, listDataMarts, retireDataMart, updateDataMart } from "@/api/dataMartApi";
import {
	createBusinessProcessApi,
	type Sprint64BusinessProcess,
	updateBusinessProcessApi,
} from "@/api/sprint64GovernanceApi";
import {
	confirmSubjectDomain,
	createSubjectDomain,
	retireSubjectDomain,
	updateSubjectDomain,
} from "@/api/subjectDomainApi";
import { createWarehouseLayer, type WarehouseLayerView } from "@/api/warehouseLayerApi";
import type { DataMartStatus, DataMartView } from "@/features/modeling/contracts/dataMartContract";
import type { SubjectDomainStatus, SubjectDomainView } from "@/features/modeling/contracts/subjectDomainContract";
import { confirmDialog } from "@/utils/confirmDialog";
import { Button } from "./PrototypePrimitives";
import { listPlanningCatalogDomains, type PlanningCatalogDomain } from "./services/planningCatalogDomainService";
import { normalizeModelingRequestFailure } from "./services/planningProjectionService";
import {
	filterValidParentCandidates,
	type HierarchicalSubjectDomainView,
	listSubjectDomainParentCandidates,
	normalizeSubjectDomainNodeType,
	orderSubjectDomainsHierarchically,
	SUBJECT_DOMAIN_NODE_TYPE_OPTIONS,
	type SubjectDomainNodeType,
	subjectDomainNodeTypeLabel,
	toCreateSubjectDomainPayload,
	toUpdateSubjectDomainPayload,
} from "./services/subjectDomainHierarchyService";

const DATA_MART_STATUS_LABEL: Record<DataMartStatus, string> = {
	DRAFT: "草稿",
	CURRENT: "已确认",
	RETIRED: "已退役",
};

const SUBJECT_DOMAIN_STATUS_LABEL: Record<SubjectDomainStatus, string> = {
	DRAFT: "草稿",
	CURRENT: "已确认",
	RETIRED: "已退役",
};

const SYSTEM_LAYER_GROUP: Record<string, string> = {
	ODS_RAW: "贴源层",
	ODS_STANDARDIZED: "贴源层",
	STG: "贴源层",
	DWD: "公共层",
	DWS: "公共层",
	ADS: "应用层",
};

const WAREHOUSE_MODEL_TYPE_LABEL: Record<string, string> = {
	SOURCE: "贴源表",
	DIMENSION: "维度",
	FACT: "明细表",
	SUMMARY: "汇总表",
	APPLICATION: "应用表",
};

const SYSTEM_LAYER_MODEL_TYPES: Record<string, string> = {
	ODS_RAW: "仅规划展示",
	ODS_STANDARDIZED: "仅规划展示",
	STG: "仅规划展示",
	DWD: "维度 / 维度表 / 明细表",
	DWS: "汇总表",
	ADS: "应用表 / 维度表",
};

const asWarehouseLayer = (value: unknown): WarehouseLayerView | null =>
	value && typeof value === "object" && "systemLayerCode" in value ? (value as WarehouseLayerView) : null;

const asDataMart = (value: unknown): DataMartView | null =>
	value && typeof value === "object" && "checksum" in value ? (value as DataMartView) : null;

const asSubjectDomain = (value: unknown): SubjectDomainView | null =>
	value && typeof value === "object" && "martId" in value ? (value as SubjectDomainView) : null;

export function BusinessProcessForm({
	initial,
 initialDomainId="",
	canMaintain,
	onDone,
}: {
	initial: unknown;
 initialDomainId?:string;
	canMaintain: boolean;
	onDone: (message: string) => Promise<void>;
}) {
	const process = useMemo(
		() =>
			initial && typeof initial === "object" && "processId" in initial ? (initial as Sprint64BusinessProcess) : null,
		[initial],
	);
	const editable = canMaintain && process?.lifecycleStatus !== "RETIRED";
	const [domains, setDomains] = useState<PlanningCatalogDomain[]>([]);
	const [domainId, setDomainId] = useState("");
	const [processId, setProcessId] = useState("");
	const [name, setName] = useState("");
	const [description, setDescription] = useState("");
	const [busy, setBusy] = useState(false);
	const [error, setError] = useState("");

	useEffect(() => {
		let active = true;
		setDomainId(process?.domainId || initialDomainId);
		setProcessId(process?.processId || "");
		setName(process?.name || "");
		setDescription(process?.description || "");
		setError("");
		void listPlanningCatalogDomains()
			.then((items) => {
				if (active) {
					setDomains(items);
					setDomainId((current) => (items.some((d) => d.id === current) ? current : ""));
				}
			})
			.catch((cause) => {
				if (active) setError(normalizeModelingRequestFailure(cause, "数据域读取失败。").message);
			});
		return () => {
			active = false;
		};
	}, [process,initialDomainId]);

	const save = async () => {
		if (!editable || busy) return;
		if (!domainId || !processId.trim() || !name.trim()) return setError("请补齐数据域、英文缩写和中文名称");
		setBusy(true);
		setError("");
		try {
			const data = {
				name: name.trim(),
				description: description.trim() || undefined,
			};
			if (process) {
				await updateBusinessProcessApi(process.domainId, process.processId, data);
			} else {
				await createBusinessProcessApi(domainId, { processId: processId.trim(), ...data });
			}
			await onDone(process ? "业务过程已更新" : "业务过程已创建");
		} catch (cause) {
			setError(normalizeModelingRequestFailure(cause, process ? "业务过程更新失败。" : "业务过程创建失败。").message);
		} finally {
			setBusy(false);
		}
	};

	return (
		<div className="dmx-planning-editor">
			<div className="dmx-form-grid">
				<label>
					<span className="required">英文缩写（过程编码）</span>
					<input
						disabled={!editable || busy || Boolean(process)}
						onChange={(event) => setProcessId(event.target.value)}
						value={processId}
					/>
				</label>
				<label>
					<span className="required">中文名称</span>
					<input disabled={!editable || busy} onChange={(event) => setName(event.target.value)} value={name} />
				</label>
				<label>
					<span className="required">数据域</span>
					<select
						disabled={!editable || busy || Boolean(process)}
						onChange={(event) => setDomainId(event.target.value)}
						value={domainId}
					>
						<option value="">请选择</option>
						{domains.map((item) => (
							<option key={item.id} value={item.id}>
								{item.name} · {item.code}
							</option>
						))}
					</select>
				</label>
				<label className="dmx-form-field--wide">
					<span>业务定义</span>
					<textarea
						disabled={!editable || busy}
						onChange={(event) => setDescription(event.target.value)}
						value={description}
					/>
				</label>
			</div>
			{error ? (
				<div className="dmx-inline-error" role="alert">
					{error}
				</div>
			) : null}
			<div className="dmx-catalog-actions">
				<Button disabled={!editable || busy} primary onClick={() => void save()}>
					{busy ? "处理中…" : process ? "保存修改" : "新建业务过程"}
				</Button>
			</div>
		</div>
	);
}

export function WarehouseLayerForm({
	initial,
	canMaintain,
	onDone,
}: {
	initial: unknown;
	canMaintain: boolean;
	onDone: (message: string) => Promise<void>;
}) {
	const editing = useMemo(() => asWarehouseLayer(initial), [initial]);
	const editable = canMaintain && !editing;
	const [code, setCode] = useState(editing?.code || "");
	const [name, setName] = useState(editing?.name || "");
	const [systemLayerCode, setSystemLayerCode] = useState(editing?.systemLayerCode || "DWD");
	const [description, setDescription] = useState(editing?.responsibility || "");
	const [namingPrefix, setNamingPrefix] = useState(editing?.namingPrefixes.join("、") || "");
	const [busy, setBusy] = useState(false);
	const [error, setError] = useState("");
	const [focusCodeAfterRequest, setFocusCodeAfterRequest] = useState(false);
	const codeInputRef = useRef<HTMLInputElement>(null);

	useEffect(() => {
		setCode(editing?.code || "");
		setName(editing?.name || "");
		setSystemLayerCode(editing?.systemLayerCode || "DWD");
		setDescription(editing?.responsibility || "");
		setNamingPrefix(editing?.namingPrefixes.join("、") || "");
		setError("");
	}, [editing]);

	useEffect(() => {
		if (busy || !focusCodeAfterRequest) return;
		codeInputRef.current?.focus();
		codeInputRef.current?.select();
		setFocusCodeAfterRequest(false);
	}, [busy, focusCodeAfterRequest]);

	const create = async () => {
		if (!editable || busy) return;
		const normalizedCode = code.trim().toLocaleUpperCase();
		const normalizedName = name.trim();
		const normalizedPrefix = namingPrefix.trim().toLocaleLowerCase();
		if (!/^[A-Z][A-Z0-9_]{1,63}$/.test(normalizedCode))
			return setError("分层编码只能包含大写字母、数字和下划线，且不能以数字开头");
		if (!normalizedName) return setError("分层名称不能为空");
		if (normalizedPrefix && !/^[a-z][a-z0-9_]{0,63}$/.test(normalizedPrefix)) {
			return setError("命名前缀只能包含小写字母、数字和下划线，且不能以数字开头");
		}
		setBusy(true);
		setError("");
		try {
			await createWarehouseLayer({
				code: normalizedCode,
				name: normalizedName,
				systemLayerCode: systemLayerCode as WarehouseLayerView["systemLayerCode"],
				description: description.trim() || undefined,
				namingPrefix: normalizedPrefix || undefined,
			});
			await onDone("数仓分层已创建");
		} catch (cause) {
			const failure = normalizeModelingRequestFailure(cause, "数仓分层创建失败。");
			if (failure.code === "WAREHOUSE_LAYER_CODE_CONFLICT") {
				setFocusCodeAfterRequest(true);
				setError(`分层编码 ${normalizedCode} 已存在或曾被使用，请更换一个未使用过的编码（已删除编码不能复用）。`);
			} else {
				setError(failure.message);
			}
		} finally {
			setBusy(false);
		}
	};

	return (
		<div className="dmx-planning-editor">
			<div className="dmx-form-grid">
				<label>
					<span className="required">分层编码</span>
					<input
						disabled={!editable || busy}
						onChange={(event) => setCode(event.target.value)}
						placeholder="例如：FIN_DETAIL"
						ref={codeInputRef}
						value={code}
					/>
				</label>
				<label>
					<span className="required">分层名称</span>
					<input
						disabled={!editable || busy}
						onChange={(event) => setName(event.target.value)}
						placeholder="例如：财务明细层"
						value={name}
					/>
				</label>
				<label>
					<span className="required">所属系统类型</span>
					<select
						disabled={!editable || busy}
						onChange={(event) => setSystemLayerCode(event.target.value as WarehouseLayerView["systemLayerCode"])}
						value={systemLayerCode}
					>
						<option value="ODS_RAW">原始接入层 · ODS_RAW</option>
						<option value="ODS_STANDARDIZED">标准化接入层 · ODS_STANDARDIZED</option>
						<option value="STG">技术过渡层 · STG</option>
						<option value="DWD">明细事实 / 维度层 · DWD</option>
						<option value="DWS">汇总服务层 · DWS</option>
						<option value="ADS">应用服务层 · ADS</option>
					</select>
				</label>
				<label>
					<span>分层归属</span>
					<input disabled value={SYSTEM_LAYER_GROUP[systemLayerCode] || "—"} />
				</label>
				<label>
					<span>模型类型</span>
					<input
						disabled
						value={
							editing
								? editing.modelTypes.map((type) => WAREHOUSE_MODEL_TYPE_LABEL[type] || type).join("、") || "—"
								: SYSTEM_LAYER_MODEL_TYPES[systemLayerCode] || "—"
						}
					/>
				</label>
				<label>
					<span>命名前缀</span>
					<input
						disabled={!editable || busy}
						onChange={(event) => setNamingPrefix(event.target.value)}
						placeholder="例如：fin_dwd_"
						value={namingPrefix}
					/>
				</label>
				<label className="dmx-form-field--wide">
					<span>加工责任</span>
					<textarea
						disabled={!editable || busy}
						onChange={(event) => setDescription(event.target.value)}
						value={description}
					/>
				</label>
			</div>
			{error ? (
				<div className="dmx-inline-error" role="alert">
					{error}
				</div>
			) : null}
			{!editing ? (
				<div className="dmx-catalog-actions">
					<Button disabled={!editable || busy} primary onClick={() => void create()}>
						{busy ? "处理中…" : "新建数仓分层"}
					</Button>
				</div>
			) : null}
		</div>
	);
}

export function DataMartForm({
	initial,
	canMaintain,
	ownerId,
	onDone,
}: {
	initial: unknown;
	canMaintain: boolean;
	ownerId: string;
	onDone: (message: string) => Promise<void>;
}) {
	const editing = useMemo(() => asDataMart(initial), [initial]);
	const [categories, setCategories] = useState<Array<{ id: string; code: string; name: string }>>([]);
	const [code, setCode] = useState(editing?.code || "");
	const [name, setName] = useState(editing?.name || "");
	const [purpose, setPurpose] = useState(editing?.purpose || "");
	const [businessCategoryIds, setBusinessCategoryIds] = useState<string[]>(() =>
		editing?.businessCategoryIds ? Array.from(new Set(editing.businessCategoryIds.filter(Boolean))) : [],
	);
	const [busy, setBusy] = useState(false);
	const [error, setError] = useState("");
	const codeInputRef = useRef<HTMLInputElement>(null);
	const [retiredId, setRetiredId] = useState<string | null>(null);
	const retired = editing?.status === "RETIRED" || Boolean(editing && retiredId === editing.id);
	const editable = canMaintain && !retired;
	const retiredMessage = "已退役的数据集市仅供查看，不能修改或保存；如需继续建设，请新建数据集市。";

	useEffect(() => {
		let active = true;
		void listPlanningCatalogDomains()
			.then((items) => {
				if (active) {
					const options = items.map((item) => ({ id: item.id, code: item.code, name: item.name }));
					setCategories(options);
					setBusinessCategoryIds((current) =>
						current.length > 0 ? current : options[0]?.id ? [options[0].id] : [],
					);
				}
			})
			.catch((cause) => {
				if (active) setError(normalizeModelingRequestFailure(cause, "数据域读取失败。").message);
			});
		return () => {
			active = false;
		};
	}, []);

	const categoryById = useMemo(() => new Map(categories.map((item) => [item.id, item])), [categories]);

	const save = async () => {
		if (!canMaintain) return setError("当前账号无数据集市维护权限");
		if (retired) return setError(retiredMessage);
		if (!ownerId) return setError("当前登录身份缺少人员 ID，不能维护数据集市");
		const selectedCategoryIds = Array.from(new Set(businessCategoryIds.map((item) => item.trim()).filter(Boolean)));
		if (!code.trim() || !name.trim() || !purpose.trim() || selectedCategoryIds.length === 0) {
			return setError("请补齐编码、名称、用途和关联数据域");
		}
		const normalizedCode = code.trim().toUpperCase();
		if (!editing && !/^[A-Z][A-Z0-9_]{1,63}$/.test(normalizedCode)) {
			setError("英文缩写须为 2-64 位，以字母开头，仅使用字母、数字和下划线，例如 RISK_MART_V1_0。");
			codeInputRef.current?.focus();
			return;
		}
		setBusy(true);
		setError("");
		try {
			if (editing)
				await updateDataMart(editing, {
					name: name.trim(),
					purpose: purpose.trim(),
					ownerId: editing.ownerId || ownerId,
					businessCategoryIds: selectedCategoryIds,
				});
			else
				await createDataMart({
					code: normalizedCode,
					name: name.trim(),
					purpose: purpose.trim(),
					ownerId,
					businessCategoryIds: selectedCategoryIds,
					idempotencyKey: crypto.randomUUID(),
				});
			await onDone(editing ? "数据集市已更新" : "数据集市已创建");
		} catch (cause) {
			const failure = normalizeModelingRequestFailure(cause, "数据集市保存失败。");
			if (editing && failure.code === "DATA_MART_RETIRED_IMMUTABLE") {
				setRetiredId(editing.id);
				setError(retiredMessage);
			} else setError(failure.message);
		} finally {
			setBusy(false);
		}
	};

	const confirmPublish = async () => {
		if (!canMaintain) return setError("当前账号无数据集市确认权限");
		if (!editing || editing.status !== "DRAFT") return;
		if (
			!(await confirmDialog({
				title: "确认发布数据集市",
				content: `确认发布数据集市“${editing.name}”？发布后可纳入建设规划基线。`,
				okText: "确认发布",
			}))
		)
			return;
		setBusy(true);
		setError("");
		try {
			await confirmDataMart(editing);
			await onDone("数据集市已确认发布");
		} catch (cause) {
			setError(normalizeModelingRequestFailure(cause, "数据集市确认发布失败。").message);
		} finally {
			setBusy(false);
		}
	};

	const retire = async () => {
		if (!canMaintain) return setError("当前账号无数据集市退役权限");
		if (
			!editing ||
			!(await confirmDialog({
				title: "确认退役数据集市",
				content: `确认退役数据集市“${editing.name}”？`,
				okText: "退役",
				danger: true,
			}))
		)
			return;
		setBusy(true);
		setError("");
		try {
			await retireDataMart(editing);
			await onDone("数据集市已退役");
		} catch (cause) {
			setError(normalizeModelingRequestFailure(cause, "数据集市退役失败。").message);
		} finally {
			setBusy(false);
		}
	};

	const effectiveStatus = retired ? "RETIRED" : editing?.status;
	const statusTone = effectiveStatus === "CURRENT" ? "success" : effectiveStatus === "DRAFT" ? "warning" : "neutral";

	return (
		<div className="dmx-planning-editor">
			{editing && effectiveStatus ? (
				<div className="dmx-planning-status-bar">
					<div className="dmx-planning-status-bar__meta">
						<span>状态</span>
						<span className={`dmx-status dmx-status--${statusTone}`}>{DATA_MART_STATUS_LABEL[effectiveStatus]}</span>
					</div>
					{editing.code ? <span className="dmx-planning-status-bar__code">{editing.code}</span> : null}
				</div>
			) : null}
			{retired ? <div className="dmx-capability-note">{retiredMessage}</div> : null}
			<div className="dmx-form-grid" style={{ alignItems: "start" }}>
				<label>
					<span className="required">英文缩写</span>
					<input
						disabled={Boolean(editing) || !editable || busy}
						placeholder="例如 RISK_MART_V1_0"
						ref={codeInputRef}
						onChange={(event) => setCode(event.target.value)}
						value={code}
					/>
				</label>
				<label>
					<span className="required">中文名称</span>
					<input disabled={!editable || busy} onChange={(event) => setName(event.target.value)} value={name} />
				</label>
				<label className="dmx-form-field--wide">
					<span className="required">关联数据域</span>
					<select
						aria-label="关联数据域"
						disabled={!editable || busy}
						multiple
						onChange={(event) => {
							const next = Array.from(event.currentTarget.selectedOptions, (option) => option.value).filter(Boolean);
							setBusinessCategoryIds(Array.from(new Set(next)));
						}}
						size={Math.min(Math.max(categories.length, 3), 6)}
						value={businessCategoryIds}
					>
						{businessCategoryIds
							.filter((id) => !categoryById.has(id))
							.map((id) => (
								<option key={id} value={id}>
									已关联数据域（{id.slice(0, 8)}）
								</option>
							))}
						{categories.map((item) => (
							<option key={item.id} value={item.id}>
								{item.name} · {item.code}
							</option>
						))}
					</select>
					<small className="dmx-capability-note">
						支持多选关联多个数据域（按住 Ctrl / Command 多选，已选 {businessCategoryIds.length} 项）。
					</small>
				</label>
				{businessCategoryIds.length > 0 ? (
					<div className="dmx-form-field--wide" style={{ display: "flex", flexWrap: "wrap", gap: 6 }}>
						{businessCategoryIds.map((id) => {
							const item = categoryById.get(id);
							return (
								<span
									key={id}
									style={{
										display: "inline-flex",
										alignItems: "center",
										gap: 6,
										padding: "2px 8px",
										borderRadius: 4,
										background: "#eef4ff",
										color: "#2557c7",
										fontSize: 12,
									}}
								>
									<span>{item ? `${item.name} · ${item.code}` : id}</span>
									{editable && !busy && businessCategoryIds.length > 1 ? (
										<button
											aria-label={`移除数据域 ${item?.name || id}`}
											onClick={() => setBusinessCategoryIds((prev) => prev.filter((entry) => entry !== id))}
											style={{
												border: 0,
												background: "transparent",
												color: "inherit",
												cursor: "pointer",
												padding: 0,
												lineHeight: 1,
											}}
											type="button"
										>
											×
										</button>
									) : null}
								</span>
							);
						})}
					</div>
				) : null}
				<label className="dmx-form-field--wide">
					<span className="required">用途说明</span>
					<textarea disabled={!editable || busy} onChange={(event) => setPurpose(event.target.value)} value={purpose} />
				</label>
			</div>
			{error ? (
				<div className="dmx-inline-error" role="alert">
					{error}
				</div>
			) : null}
			<div className="dmx-catalog-actions">
				<Button disabled={!editable || busy} primary onClick={() => void save()}>
					{busy ? "处理中…" : editing ? "保存数据集市" : "新建数据集市"}
				</Button>
				{!retired && editing && editing.status === "DRAFT" ? (
					<Button disabled={!editable || busy} onClick={() => void confirmPublish()}>
						确认发布
					</Button>
				) : null}
				{!retired && editing && editing.status === "CURRENT" ? (
					<Button danger disabled={!editable || busy} onClick={() => void retire()}>
						退役
					</Button>
				) : null}
			</div>
		</div>
	);
}

export function SubjectDomainForm({
	initial, initialMartId = "",
	canMaintain,
	onDone,
}: {
	initial: unknown; initialMartId?: string;
	canMaintain: boolean;
	onDone: (message: string) => Promise<void>;
}) {
	const editing = useMemo(() => asSubjectDomain(initial) as HierarchicalSubjectDomainView | null, [initial]);
	const editable=canMaintain && editing?.status!=="RETIRED";
	const [marts, setMarts] = useState<Array<{ id: string; name: string; code: string }>>([]);
	const [martSubjects, setMartSubjects] = useState<HierarchicalSubjectDomainView[]>([]);
	const [code, setCode] = useState(editing?.code || "");
	const [name, setName] = useState(editing?.name || "");
	const [purpose, setPurpose] = useState(editing?.purpose || "");
	const [martId, setMartId] = useState(editing?.martId || initialMartId);
	const [nodeType, setNodeType] = useState<SubjectDomainNodeType>(() =>
		normalizeSubjectDomainNodeType(editing?.nodeType),
	);
	const [parentId, setParentId] = useState<string>(editing?.parentId || "");
	const [busy, setBusy] = useState(false);
	const [error, setError] = useState("");
	const codeInputRef = useRef<HTMLInputElement>(null);

	useEffect(() => {
		let active = true;
		void listDataMarts({ limit: 100 })
			.then((items) => {
				if (active) {
					const options = items
						.filter((item) => item.status !== "RETIRED")
						.map((item) => ({ id: item.id, name: item.name, code: item.code }));
					setMarts(options);
					setMartId((current) => current || options[0]?.id || "");
				}
			})
			.catch((cause) => {
				if (active) setError(normalizeModelingRequestFailure(cause, "数据集市读取失败。").message);
			});
		return () => {
			active = false;
		};
	}, []);

	useEffect(() => {
		let active = true;
		if (!martId) {
			setMartSubjects([]);
			return () => {
				active = false;
			};
		}
		void listSubjectDomainParentCandidates(martId)
			.then((items) => {
				if (active) setMartSubjects(items);
			})
			.catch(() => {
				if (active) setMartSubjects([]);
			});
		return () => {
			active = false;
		};
	}, [martId]);

	const parentOptions = useMemo(() => {
		const valid = filterValidParentCandidates(martSubjects, martId, editing?.id);
		return orderSubjectDomainsHierarchically(valid);
	}, [martSubjects, martId, editing?.id]);

	const save = async () => {
		if (!editable) return setError("当前账号无主题域维护权限");
		if (!code.trim() || !name.trim() || !martId) return setError("请补齐编码、名称和数据集市");
		const normalizedCode = code.trim().toUpperCase();
		if (!editing && !/^[A-Z][A-Z0-9_]{1,63}$/.test(normalizedCode)) {
			setError("主题域编码须为 2-64 位，以字母开头，仅使用字母、数字和下划线，例如 RISK_DOMAIN_V1_0。");
			codeInputRef.current?.focus();
			return;
		}
		setBusy(true);
		setError("");
		try {
			if (editing)
				await updateSubjectDomain(
					editing,
					toUpdateSubjectDomainPayload(editing, {
						name: name.trim(),
						purpose: purpose.trim() || undefined,
						martId,
						parentId: parentId || null,
						nodeType,
					}),
				);
			else
				await createSubjectDomain(
					toCreateSubjectDomainPayload({
						code: normalizedCode,
						name: name.trim(),
						purpose: purpose.trim() || undefined,
						martId,
						idempotencyKey: crypto.randomUUID(),
						parentId: parentId || null,
						nodeType,
					}),
				);
			await onDone(editing ? "主题域已更新" : "主题域已创建");
		} catch (cause) {
			setError(normalizeModelingRequestFailure(cause, "主题域保存失败。").message);
		} finally {
			setBusy(false);
		}
	};

	const confirmPublish = async () => {
		if (!editable) return setError("当前账号无主题域确认权限");
		if (!editing || editing.status !== "DRAFT") return;
		if (
			!(await confirmDialog({
				title: "确认发布主题域",
				content: `确认发布主题域“${editing.name}”？`,
				okText: "确认发布",
			}))
		)
			return;
		setBusy(true);
		setError("");
		try {
			await confirmSubjectDomain(editing);
			await onDone("主题域已确认发布");
		} catch (cause) {
			setError(normalizeModelingRequestFailure(cause, "主题域确认发布失败。").message);
		} finally {
			setBusy(false);
		}
	};

	const retire = async () => {
		if (!editable) return setError("当前账号无主题域退役权限");
		if (
			!editing ||
			!(await confirmDialog({
				title: "确认退役主题域",
				content: `确认退役主题域“${editing.name}”？`,
				okText: "退役",
				danger: true,
			}))
		)
			return;
		setBusy(true);
		setError("");
		try {
			await retireSubjectDomain(editing);
			await onDone("主题域已退役");
		} catch (cause) {
			setError(normalizeModelingRequestFailure(cause, "主题域退役失败。").message);
		} finally {
			setBusy(false);
		}
	};

	const subjectStatusTone =
		editing?.status === "CURRENT" ? "success" : editing?.status === "DRAFT" ? "warning" : "neutral";

	return (
		<div className="dmx-planning-editor">
			{editing ? (
				<div className="dmx-planning-status-bar">
					<div className="dmx-planning-status-bar__meta">
						<span>状态</span>
						<span className={`dmx-status dmx-status--${subjectStatusTone}`}>
							{SUBJECT_DOMAIN_STATUS_LABEL[editing.status]}
						</span>
					</div>
					{editing.code ? <span className="dmx-planning-status-bar__code">{editing.code}</span> : null}
				</div>
			) : null}
			<div className="dmx-form-grid items-start">
				<label>
					<span className="required">主题域编码</span>
					<input
						disabled={Boolean(editing) || !editable || busy}
						onChange={(event) => setCode(event.target.value)}
						placeholder="例如：BUDGET_COCKPIT"
						ref={codeInputRef}
						value={code}
					/>
					{!editing ? (
						<small className="dmx-capability-note">
							2-64 位，以字母开头，仅使用字母、数字和下划线，例如 RISK_DOMAIN_V1_0；小写字母保存时转为大写。
						</small>
					) : null}
				</label>
				<label>
					<span className="required">主题域名称</span>
					<input disabled={!editable || busy} onChange={(event) => setName(event.target.value)} value={name} />
				</label>
				<label className="dmx-form-field--wide">
					<span className="required">数据集市</span>
					<select
						disabled={!editable || busy || Boolean(initialMartId)}
						onChange={(event) => {
							setMartId(event.target.value);
							setParentId("");
						}}
						value={martId}
					>
						<option value="">请选择</option>
						{marts.map((item) => (
							<option key={item.id} value={item.id}>
								{item.name} · {item.code}
							</option>
						))}
					</select>
				</label>
				<label>
					<span>节点层级类型</span>
					<select
						disabled={!editable || busy}
						onChange={(event) => setNodeType(normalizeSubjectDomainNodeType(event.target.value))}
						value={nodeType}
					>
						{SUBJECT_DOMAIN_NODE_TYPE_OPTIONS.map((option) => (
							<option key={option.value} value={option.value}>
								{option.label}
							</option>
						))}
					</select>
				</label>
				<label>
					<span>上级主题</span>
					<select
						disabled={!editable || busy || !martId}
						onChange={(event) => setParentId(event.target.value)}
						value={parentId}
					>
						<option value="">无（顶层节点）</option>
						{parentId && !parentOptions.some(({ item }) => item.id === parentId) ? (
							<option value={parentId}>当前上级主题（{parentId.slice(0, 8)}）</option>
						) : null}
						{parentOptions.map(({ item, depth, nodeType: itemNodeType }) => (
							<option key={item.id} value={item.id}>
								{depth > 0 ? `${"　".repeat(depth)}└ ` : ""}
								{item.name} · {item.code}（{subjectDomainNodeTypeLabel(itemNodeType)}）
							</option>
						))}
					</select>
				</label>
				<label className="dmx-form-field--wide">
					<span>用途说明</span>
					<textarea
						disabled={!editable || busy}
						onChange={(event) => setPurpose(event.target.value)}
						placeholder="选填，可补充主题域的业务用途"
						value={purpose}
					/>
				</label>
			</div>
			{error ? (
				<div className="dmx-inline-error" role="alert">
					{error}
				</div>
			) : null}
			<div className="dmx-catalog-actions">
				<Button disabled={!editable || busy} primary onClick={() => void save()}>
					{busy ? "处理中…" : editing ? "保存主题域" : "新建主题域"}
				</Button>
				{editing && editing.status === "DRAFT" ? (
					<Button disabled={!editable || busy} onClick={() => void confirmPublish()}>
						确认发布
					</Button>
				) : null}
				{editing && editing.status === "CURRENT" ? (
					<Button danger disabled={!editable || busy} onClick={() => void retire()}>
						退役
					</Button>
				) : null}
			</div>
		</div>
	);
}

export { asWarehouseLayer, asDataMart, asSubjectDomain };
