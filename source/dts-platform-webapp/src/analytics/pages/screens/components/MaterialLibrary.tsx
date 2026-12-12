import { useEffect, useState, type FormEvent } from "react";
import { Modal } from "antd";
import apiClient from "@/api/apiClient";
import { analyticsApi, type ScreenTemplateItem } from "../../../api/analyticsApi";
import { generateId, useScreen } from "../ScreenContext";
import { MATERIAL_CATEGORY } from "../screenBlocks";
import { isSafeSrcUrl, safeCssBackgroundUrl } from "../sanitize";
import { resolveScreenImageUploadUrl, getScreenImageUploadErrorMessage, SCREEN_IMAGE_UPLOAD_LIMIT_BYTES } from "../utils/screenImageUpload";
import { assertScreenMediaBudget, embeddedMediaType, encodeScreenMedia, isRelativeScreenAssetUrl, SCREEN_MEDIA_FILE_LIMIT } from "../utils/screenMediaAssets";
import { BuiltinIcons } from "./BuiltinIcons";
import { BuiltinMaterials } from "./BuiltinMaterials";

const kinds = ["图片", "背景", "图标", "视频", "GeoJSON"] as const;
type Kind = typeof kinds[number];
const isImage = (kind: Kind) => kind !== "视频" && kind !== "GeoJSON";
const kindOf = (row: ScreenTemplateItem) => kinds.find(kind => row.tags?.includes(kind)) ?? "图片";
const fileAccept = (kind: Kind) => kind === "视频" ? ".mp4,.webm,.ogg,.ogv" : kind === "GeoJSON" ? ".json,.geojson" : "image/*";
type MaterialDraft = { name: string; kind: Kind; folder: string; url: string };
const emptyDraft: MaterialDraft = { name: "", kind: "图片", folder: "", url: "" };

function isMaterialSource(kind: Kind, url: string): boolean {
	if (isImage(kind)) return isSafeSrcUrl(url);
	const mediaType = embeddedMediaType(url);
	if (mediaType) return kind === "视频" ? mediaType.startsWith("video/") : mediaType === "application/geo+json";
	return /^https?:\/\//i.test(url) || isRelativeScreenAssetUrl(url);
}

const MATERIAL_SOURCES = ["图标", "内置素材", "我的素材"] as const;
type MaterialSource = typeof MATERIAL_SOURCES[number];

export function MaterialLibrary({ query }: { query: string }) {
	const [source, setSource] = useState<MaterialSource>("图标");
	return <section aria-label="素材库">
		<div className="screen-material-tabs" role="group" aria-label="素材来源">
			{MATERIAL_SOURCES.map(item => <button key={item} type="button" className="component-library-scope-btn"
				aria-pressed={source === item} onClick={() => setSource(item)}>{item}</button>)}
		</div>
		<div hidden={source !== "图标"}><BuiltinIcons query={query} /></div>
		<div hidden={source !== "内置素材"}><BuiltinMaterials query={query} /></div>
		<div hidden={source !== "我的素材"}><PersonalMaterials query={query} /></div>
	</section>;
}

function PersonalMaterials({ query }: { query: string }) {
	const { state, editorReadonly, addComponent, updateComponent, updateConfig } = useScreen();
	const [rows, setRows] = useState<ScreenTemplateItem[]>([]);
	const [filter, setFilter] = useState<Kind | "">("");
	const [folderFilter, setFolderFilter] = useState("");
	const [draft, setDraft] = useState<MaterialDraft>(emptyDraft);
	const [file, setFile] = useState<File>();
	const [embedded, setEmbedded] = useState<string>();
	const [editing, setEditing] = useState<ScreenTemplateItem>();
	const [archiving, setArchiving] = useState<ScreenTemplateItem>();
	const [formKey, setFormKey] = useState(0);
	const [busy, setBusy] = useState(false);
	const [loading, setLoading] = useState(true);
	const [notice, setNotice] = useState("");
	const [error, setError] = useState("");

	useEffect(() => {
		let active = true;
		void analyticsApi.listScreenTemplates({ category: MATERIAL_CATEGORY, visibility: "personal", listed: false })
			.then(items => { if (active) setRows(items); })
			.catch(e => { if (active) setError(String(e.message || e)); })
			.finally(() => { if (active) setLoading(false); });
		return () => { active = false; };
	}, []);

	async function save(e: FormEvent) {
		e.preventDefault();
		if (busy || !draft.name.trim() || (!file && !draft.url.trim() && !embedded)) return;
		setBusy(true); setError(""); setNotice("");
		try {
			let url = draft.url.trim() || embedded || "";
			if (file) {
				if (isImage(draft.kind)) {
					if (file.size > SCREEN_IMAGE_UPLOAD_LIMIT_BYTES) throw new Error("图片大小不能超过 20 MB");
					const data = new FormData();
					data.append("file", file);
					const response = await apiClient.post<{ url?: string }>({ url: "/infra/screen-images/upload", data });
					url = resolveScreenImageUploadUrl(response) ?? "";
					if (!url) throw new Error("图片上传没有返回有效地址");
					setDraft(current => ({ ...current, url })); setFile(undefined); setFormKey(value => value + 1);
				} else {
					if (file.size > SCREEN_MEDIA_FILE_LIMIT) throw new Error("视频或 GeoJSON 文件不能超过 8 MB。");
					url = encodeScreenMedia(new Uint8Array(await file.arrayBuffer()), draft.kind === "视频" ? "video" : "geojson", file.name);
				}
			}
			if (!isMaterialSource(draft.kind, url)) {
				throw new Error("请输入有效的素材地址");
			}
			const body = { name: draft.name.trim(), category: MATERIAL_CATEGORY, listed: false, visibilityScope: "personal",
				tags: [draft.kind], description: draft.folder.trim(), backgroundImage: url, components: [], globalVariables: [] };
			const saved = editing ? await analyticsApi.updateScreenTemplate(editing.id, body) : await analyticsApi.createScreenTemplate(body);
			setRows(current => [saved, ...current.filter(row => row.id !== saved.id)]);
			reset();
			setNotice(`已保存「${saved.name}」`);
		} catch (e) { setError(getScreenImageUploadErrorMessage(e)); }
		finally { setBusy(false); }
	}

	function reset() {
		setEditing(undefined); setDraft(emptyDraft); setFile(undefined); setEmbedded(undefined); setFormKey(value => value + 1);
	}

	async function archive() {
		if (!archiving || busy) return;
		setBusy(true); setError("");
		try {
			await analyticsApi.deleteScreenTemplate(archiving.id);
			setRows(current => current.filter(row => row.id !== archiving.id));
			setArchiving(undefined);
		} catch (e) { setError(e instanceof Error ? e.message : "素材归档失败"); }
		finally { setBusy(false); }
	}

	const selected = state.config.components.find(c => state.selectedIds.length === 1 && c.id === state.selectedIds[0]);
	async function loadAsset(row: ScreenTemplateItem) {
		return row.backgroundImage === undefined ? await analyticsApi.getScreenTemplate(row.id) : row;
	}

	async function editAsset(row: ScreenTemplateItem) {
		setBusy(true); setError("");
		try {
			const material = await loadAsset(row);
			const url = material.backgroundImage ?? "";
			const isEmbedded = Boolean(embeddedMediaType(url));
			setFile(undefined); setFormKey(value => value + 1); setEditing(material);
			setEmbedded(isEmbedded ? url : undefined);
			setDraft({ name: material.name ?? "", kind: kindOf(material), folder: material.description ?? "", url: isEmbedded ? "" : url });
		} catch (e) { setError(getScreenImageUploadErrorMessage(e)); }
		finally { setBusy(false); }
	}

	async function useMaterial(row: ScreenTemplateItem, asBackground = false) {
		const kind = kindOf(row);
		if (editorReadonly || busy) return;
		setError(""); setNotice("");
		if (kind === "GeoJSON" && (!selected || !["map-chart", "map3D-chart"].includes(selected.type) || selected.locked)) {
			setError("GeoJSON 用于区域底图，请选择可编辑的二维或三维地图。轨迹和飞线使用路线坐标数据。");
			return;
		}
		setBusy(true);
		try {
			const material = await loadAsset(row);
			const url = material.backgroundImage ?? "";
			if (!isMaterialSource(kind, url)) throw new Error("该素材的文件或地址不可用。");
			if (asBackground) {
				if (!safeCssBackgroundUrl(url)) throw new Error("该素材地址不能用于背景。");
				updateConfig({ backgroundImage: url }); return;
			}
			if (kind === "GeoJSON" && selected) {
				const config = { ...selected.config, geoJson: undefined, svgMap: undefined, geoJsonUrl: url,
					mapName: `dts-material-${material.id}-v${material.templateVersion ?? 1}`, usePresetGeoJson: false };
				assertScreenMediaBudget(state.config.components.map(component => component.id === selected.id ? { config } : component));
				updateComponent(selected.id, { config }); return;
			}
			const type = kind === "视频" ? "video" : "image";
			const props = type === "video" ? { src: url, controls: true, muted: true } : { src: url, fit: "contain" };
			if (selected?.type === type && !selected.locked) {
				const config = { ...selected.config, ...props };
				assertScreenMediaBudget(state.config.components.map(component => component.id === selected.id ? { config } : component));
				updateComponent(selected.id, { config }); return;
			}
			assertScreenMediaBudget([...state.config.components, { config: props }]);
			const width = Math.min(state.config.width, kind === "图标" ? 96 : 360);
			const height = Math.min(state.config.height, kind === "图标" ? 96 : 210);
			addComponent({
				id: generateId(), type, name: material.name ?? kind, width, height,
				x: Math.round((state.config.width - width) / 2), y: Math.round((state.config.height - height) / 2),
				zIndex: Math.max(0, ...state.config.components.map(c => c.zIndex)) + 1, visible: true, locked: false, config: props,
			});
		} catch (e) { setError(getScreenImageUploadErrorMessage(e)); }
		finally { setBusy(false); }
	}

	const folders = Array.from(new Set(rows.flatMap(row => row.description ? [row.description] : []))).sort();
	const matches = rows.filter(row => (!filter || kindOf(row) === filter) && (!folderFilter || row.description === folderFilter)
		&& (!query.trim() || `${row.name} ${row.description ?? ""}`.toLowerCase().includes(query.trim().toLowerCase())));
	return <section className="screen-block-library">
		<form onSubmit={e => void save(e)}>
			<label>素材名称<input className="property-input" value={draft.name} maxLength={255} onChange={e => setDraft({ ...draft, name: e.target.value })} /></label>
			<label>素材类型<select aria-label="素材类型" className="property-input" value={draft.kind} onChange={e => {
				setDraft({ ...draft, kind: e.target.value as Kind }); setFile(undefined); setEmbedded(undefined); setFormKey(value => value + 1);
			}}>{kinds.map(kind => <option key={kind}>{kind}</option>)}</select></label>
			<label>素材文件夹<input className="property-input" value={draft.folder} maxLength={100} list="designer-material-folders"
				onChange={e => setDraft({ ...draft, folder: e.target.value })} /></label>
			<datalist id="designer-material-folders">{folders.map(folder => <option key={folder} value={folder} />)}</datalist>
			<label>素材地址<input className="property-input" value={draft.url} onChange={e => setDraft({ ...draft, url: e.target.value })} /></label>
			<input key={formKey} aria-label={`上传${draft.kind}素材`} type="file" accept={fileAccept(draft.kind)} onChange={e => {
				const next = e.target.files?.[0]; setFile(next);
				if (next && !draft.name.trim()) setDraft({ ...draft, name: next.name.replace(/\.[^.]*/, "") });
			}} />
			{!isImage(draft.kind) && <small>{embedded && !file ? "已保存本地文件，可选择新文件替换。" : "本地视频和 GeoJSON 单个最多 8 MB，可随大屏离线迁移。"}</small>}
			<div className="screen-asset-actions">
				<button type="submit" className="component-library-scope-btn" disabled={busy || loading || !draft.name.trim() || (!file && !draft.url.trim() && !embedded)}>{editing ? "保存素材修改" : "保存到素材库"}</button>
				{editing && <button type="button" className="component-library-scope-btn" onClick={reset}>取消修改</button>}
			</div>
		</form>
		{notice && <div role="status">{notice}</div>}
		{error && <div role="alert">{error}</div>}
		<div className="screen-asset-actions">
			<select aria-label="筛选素材类型" value={filter} onChange={e => setFilter(e.target.value as Kind | "")}>
				<option value="">全部类型</option>{kinds.map(kind => <option key={kind}>{kind}</option>)}
			</select>
			<select aria-label="筛选素材文件夹" value={folderFilter} onChange={e => setFolderFilter(e.target.value)}>
				<option value="">全部文件夹</option>{folders.map(folder => <option key={folder}>{folder}</option>)}
			</select>
		</div>
		{loading && <small>正在加载素材…</small>}
		{!loading && !error && !matches.length && <small>没有匹配的素材</small>}
		{matches.map(row => <article key={row.id} className="screen-block-card">
			{isImage(kindOf(row)) && row.backgroundImage && isSafeSrcUrl(row.backgroundImage) &&
				<img className="screen-material-thumb" alt="" loading="lazy" src={row.backgroundImage} />}
			<strong>{row.name}</strong><small>{kindOf(row)}{row.description && ` · ${row.description}`}</small>
			<div className="screen-asset-actions">
				<button type="button" disabled={editorReadonly || busy} onClick={() => void useMaterial(row)}>使用素材</button>
				{isImage(kindOf(row)) && <button type="button" disabled={editorReadonly || busy} onClick={() => void useMaterial(row, true)}>设为背景</button>}
				<button type="button" disabled={busy} onClick={() => void editAsset(row)}>编辑素材</button>
				<button type="button" disabled={busy} onClick={() => setArchiving(row)}>归档素材</button>
			</div>
		</article>)}
		<Modal open={!!archiving} title="归档素材" okText="归档" cancelText="取消" onCancel={() => setArchiving(undefined)}
		 onOk={() => void archive()} confirmLoading={busy}>
			<p>「{archiving?.name}」将从素材库移除，已使用该素材的大屏仍可访问原地址。</p>
			{error && <div role="alert">{error}</div>}
		</Modal>
	</section>;
}
