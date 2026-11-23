import { useEffect, useMemo, useState } from "react";
import { confirmDialog } from "@/utils/confirmDialog";
import { Button } from "./PrototypePrimitives";
import {
	createPlanningCatalogDomain,
	deletePlanningCatalogDomain,
	listPlanningCatalogDomains,
	type PlanningCatalogDomain,
	updatePlanningCatalogDomain,
} from "./services/planningCatalogDomainService";
import { normalizeModelingRequestFailure } from "./services/planningProjectionService";

const asPlanningDomain = (value: unknown): PlanningCatalogDomain | null => {
	if (!value || typeof value !== "object") return null;
	const candidate = value as Partial<PlanningCatalogDomain>;
	return candidate.id && candidate.name ? (candidate as PlanningCatalogDomain) : null;
};

const domainCodeErrors = new Map([
	["CATALOG_DOMAIN_CODE_CONFLICT", "数据域编码已存在，请使用其他编码。"],
	["CATALOG_DOMAIN_CODE_ALREADY_SET", "该数据域已补充编码，请关闭后刷新列表。"],
]);

/**
 * Unified drawer form for 数据域 (optional parent hierarchy; top-level domains are directly usable).
 */
export function CatalogDomainForm({
	view: _view,
	initial,
	initialParentId = "",
	canMaintain,
	onDone,
}: {
	view?: "business-categories" | "domains";
	initial: unknown;
	initialParentId?: string;
	canMaintain: boolean;
	onDone: (message: string) => Promise<void>;
}) {
	const label = "数据域";
	const editing = useMemo(() => asPlanningDomain(initial), [initial]);
	const [domains, setDomains] = useState<PlanningCatalogDomain[]>([]);
	const [code, setCode] = useState(editing?.code || "");
	const [name, setName] = useState(editing?.name || "");
	const [owner, setOwner] = useState(editing?.owner || "");
	const [description, setDescription] = useState(editing?.description || "");
	const [parentId, setParentId] = useState(editing ? editing.parentId || "" : initialParentId);
	const [domainsLoaded, setDomainsLoaded] = useState(false);
	const [busy, setBusy] = useState(false);
	const [error, setError] = useState("");

	useEffect(() => {
		let active = true;
		void (async () => {
			try {
				const items = await listPlanningCatalogDomains();
				if (!active) return;
				setDomains(items);
			} catch (cause) {
				if (active) setError(normalizeModelingRequestFailure(cause, "数据域列表读取失败。").message);
			} finally {
				if (active) setDomainsLoaded(true);
			}
		})();
		return () => {
			active = false;
		};
	}, []);

	const parentOptions = useMemo(() => {
		if (!editing) return domains;
		const excluded = new Set<string>([editing.id]);
		let added = true;
		while (added) {
			added = false;
			for (const item of domains) {
				if (item.parentId && excluded.has(item.parentId) && !excluded.has(item.id)) {
					excluded.add(item.id);
					added = true;
				}
			}
		}
		return domains.filter((item) => !excluded.has(item.id));
	}, [domains, editing]);
	const existingParentId = editing?.parentId;

	const save = async () => {
		if (!canMaintain) return setError("当前菜单未授权维护操作");
		if (!code.trim() || !name.trim()) return setError(`请补齐${label}编码和名称`);
		setBusy(true);
		setError("");
		try {
			const input = {
				code: code.trim(),
				name: name.trim(),
				owner: owner.trim() || undefined,
				description: description.trim() || undefined,
				parentId: parentId || null,
			};
			if (editing) {
				await updatePlanningCatalogDomain(editing.id, input, editing.code ? undefined : { fillMissingCode: true });
			} else {
				await createPlanningCatalogDomain(input);
			}
			await onDone(`${label}已${editing ? "更新" : "创建"}`);
		} catch (cause) {
			const failure = normalizeModelingRequestFailure(cause, `${label}保存失败。`);
			setError(domainCodeErrors.get(failure.code ?? "") ?? failure.message);
		} finally {
			setBusy(false);
		}
	};

	const remove = async () => {
		if (!canMaintain) return setError("当前菜单未授权维护操作");
		if (
			!editing ||
			!(await confirmDialog({
				title: `确认删除${label}`,
				content: `确认删除${label}“${editing.name}”？`,
				okText: "删除",
				danger: true,
			}))
		)
			return;
		setBusy(true);
		setError("");
		try {
			await deletePlanningCatalogDomain(editing.id);
			await onDone(`${label}已删除`);
		} catch (cause) {
			setError(normalizeModelingRequestFailure(cause, `${label}删除失败，请先确认没有下级或关联对象。`).message);
		} finally {
			setBusy(false);
		}
	};

	return (
		<div className="dmx-planning-editor">
			<div className="dmx-form-grid">
				<label>
					<span className="required">{label}编码</span>
					<input
						disabled={Boolean(editing?.code) || !canMaintain || busy}
						onChange={(e) => setCode(e.target.value)}
						value={code}
					/>
				</label>
				<label>
					<span className="required">{label}名称</span>
					<input disabled={!canMaintain || busy} onChange={(e) => setName(e.target.value)} value={name} />
				</label>
				{domainsLoaded ? (
					<label>
						<span>上级数据域（可选）</span>
						<select disabled={!canMaintain || busy} onChange={(e) => setParentId(e.target.value)} value={parentId}>
							<option value="">无（作为一级数据域）</option>
						{existingParentId && !parentOptions.some((item) => item.id === existingParentId) ? (
							<option value={existingParentId}>{editing?.parentName || editing?.parentCode || "当前上级数据域"}</option>
						) : null}
							{parentOptions.map((item) => (
								<option key={item.id} value={item.id}>
									{item.name} · {item.code}
								</option>
							))}
						</select>
					</label>
				) : null}
				<label>
					<span>负责人</span>
					<input disabled={!canMaintain || busy} onChange={(e) => setOwner(e.target.value)} value={owner} />
				</label>
				<label className="dmx-form-field--wide">
					<span>说明</span>
					<textarea
						disabled={!canMaintain || busy}
						onChange={(e) => setDescription(e.target.value)}
						value={description}
					/>
				</label>
			</div>
			{!domainsLoaded ? <p className="dmx-capability-note">正在读取数据域列表…</p> : null}
			{error ? (
				<div className="dmx-inline-error" role="alert">
					{error}
				</div>
			) : null}
			<div className="dmx-catalog-actions">
				<Button disabled={!canMaintain || busy} primary onClick={() => void save()}>
					{busy ? "处理中…" : editing ? `保存${label}` : `新建${label}`}
				</Button>
				{editing?.code ? (
					<Button danger disabled={!canMaintain || busy} onClick={() => void remove()}>
						删除
					</Button>
				) : null}
			</div>
		</div>
	);
}
