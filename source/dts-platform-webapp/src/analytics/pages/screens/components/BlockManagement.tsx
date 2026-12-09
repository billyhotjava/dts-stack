import { useEffect, useState } from "react";
import { Alert, Button, Input, Modal, Select } from "antd";
import { analyticsApi, type ScreenTemplateItem, type ScreenTemplateVersionItem } from "../../../api/analyticsApi";
import { BLOCK_CATEGORY, blockInstance, buildScreenBlock, componentBounds, decodeScreenBlock } from "../screenBlocks";
import { ScreenProvider, useScreen } from "../ScreenContext";
import { ScreenRuntimeProvider } from "../ScreenRuntimeContext";
import type { ScreenTheme } from "../types";
import { ComponentLibraryPanel } from "./ComponentLibraryPanel";
import { CanvasToolbar } from "./CanvasToolbar";
import { DesignerCanvas } from "./DesignerCanvas";
import { LayerPanel } from "./LayerPanel";
import { PropertyPanel } from "./PropertyPanel";

type Action = "rename" | "copy" | "edit" | "history" | "archive";
const title: Record<Action, string> = { rename: "重命名区块", copy: "复制区块", edit: "编辑区块", history: "区块版本", archive: "归档区块" };

export function BlockManagement({ item, onChange, onClose, initialAction = "rename" }: {
	initialAction?: Action;
	item: ScreenTemplateItem;
	onChange: (item: ScreenTemplateItem | null) => void;
	onClose: () => void;
}) {
	const [action, setAction] = useState<Action>(initialAction);
	const [name, setName] = useState(item.name ?? "");
	const [detail, setDetail] = useState<ScreenTemplateItem>();
	const [versions, setVersions] = useState<ScreenTemplateVersionItem[]>([]);
	const [version, setVersion] = useState<number>();
	const [busy, setBusy] = useState(false);
	const [error, setError] = useState("");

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
		if (!detail || busy) return;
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
		} catch (e) {
			setError(e instanceof Error ? e.message : "区块操作失败");
		} finally {
			setBusy(false);
		}
	}

	return <Modal open title={`${title[action]} · ${item.name}`} onCancel={busy ? undefined : onClose} destroyOnClose
		width={action === "edit" ? 1160 : 540}
		footer={action === "edit" ? null : [
			<Button key="close" onClick={onClose} disabled={busy}>关闭</Button>,
			<Button key="apply" type="primary" danger={action === "archive"} loading={busy} onClick={() => void apply()}
				disabled={!detail || ((action === "rename" || action === "copy") && !name.trim()) || (action === "history" && version === undefined)}>
				{action === "history" ? "恢复为新版本" : "确认"}
			</Button>,
		]}>
		<div onKeyDown={e => e.stopPropagation()}>
			<div className="screen-asset-actions">
				{(Object.keys(title) as Action[]).map(key => <Button key={key} type={action === key ? "primary" : "default"} size="small" disabled={busy}
					onClick={() => { setAction(key); setError(""); setName(key === "copy" ? `${item.name} 副本` : item.name ?? ""); }}>{title[key]}</Button>)}
			</div>
			{error && <Alert type="error" message={error} />}
			{(action === "rename" || action === "copy") && <Input aria-label="区块新名称" value={name} maxLength={255} onChange={e => setName(e.target.value)} />}
			{action === "archive" && <p>归档后将从「我的区块」移除。已经插入大屏的组件仍可编辑。</p>}
			{action === "history" && <Select style={{ width: "100%" }} aria-label="历史版本" placeholder="选择要恢复的版本"
				value={version} onChange={setVersion} options={versions.filter(row => row.versionNo !== undefined).map(row => ({
					value: row.versionNo!, label: `v${row.versionNo} · ${row.createdAt ? new Date(row.createdAt).toLocaleString() : row.action ?? ""}`,
				}))} />}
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
	const chosen = state.config.components.filter(c => state.selectedIds.includes(c.id));
	const instance = blockInstance(chosen[0]);
	const instanceId = instance?.instanceId;
	const id = instance?.id;
	const eligible = instance && chosen.every(c => blockInstance(c)?.instanceId === instanceId);
	const locked = !!instanceId && state.config.components.some(c => c.locked && blockInstance(c)?.instanceId === instanceId);

	useEffect(() => {
		setOpen(false); setEditing(false); setDetail(undefined); setVersions([]); setVersion(undefined); setError("");
	}, [instanceId]);

	async function browse() {
		if (!id) return;
		setOpen(true); setBusy(true); setError(""); setDetail(undefined); setVersions([]);
		try {
			const [item, rows] = await Promise.all([analyticsApi.getScreenTemplate(id), analyticsApi.listScreenTemplateVersions(id)]);
			setDetail(item); setVersions(rows); setVersion(item.templateVersion ?? 1);
		} catch (e) { setError(e instanceof Error ? e.message : "区块版本读取失败"); }
		finally { setBusy(false); }
	}

	function refresh(resetSize: boolean) {
		if (!eligible || !instanceId || !detail || editorReadonly || locked) return;
		try {
			const row = versions.find(row => row.versionNo === (resetSize ? instance.version : version));
			const requested = resetSize ? instance.version : version;
			if (requested !== detail.templateVersion && !row?.snapshot) throw new Error("该版本的区块配置不可用");
			const block = decodeScreenBlock(detail, row);
			if (resetSize) {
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
				dispatch({ type: "REFRESH_SCREEN_BLOCK", payload: { instanceId, block } });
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
			okText="应用版本" cancelText="关闭" okButtonProps={{ disabled: !detail || version === undefined || locked || editorReadonly }}
			onOk={() => refresh(false)}>
			{error && <Alert type="error" message={error} />}
			{detail && <div onKeyDown={e => e.stopPropagation()}>
				<p>当前 v{instance.version}。应用后将替换此区块内的组件配置，可撤销。</p>
				<Select style={{ width: "100%" }} aria-label="应用版本" value={version} onChange={setVersion}
					options={[...new Set([detail.templateVersion ?? 1, ...versions.flatMap(row => row.versionNo ?? [])])].map(v => ({ value: v, label: `v${v}` }))} />
				<div className="screen-asset-actions">
					<Button size="small" onClick={() => refresh(true)}>恢复版本默认尺寸</Button>
					<Button size="small" onClick={() => setEditing(true)}>打开区块编辑器</Button>
				</div>
			</div>}
		</Modal>
		{editing && detail && <BlockManagement initialAction="edit" item={detail} onClose={() => setEditing(false)} onChange={() => { setEditing(false); void browse(); }} />}
	</>;
}
