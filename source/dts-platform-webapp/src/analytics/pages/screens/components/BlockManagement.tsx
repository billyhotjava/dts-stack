import { useEffect, useMemo, useState } from "react";
import { Alert, Button, Checkbox, Input, Modal, Select } from "antd";
import { analyticsApi, type ScreenTemplateItem, type ScreenTemplateVersionItem } from "../../../api/analyticsApi";
import { BLOCK_CATEGORY, blockInstance, buildScreenBlock, componentBounds, decodeScreenBlock, previewScreenBlockRefresh } from "../screenBlocks";
import { ScreenProvider, useScreen } from "../ScreenContext";
import { ScreenRuntimeProvider } from "../ScreenRuntimeContext";
import type { ScreenTheme } from "../types";
import { ComponentLibraryPanel } from "./ComponentLibraryPanel";
import { CanvasToolbar } from "./CanvasToolbar";
import { DesignerCanvas } from "./DesignerCanvas";
import { LayerPanel } from "./LayerPanel";
import { PropertyPanel } from "./PropertyPanel";

type Action = "rename" | "copy" | "edit" | "history" | "release" | "archive";
const title: Record<Action, string> = { rename: "重命名区块", copy: "复制区块", edit: "编辑区块", history: "区块版本", release: "共享与发布", archive: "归档区块" };
const versionLabel: Record<string, string> = { "template.create": "创建", "template.update": "保存草稿", "template.restore": "恢复草稿", "template.list": "发布", "template.unlist": "撤回发布" };

export function BlockManagement({ item, onChange, onClose, initialAction = "rename" }: {
	initialAction?: Action;
	item: ScreenTemplateItem;
	onChange: (item: ScreenTemplateItem | null) => void;
	onClose: () => void;
}) {
	const canManage = item.canManage ?? item.visibilityScope !== "team";
	const [action, setAction] = useState<Action>(canManage ? initialAction : "history");
	const [name, setName] = useState(item.name ?? "");
	const [detail, setDetail] = useState<ScreenTemplateItem>();
	const [versions, setVersions] = useState<ScreenTemplateVersionItem[]>([]);
	const [version, setVersion] = useState<number>();
	const [busy, setBusy] = useState(false);
	const [error, setError] = useState("");
	const [scope, setScope] = useState(item.visibilityScope === "team" ? "team" : "personal");

	useEffect(() => {
		let active = true;
		void analyticsApi.getScreenTemplate(item.id).then(result => {
			if (active) setDetail(result);
		}).catch(e => { if (active) setError(String(e.message || e)); });
		return () => { active = false; };
	}, [item.id]);

	useEffect(() => {
		if (action !== "history") return;
		let active = true;
		void analyticsApi.listScreenTemplateVersions(item.id).then(result => {
			if (active) setVersions(result);
		}).catch(e => { if (active) setError(String(e.message || e)); });
		return () => { active = false; };
	}, [action, item.id]);

	async function apply() {
		if (!detail || busy || (!canManage && action !== "copy")) return;
		setBusy(true);
		setError("");
		try {
			if (action === "archive") {
				await analyticsApi.deleteScreenTemplate(item.id);
				onChange(null);
				return;
			}
			if (action === "copy") {
				const { components, variables } = decodeScreenBlock(detail);
				const created = await analyticsApi.createScreenTemplate({
					name: name.trim(), category: BLOCK_CATEGORY, visibilityScope: "personal", listed: false,
					width: detail.width, height: detail.height, theme: detail.theme, components, globalVariables: variables,
				});
				onChange(created);
				return;
			}
			if (action === "history" && version !== undefined) {
				onChange(await analyticsApi.restoreScreenTemplateVersion(item.id, version));
				return;
			}
			if (action === "rename") onChange(await analyticsApi.updateScreenTemplate(item.id, { name: name.trim() }));
			if (action === "release") onChange(await analyticsApi.updateScreenTemplate(item.id, { visibilityScope: scope }));
		} catch (e) {
			setError(e instanceof Error ? e.message : "区块操作失败");
		} finally {
			setBusy(false);
		}
	}

	async function setPublished(listed: boolean) {
		if (!canManage || !detail || busy) return;
		setBusy(true);
		setError("");
		try { onChange(await analyticsApi.updateScreenTemplateListing(item.id, listed)); }
		catch (e) { setError(e instanceof Error ? e.message : "区块发布失败"); }
		finally { setBusy(false); }
	}

	return <Modal open title={`${title[action]} · ${item.name}`} onCancel={busy ? undefined : onClose} destroyOnClose
		width={action === "edit" ? 1160 : 540}
		footer={action === "edit" ? null : [
			<Button key="close" onClick={onClose} disabled={busy}>关闭</Button>,
			(canManage || action === "copy") && <Button key="apply" type="primary" danger={action === "archive"} loading={busy} onClick={() => void apply()}
				disabled={!detail || ((action === "rename" || action === "copy") && !name.trim()) || (action === "history" && version === undefined)
					|| (action === "release" && (detail.listed === true || scope === detail.visibilityScope))}>
				{action === "history" ? "恢复为新草稿" : action === "release" ? "保存共享范围" : "确认"}
			</Button>,
		]}>
		<div onKeyDown={e => e.stopPropagation()}>
			<div className="screen-asset-actions">
				{(Object.keys(title) as Action[]).filter(key => canManage || key === "history" || key === "copy").map(key => <Button key={key} type={action === key ? "primary" : "default"} size="small" disabled={busy}
					onClick={() => { setAction(key); setError(""); setName(key === "copy" ? `${item.name} 副本` : item.name ?? ""); }}>{title[key]}</Button>)}
			</div>
			{error && <Alert type="error" message={error} />}
			{(action === "rename" || action === "copy") && <Input aria-label="区块新名称" value={name} maxLength={255} onChange={e => setName(e.target.value)} />}
			{action === "archive" && <p>归档后将从区块库移除。已经插入大屏的组件仍可编辑。</p>}
			{action === "history" && <>
				{canManage && <Select style={{ width: "100%" }} aria-label="历史版本" placeholder="选择要恢复的版本"
					value={version} onChange={setVersion} options={versions.filter(row => row.versionNo !== undefined).map(row => ({
						value: row.versionNo!, label: `v${row.versionNo} · ${versionLabel[row.action ?? ""] ?? "区块版本"} · ${row.createdAt ? new Date(row.createdAt).toLocaleString() : ""}`,
					}))} />}
				{versions.length > 0 && <ul aria-label="区块版本记录" style={{ maxHeight: 210, overflowY: "auto" }}>
					{versions.map(row => <li key={row.versionNo}>v{row.versionNo} · {versionLabel[row.action ?? ""] ?? "区块版本"} · {row.createdAt ? new Date(row.createdAt).toLocaleString() : ""}</li>)}
				</ul>}
			</>}
			{action === "release" && detail && <>
				<Select style={{ width: "100%" }} aria-label="区块共享范围" value={scope} onChange={setScope} disabled={busy || detail.listed === true}
					options={[{ value: "personal", label: "个人区块" }, { value: "team", label: "部门区块" }]} />
				{detail.visibilityScope === "team" && <>
					<p>当前版本 v{detail.templateVersion ?? 1}{detail.publishedVersion ? ` · 已发布 v${detail.publishedVersion}` : " · 待发布"}。部门成员只能使用已发布版本。</p>
					<p>部门发布共享布局、样式和字段结构。草稿中的数据源、数据记录和交互配置保留在私有草稿。</p>
					<div className="screen-asset-actions">
						<Button type="primary" loading={busy} disabled={scope !== "team" || detail.publishedVersion === detail.templateVersion} onClick={() => void setPublished(true)}>发布当前版本</Button>
						{detail.listed && <Button disabled={busy} onClick={() => void setPublished(false)}>撤回发布</Button>}
					</div>
				</>}
			</>}
			{action === "edit" && detail && <ScreenProvider><BlockDraft detail={detail} onSave={async body => {
				setBusy(true);
				try { onChange(await analyticsApi.updateScreenTemplate(item.id, body)); }
				finally { setBusy(false); }
			}} /></ScreenProvider>}
		</div>
	</Modal>;
}

function BlockDraft({ detail, onSave }: { detail: ScreenTemplateItem; onSave: (body: unknown) => Promise<void> }) {
	const { state, loadConfig } = useScreen();
	const [tab, setTab] = useState<"style" | "data" | "interaction" | "layer">("style");
	const [loaded, setLoaded] = useState(false);
	const [busy, setBusy] = useState(false);
	const [error, setError] = useState("");
	useEffect(() => {
		try {
			const block = decodeScreenBlock(detail);
			const bounds = componentBounds(block.components);
			loadConfig({
				id: "", name: detail.name ?? "区块", theme: (detail.theme as ScreenTheme | undefined) ?? "glacier",
				width: Math.max(200, detail.width ?? bounds.width), height: Math.max(200, detail.height ?? bounds.height),
				backgroundColor: detail.backgroundColor ?? "#182438", components: block.components, globalVariables: block.variables,
			});
			setLoaded(true);
		} catch (e) { setError(e instanceof Error ? e.message : "无法打开区块"); }
	}, [detail, loadConfig]);

	async function save() {
		setBusy(true);
		setError("");
		const { components, variables } = buildScreenBlock(state.config, state.config.components.map(c => c.id));
		const bounds = componentBounds(components);
		try { await onSave({ components, globalVariables: variables, width: bounds.width, height: bounds.height, theme: state.config.theme }); }
		catch (e) { setError(e instanceof Error ? e.message : "区块版本保存失败"); }
		finally { setBusy(false); }
	}

	return <>
		{error && <Alert type="error" message={error} />}
		{loaded && <ScreenRuntimeProvider definitions={state.config.globalVariables}>
			<div className="screen-block-draft">
				<div className="screen-block-draft-library"><ComponentLibraryPanel blockEditing /></div>
				<div className="screen-block-draft-canvas"><CanvasToolbar /><DesignerCanvas blockEditing /></div>
				<div className="screen-block-draft-properties designer-right-panel">
					<div className="screen-asset-actions">
						{(["style", "data", "interaction", "layer"] as const).map((key, i) => <Button key={key} size="small"
							type={tab === key ? "primary" : "default"} onClick={() => setTab(key)}>{["样式", "数据", "交互", "图层"][i]}</Button>)}
					</div>
					{tab === "layer" ? <LayerPanel /> : <PropertyPanel activeTab={tab} />}
				</div>
			</div>
			<Button type="primary" loading={busy} disabled={!state.config.components.length} onClick={() => void save()}>保存区块新版本</Button>
		</ScreenRuntimeProvider>}
	</>;
}

export function BlockInstanceControl() {
	const { state, dispatch, editorReadonly } = useScreen();
	const [open, setOpen] = useState(false);
	const [busy, setBusy] = useState(false);
	const [error, setError] = useState("");
	const [detail, setDetail] = useState<ScreenTemplateItem>();
	const [versions, setVersions] = useState<ScreenTemplateVersionItem[]>([]);
	const [version, setVersion] = useState<number>();
	const [editing, setEditing] = useState(false);
	const [replace, setReplace] = useState(false);
	const chosen = state.config.components.filter(c => state.selectedIds.includes(c.id));
	const instance = blockInstance(chosen[0]);
	const instanceId = instance?.instanceId;
	const id = instance?.id;
	const eligible = instance && chosen.every(c => blockInstance(c)?.instanceId === instanceId);
	const locked = !!instanceId && state.config.components.some(c => c.locked && blockInstance(c)?.instanceId === instanceId);
	const selected = useMemo(() => {
		if (!open || !detail || version === undefined || !instanceId) return;
		try {
			const row = versions.find(row => row.versionNo === version);
			const useSnapshot = version !== detail.templateVersion || version === detail.publishedVersion;
			if (useSnapshot && !row?.snapshot) return { error: "该版本的区块配置不可用" };
			const block = decodeScreenBlock(detail, useSnapshot ? row : undefined);
			return { block, preview: previewScreenBlockRefresh(state.config, instanceId, block) };
		} catch (e) { return { error: e instanceof Error ? e.message : "该版本无法加载" }; }
	}, [detail, instanceId, open, state.config, version, versions]);

	useEffect(() => {
		setOpen(false); setEditing(false); setDetail(undefined); setVersions([]); setVersion(undefined); setError(""); setReplace(false);
	}, [instanceId]);

	async function browse() {
		if (!id) return;
		setOpen(true); setBusy(true); setError(""); setDetail(undefined); setVersions([]); setReplace(false);
		try {
			const [item, rows] = await Promise.all([analyticsApi.getScreenTemplate(id), analyticsApi.listScreenTemplateVersions(id)]);
			setDetail(item); setVersions(rows); setVersion(item.publishedVersion ?? item.templateVersion ?? 1);
			const pinnedVersions = [...new Set([instance?.version, item.publishedVersion])]
				.filter((value): value is number => typeof value === "number" && value !== item.templateVersion && !rows.some(row => row.versionNo === value));
			if (pinnedVersions.length) {
				const pinned = await Promise.allSettled(pinnedVersions.map(value => analyticsApi.getScreenTemplateVersion(id, value)));
				setVersions([...rows, ...pinned.flatMap(item => item.status === "fulfilled" ? [item.value] : [])]);
				if (pinned.some(item => item.status === "rejected")) setError("部分历史版本暂不可用，可切换到其他可用版本。");
			}
		} catch (e) { setError(e instanceof Error ? e.message : "区块版本读取失败"); }
		finally { setBusy(false); }
	}

	function refresh(resetSize: boolean) {
		if (!eligible || !instanceId || !detail || editorReadonly || locked) return;
		try {
			if (resetSize) {
				const row = versions.find(row => row.versionNo === instance.version);
				const useSnapshot = instance.version !== detail.templateVersion || instance.version === detail.publishedVersion;
				if (useSnapshot && !row?.snapshot) throw new Error("该版本的区块配置不可用");
				const block = decodeScreenBlock(detail, useSnapshot ? row : undefined);
				const members = state.config.components.filter(c => blockInstance(c)?.instanceId === instanceId);
				const current = componentBounds(members);
				const original = componentBounds(block.components);
				const sx = original.width / current.width, sy = original.height / current.height;
				dispatch({ type: "TRANSFORM_COMPONENTS", payload: members.map(c => ({
					id: c.id,
					x: current.x + (c.x - current.x) * sx, y: current.y + (c.y - current.y) * sy,
					width: c.width * sx, height: c.height * sy,
				})) });
				dispatch({ type: "SNAPSHOT" });
			} else {
				if (!selected?.block || !selected.preview || (selected.preview.requiresReplacement && !replace)) return;
				dispatch({ type: "REFRESH_SCREEN_BLOCK", payload: { instanceId, block: selected.block, mode: replace ? "replace" : "preserve" } });
			}
			setOpen(false);
		} catch (e) { setError(e instanceof Error ? e.message : "区块更新失败"); }
	}

	if (!eligible) return null;
	return <>
		<button type="button" className="component-library-scope-btn" disabled={editorReadonly || locked} onClick={() => void browse()}>
			区块 v{instance.version}
		</button>
		<Modal open={open && !editing} title={detail?.name ?? "区块版本"} onCancel={() => setOpen(false)} confirmLoading={busy}
			okText={replace ? "替换全部配置" : "应用版本并保留数据"} cancelText="关闭"
			okButtonProps={{ danger: replace, disabled: !selected?.preview || locked || editorReadonly || (selected.preview.requiresReplacement && !replace) }}
			onOk={() => refresh(false)}>
			{error && <Alert type="error" message={error} />}
			{selected?.error && <Alert type="error" message={selected.error} />}
			{detail && <div onKeyDown={e => e.stopPropagation()}>
				<p>当前 v{instance.version}。默认保留本页数据、字段对应和交互绑定，可撤销。</p>
				<Select style={{ width: "100%" }} aria-label="应用版本" value={version} onChange={value => { setVersion(value); setReplace(false); setError(""); }}
					options={[...new Set([detail.templateVersion ?? 1, ...versions.flatMap(row => row.versionNo ?? [])])].map(v => ({ value: v, label: `v${v}` }))} />
				{selected?.preview && <>
					<ul aria-label="区块更新预览" style={{ maxHeight: 170, overflowY: "auto" }}>
						{selected.preview.members.map(member => <li key={member.memberId}>
							{member.name} · {member.change === "added" ? "新增" : member.change === "removed" ? "删除" : member.change === "type-changed" ? "更换组件类型" : "更新样式和布局"}
							{member.keepsData && member.change === "update" && (replace ? " · 覆盖本页数据" : " · 保留本页数据")}
							{member.keepsData && member.change !== "update" && " · 影响本页数据"}
						</li>)}
					</ul>
					{selected.preview.requiresReplacement && <Alert type="warning" message="此版本涉及组件换型或移除带数据的组件。请选择兼容版本，或确认替换全部配置。" />}
					<Checkbox checked={replace} onChange={event => setReplace(event.target.checked)}>替换全部配置，包括本页数据和绑定</Checkbox>
				</>}
				<div className="screen-asset-actions">
					<Button size="small" onClick={() => refresh(true)}>恢复版本默认尺寸</Button>
					{(detail.canManage ?? detail.visibilityScope !== "team") && <Button size="small" onClick={() => setEditing(true)}>打开区块编辑器</Button>}
				</div>
			</div>}
		</Modal>
		{editing && detail && <BlockManagement initialAction="edit" item={detail} onClose={() => setEditing(false)} onChange={() => { setEditing(false); void browse(); }} />}
	</>;
}
