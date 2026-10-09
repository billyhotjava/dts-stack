import { modelInputIds, reconcileModelInputIdentity } from "./services/modelInputIdentity";
import { useEffect, useRef, useState } from "react";
import { listCatalogAssetsV2, listTablesByDataset } from "@/api/platformApi";
import type { ModelSpecField } from "@/features/modeling/contracts/modelSpecV2Contract";
import { Button, Modal } from "./PrototypePrimitives";
import {
	modelSourceRefFromBinding,
	type ModelSpecDraft,
	type ModelWorkbenchContext,
} from "./services/modelWorkbenchService";
import { mergeImportedFields, previewFieldSource, type FieldSourcePreview } from "./services/modelFieldSources";

const TYPES = ["STRING", "BOOLEAN", "INT", "BIGINT", "DECIMAL", "DATE", "TIMESTAMP", "TIMESTAMPTZ", "JSONB"];
const LEVELS = ["PUBLIC", "INTERNAL", "SECRET", "CONFIDENTIAL"];
const LEVEL_LABELS = ["公开", "内部", "秘密", "机密"];
type ImportRow = { selected: boolean; field: ModelSpecField; action: "skip" | "update" };
type Props = {
	mode: "import" | "association";
	draft: ModelSpecDraft;
	context: ModelWorkbenchContext;
	onApply: (draft: ModelSpecDraft) => void;
	onClose: () => void;
	onMaintainSources: () => void;
};
const messageOf = (error: any) => String(error?.response?.data?.message || error?.message || "来源读取失败，请重试");

export function ModelFieldSourceDialog({ mode, draft, context, onApply, onClose, onMaintainSources }: Props) {
	const [candidate, setCandidate] = useState("");
	const [datasets, setDatasets] = useState<{ id: string; name: string }[]>([]);
	const [page, setPage] = useState(0);
	const [hasMore, setHasMore] = useState(false);
	const [dataset, setDataset] = useState("");
	const [tables, setTables] = useState<{ id: string; name: string }[]>([]);
	const [preview, setPreview] = useState<FieldSourcePreview | null>(null);
	const [request, setRequest] = useState<Record<string, unknown> | null>(null);
	const [rows, setRows] = useState<ImportRow[]>([]);
	const [mapping, setMapping] = useState<Record<string, string>>({});
	const [alsoAssociate, setAlsoAssociate] = useState(false);
	const [acknowledged, setAcknowledged] = useState(false);
	const [busy, setBusy] = useState(false);
	const [failure, setFailure] = useState("");
	const sequence = useRef(0);
	const mounted = useRef(true);
	useEffect(() => {
		mounted.current = true;
		return () => {
			mounted.current = false;
			sequence.current++;
		};
	}, []);
	useEffect(() => {
		if (mode !== "import") return;
		let active = true;
		listCatalogAssetsV2({ page, size: 50 })
			.then((result) => {
				if (!active) return;
				const unique = new Map<string, { id: string; name: string }>();
				for (const item of result.content || []) {
					const id = String(item.legacyDatasetId || "");
					if (id) unique.set(id, { id, name: String(item.datasetName || item.displayName || id) });
				}
				setDatasets([...unique.values()]);
				setHasMore((result.content || []).length === 50);
			})
			.catch((error) => {
				if (active) setFailure(messageOf(error));
			});
		return () => {
			active = false;
		};
	}, [mode, page]);
	const owner = draft.base
		? { ownerModelSpecId: draft.base.id, ownerRevision: draft.base.revision, ownerChecksum: draft.base.checksum }
		: {};
	const sourceIndex = (value: FieldSourcePreview) => {
		if (value.input && "sourceBindingId" in value.input) {
			const input = value.input;
			const existing = modelInputIds(draft).indexOf(`source:${input.sourceBindingId}`);
			return existing < 0 ? draft.sourceRefs.length : existing;
		}
		if (value.input && "modelSpecId" in value.input) {
			const input = value.input;
			const existing = modelInputIds(draft).indexOf(`model:${input.modelSpecId}`);
			return existing < 0 ? draft.dependsOn.length : existing;
		}
		return 0;
	};
	const read = async (key: string) => {
		const token = ++sequence.current;
		setCandidate(key);
		setPreview(null);
		setRows([]);
		setMapping({});
		setAcknowledged(false);
		setAlsoAssociate(false);
		setFailure("");
		if (!key) {
			setBusy(false);
			return;
		}
		setBusy(true);
		try {
			const [kind, id] = key.split(":");
			const binding = context.sources.find((source) => source.bindingId === id);
			const model = context.models.find((model) => model.id === id);
			const targetModelType =
				draft.createKind === "dimension-table"
					? "DIMENSION"
					: draft.createKind === "fact"
						? "FACT"
						: draft.createKind === "source"
							? "SOURCE"
							: draft.createKind === "summary"
								? "SUMMARY"
								: "APPLICATION";
			const nextRequest = {
				...owner,
				targetModelType,
				...(kind === "catalog"
					? { kind: "CATALOG_TABLE", tableId: id }
					: kind === "physical"
						? {
								kind: "PHYSICAL_ASSET",
								planId: draft.planId || context.planId,
								sourceBindingId: id,
								resolvedVersion: binding?.resolvedVersion || binding?.confirmedVersion,
							}
						: { kind: "UPSTREAM_MODEL", modelSpecId: id, revision: model?.revision, checksum: model?.checksum }),
			};
			const result = await previewFieldSource(nextRequest);
			if (!mounted.current || token !== sequence.current) return;
			setRequest(nextRequest);
			setPreview(result);
			setRows(
				result.fields.map((field) => ({
					selected: true,
					action: "skip",
					field: {
						name: field.name,
						displayName:
							field.comment && field.comment.length <= 100 && !/[\r\n\t]/.test(field.comment) ? field.comment : "",
						dataType: field.modelType || "",
						nullable: field.nullable === true,
						role: "ATTRIBUTE",
						securityLevel: LEVELS.includes(field.securityLevel || "") ? field.securityLevel : "",
					},
				})),
			);
		} catch (error) {
			if (mounted.current && token === sequence.current) setFailure(messageOf(error));
		} finally {
			if (mounted.current && token === sequence.current) setBusy(false);
		}
	};
	const chooseDataset = async (id: string) => {
		const token = ++sequence.current;
		setDataset(id);
		setCandidate("");
		setPreview(null);
		setTables([]);
		setFailure("");
		if (!id) return;
		setBusy(true);
		try {
			const result: any = await listTablesByDataset(id);
			if (token !== sequence.current || !mounted.current) return;
			const values = result?.content || result?.data?.content || [];
			setTables(
				values.map((item: any) => ({ id: String(item.id), name: String(item.name || item.displayName || item.id) })),
			);
			if (!values.length) setFailure("该数据集没有可读的表或视图，请先采集元数据或检查权限");
		} catch (error) {
			if (token === sequence.current) setFailure(messageOf(error));
		} finally {
			if (token === sequence.current) setBusy(false);
		}
	};
	const patchRow = (index: number, patch: Partial<ImportRow>, field?: Partial<ModelSpecField>) =>
		setRows((current) =>
			current.map((row, i) => (i === index ? { ...row, ...patch, field: { ...row.field, ...field } } : row)),
		);
	const importCheck = (row: ImportRow, index: number) => {
		const original = draft.fields.find((field) => field.name.toLowerCase() === row.field.name.toLowerCase());
		const notes = [...preview!.fields[index].warnings];
		if (original)
			notes.unshift(
				`已存在：${original.dataType}，${original.nullable ? "允许为空" : "非空"}，显示名“${original.displayName || original.name}”；${row.action === "skip" ? "保留现有字段" : "确认更新结构，保留字段作用及业务配置"}`,
			);
		return notes.join("；") || "可导入";
	};
	const addSource = (next: ModelSpecDraft, value: FieldSourcePreview): ModelSpecDraft => {
		if (!value.input || !value.inputMode || !value.canAssociate)
			throw new Error(value.reason || "该来源不能建立对应关系");
		if (draft.implementationInputMode === "GENERATED")
			throw new Error("当前模型使用生成方式，请先在加工配置中明确调整来源方式");
		if (
			(draft.fieldMappings.length || draft.filters.length || draft.joins.length || draft.aggregations.length) &&
			draft.implementationInputMode &&
			draft.implementationInputMode !== value.inputMode
		)
			throw new Error("更换来源方式会影响已有对应关系，请先在加工配置中处理");
		if (value.inputMode === "PHYSICAL_ASSET" && "sourceBindingId" in value.input) {
			const input = value.input;
			const binding = context.sources.find((source) => source.bindingId === input.sourceBindingId);
			const source = binding ? modelSourceRefFromBinding(binding, sourceIndex(value)) : null;
			if (!source) throw new Error("请先在维护来源中确认来源版本");
			return reconcileModelInputIdentity(draft, {
				...next,
				implementationInputMode: value.inputMode,
				sourceRefs: [...next.sourceRefs.filter((ref) => ref.sourceBindingId !== input.sourceBindingId), source].sort(
					(a, b) => a.sortOrder - b.sortOrder,
				),
				dependsOn: [],
				authoringImplementationInputs: (
					next.authoringImplementationInputs ||
					next.implementationBase?.inputs ||
					[]
				).some((pin) => "sourceBindingId" in pin && pin.sourceBindingId === input.sourceBindingId)
					? (next.authoringImplementationInputs || next.implementationBase?.inputs || []).map((pin) =>
							"sourceBindingId" in pin && pin.sourceBindingId === input.sourceBindingId ? input : pin,
						)
					: [...(next.authoringImplementationInputs || next.implementationBase?.inputs || []), input],
			});
		}
		if ("modelSpecId" in value.input) {
			const input = value.input;
			const previous = next.authoringImplementationInputs || next.implementationBase?.inputs || [];
			return reconcileModelInputIdentity(draft, {
				...next,
				implementationInputMode: "UPSTREAM_MODEL",
				sourceRefs: [],
				dependsOn: next.dependsOn.some((ref) => ref.modelSpecId === input.modelSpecId)
					? next.dependsOn.map((ref) =>
							ref.modelSpecId === input.modelSpecId
								? { modelSpecId: input.modelSpecId, revision: input.revision }
								: ref,
						)
					: [...next.dependsOn, { modelSpecId: input.modelSpecId, revision: input.revision }],
				authoringImplementationInputs: previous.some(
					(pin) => "modelSpecId" in pin && pin.modelSpecId === input.modelSpecId,
				)
					? previous.map((pin) => ("modelSpecId" in pin && pin.modelSpecId === input.modelSpecId ? input : pin))
					: [...previous, input],
			});
		}
		throw new Error("来源类型不支持");
	};
	const cancel = () => {
		sequence.current++;
		onClose();
	};
	const apply = async () => {
		if (!preview || !request) return;
		const token = ++sequence.current;
		setBusy(true);
		setFailure("");
		try {
			const verified = await previewFieldSource({ ...request, expectedVersion: preview.version });
			if (!mounted.current || token !== sequence.current) return;
			let next = { ...draft };
			if (mode === "import") {
				const selected = rows.map((row, index) => ({ ...row, index })).filter((row) => row.selected);
				if (!selected.length) throw new Error("请至少选择一个字段");
				if (
					selected.some((row) => !TYPES.includes(row.field.dataType) || !LEVELS.includes(row.field.securityLevel || ""))
				)
					throw new Error("请明确选择每个导入字段的目标类型和密级");
				if (!acknowledged && selected.some((row) => preview.fields[row.index].warnings.length))
					throw new Error("请确认类型转换和允许为空检查结果");
				mergeImportedFields(
					[],
					selected.map((row) => row.field),
					"skip",
				);
				let fields = draft.fields;
				const accepted: { targetField: string; sourceField: string }[] = [];
				for (const row of selected) {
					const existing = fields.find((field) => field.name.toLowerCase() === row.field.name.toLowerCase());
					fields = mergeImportedFields(fields, [row.field], row.action);
					if (!existing || row.action === "update")
						accepted.push({
							targetField: existing?.name || row.field.name,
							sourceField: `src_${sourceIndex(verified)}.${preview.fields[row.index].name}`,
						});
				}
				next = { ...next, fields };
				if (alsoAssociate) {
					if (accepted.some((item) => !/^src_[0-9]+\.[A-Za-z_][A-Za-z0-9_]*$/.test(item.sourceField)))
						throw new Error("所选来源字段名不支持直接关联，请仅复制结构并在加工配置中处理");
					next = addSource(next, verified);
					next.fieldMappings = [
						...next.fieldMappings.filter((item) => !accepted.some((value) => value.targetField === item.targetField)),
						...accepted,
					];
				}
			} else {
				const changed = Object.entries(mapping);
				if (!changed.length) throw new Error("请选择需要调整的来源字段");
				if (changed.some(([, source]) => source)) next = addSource(next, verified);
				next.fieldMappings = [
					...next.fieldMappings.filter((item) => !(item.targetField in mapping)),
					...changed
						.filter(([, source]) => source)
						.map(([targetField, source]) => ({ targetField, sourceField: `src_${sourceIndex(verified)}.${source}` })),
				];
			}
			onApply(next);
			onClose();
		} catch (error) {
			if (mounted.current) setFailure(messageOf(error));
		} finally {
			if (mounted.current) setBusy(false);
		}
	};
	return (
		<Modal
			wide
			title={mode === "import" ? "从表/视图导入字段" : "来源字段对应关系"}
			onClose={cancel}
			footer={
				<>
					<Button disabled={busy} onClick={cancel}>
						取消
					</Button>
					<Button
						primary
						disabled={busy || !preview || (mode === "association" && !preview.canAssociate)}
						onClick={() => void apply()}
					>
						应用到草稿
					</Button>
				</>
			}
		>
			<p>选择来源并检查字段，应用后请保存模型草稿。多来源的关联条件请在加工配置中确认。</p>
			<label>
				已登记来源或上游模型{" "}
				<select
					aria-label="字段来源"
					disabled={busy}
					value={candidate.startsWith("catalog:") ? "" : candidate}
					onChange={(event) => void read(event.target.value)}
				>
					<option value="">请选择来源</option>
					{context.sources.map((source) => (
						<option key={source.bindingId} value={`physical:${source.bindingId}`}>
							{source.displayName || source.sourceId || source.bindingId}（已登记）
						</option>
					))}
					{context.models
						.filter((model) => model.id !== draft.base?.id && model.status !== "ARCHIVED")
						.map((model) => (
							<option key={model.id} value={`upstream:${model.id}`}>
								{model.name} · r{model.revision}（上游模型）
							</option>
						))}
				</select>
			</label>{" "}
			<Button disabled={busy} onClick={onMaintainSources}>
				维护来源
			</Button>
			{mode === "import" ? (
				<div style={{ marginTop: 12 }}>
					<label>
						目录数据集{" "}
						<select
							aria-label="目录数据集"
							value={dataset}
							disabled={busy}
							onChange={(event) => void chooseDataset(event.target.value)}
						>
							<option value="">请选择已采集数据集</option>
							{datasets.map((item) => (
								<option key={item.id} value={item.id}>
									{item.name}
								</option>
							))}
						</select>
					</label>
					<Button disabled={page === 0 || busy} onClick={() => setPage((value) => value - 1)}>
						上一页目录
					</Button>
					<Button disabled={!hasMore || busy} onClick={() => setPage((value) => value + 1)}>
						下一页目录
					</Button>
					<label>
						表或视图{" "}
						<select
							aria-label="目录表或视图"
							value={candidate.startsWith("catalog:") ? candidate.slice(8) : ""}
							disabled={busy || !dataset}
							onChange={(event) => void read(event.target.value ? `catalog:${event.target.value}` : "")}
						>
							<option value="">请选择表或视图</option>
							{tables.map((item) => (
								<option key={item.id} value={item.id}>
									{item.name}
								</option>
							))}
						</select>
					</label>
				</div>
			) : null}
			{!context.sources.length && !context.models.length ? (
				<p>暂无可关联来源，可通过“维护来源”登记有权使用的表或视图。</p>
			) : null}
			{busy ? <p role="status">正在读取并核验来源…</p> : null}
			{failure ? <p role="alert">{failure}</p> : null}
			{preview?.reason ? <p>{preview.reason}</p> : null}
			{preview ? (
				<div style={{ overflowX: "auto", maxHeight: 400, marginTop: 12 }}>
					<table style={{ minWidth: mode === "import" ? 1000 : 700, width: "100%" }}>
						<thead>
							<tr>
								{(mode === "import"
									? [
											"选择",
											"来源字段",
											"原始类型",
											"目标字段名",
											"显示名",
											"目标类型",
											"允许为空",
											"字段密级",
											"同名处理",
											"检查结果",
										]
									: ["目标字段", "目标类型", "当前对应关系", "来源字段", "原始类型", "密级检查"]
								).map((label) => (
									<th key={label}>{label}</th>
								))}
							</tr>
						</thead>
						<tbody>
							{mode === "import"
								? rows.map((row, index) => (
										<tr key={preview.fields[index].name}>
											<td>
												<input
													type="checkbox"
													aria-label={`导入 ${preview.fields[index].name}`}
													checked={row.selected}
													onChange={(event) => patchRow(index, { selected: event.target.checked })}
												/>
											</td>
											<td>{preview.fields[index].name}</td>
											<td>{preview.fields[index].rawType}</td>
											<td>
												<input
													aria-label={`目标字段名 ${index + 1}`}
													value={row.field.name}
													onChange={(event) => patchRow(index, {}, { name: event.target.value })}
												/>
											</td>
											<td>
												<input
													aria-label={`显示名 ${index + 1}`}
													value={row.field.displayName || ""}
													onChange={(event) => patchRow(index, {}, { displayName: event.target.value })}
												/>
											</td>
											<td>
												<select
													aria-label={`导入类型 ${index + 1}`}
													value={row.field.dataType}
													onChange={(event) => patchRow(index, {}, { dataType: event.target.value })}
												>
													<option value="">请选择</option>
													{TYPES.map((type) => (
														<option key={type}>{type}</option>
													))}
												</select>
											</td>
											<td>
												<input
													aria-label={`允许为空 ${index + 1}`}
													type="checkbox"
													checked={Boolean(row.field.nullable)}
													onChange={(event) => patchRow(index, {}, { nullable: event.target.checked })}
												/>
											</td>
											<td>
												<select
													aria-label={`导入密级 ${index + 1}`}
													value={row.field.securityLevel || ""}
													onChange={(event) => patchRow(index, {}, { securityLevel: event.target.value })}
												>
													<option value="">请确认密级</option>
													{LEVELS.map((level, i) => (
														<option
															key={level}
															value={level}
															disabled={LEVELS.indexOf(preview.fields[index].securityLevel || "") > i}
														>
															{LEVEL_LABELS[i]}
														</option>
													))}
												</select>
											</td>
											<td>
												<select
													aria-label={`同名处理 ${index + 1}`}
													value={row.action}
													onChange={(event) => patchRow(index, { action: event.target.value as "skip" | "update" })}
												>
													<option value="skip">保留现有 / 跳过</option>
													<option value="update">更新类型、非空和显示名</option>
												</select>
											</td>
											<td>{importCheck(row, index)}</td>
										</tr>
									))
								: draft.fields
										.filter((field) => field.name.trim())
										.map((field) => (
											<tr key={field.name}>
												<td>{field.name}</td>
												<td>{field.dataType}</td>
												<td>
													{draft.fieldMappings.find((item) => item.targetField === field.name)?.sourceField || "未指定"}
												</td>
												<td>
													<select
														aria-label={`来源字段 ${field.name}`}
														value={mapping[field.name] ?? "__keep__"}
														onChange={(event) =>
															setMapping((current) => ({ ...current, [field.name]: event.target.value }))
														}
													>
														<option value="__keep__" disabled>
															保持当前对应关系
														</option>
														<option value="">解除对应关系</option>
														{preview.fields.map((source) => (
															<option
																key={source.name}
																value={source.name}
																disabled={!/^[A-Za-z_][A-Za-z0-9_]*$/.test(source.name)}
															>
																{source.name} · {source.rawType}
																{source.modelType !== field.dataType ? "（请到加工配置确认类型转换）" : ""}
															</option>
														))}
													</select>
												</td>
												<td>{preview.fields.find((source) => source.name === mapping[field.name])?.rawType || "—"}</td>
												<td>
													{(() => {
														const source = preview.fields.find((source) => source.name === mapping[field.name]);
														if (!source) return "保持当前设置";
														const target = LEVELS.indexOf(field.securityLevel || "");
														const origin = LEVELS.indexOf(source.securityLevel || "");
														return target < 0 || target < origin
															? "请在字段显示设置中确认密级，目标不能低于来源"
															: origin < 0
																? "来源密级待确认，请检查目标密级"
																: "密级符合来源要求";
													})()}
												</td>
											</tr>
										))}
						</tbody>
					</table>
				</div>
			) : null}
			{mode === "association" && !draft.fields.some((field) => field.name.trim()) ? (
				<p>请先填写目标字段名，再建立对应关系。</p>
			) : null}
			{mode === "import" && preview ? (
				<div>
					<label>
						<input type="checkbox" checked={acknowledged} onChange={(event) => setAcknowledged(event.target.checked)} />
						已检查类型转换、长度或精度变化及允许为空信息
					</label>
					<br />
					<label>
						<input
							type="checkbox"
							disabled={!preview.canAssociate}
							checked={alsoAssociate}
							onChange={(event) => setAlsoAssociate(event.target.checked)}
						/>
						同时建立字段对应关系
					</label>
				</div>
			) : null}
		</Modal>
	);
}
