import { useCallback, useEffect, useRef, useState } from "react";
import { useDrag } from "react-dnd";
import { analyticsApi, type ScreenTemplateItem } from "../../../api/analyticsApi";
import { componentLibrary } from "../componentLibrary";
import { BlockManagement } from "./BlockManagement";
import { BLOCK_CATEGORY, BLOCK_DRAG_TYPE, buildScreenBlock, componentBounds, decodeScreenBlock, type ScreenBlock } from "../screenBlocks";
import { useScreen } from "../ScreenContext";
import type { ScreenComponent } from "../types";
import { libraryPreviewStyle } from "./LibraryPreview";

const defaults = componentLibrary.flatMap(category => category.items);
function findBlockPreset(component: ScreenComponent) {
	const candidates = defaults.filter(item => item.type === component.type);
	const exact = candidates.find(item => item.name === component.name);
	if (exact || component.type !== "bar-chart") return exact ?? candidates[0];

	return candidates.find(({ defaultConfig }) =>
		Boolean(defaultConfig.diverging) === Boolean(component.config.diverging) &&
		Boolean(defaultConfig.horizontal) === Boolean(component.config.horizontal) &&
		(defaultConfig.stackMode || "") === (component.config.stackMode || ""),
	) ?? candidates[0];
}

function BlockPreview({ block }: { block: ScreenBlock }) {
	const bounds = componentBounds(block.components);
	return <div className="screen-block-preview">
		<svg viewBox={`${bounds.x} ${bounds.y} ${bounds.width} ${bounds.height}`} width="100%" height="100%" aria-hidden="true">
			{block.components.filter(c => c.visible).map(c => {
				const preset = findBlockPreset(c);
				const preview = preset && libraryPreviewStyle(c.type, preset.name);
				const fill = String(c.config.fillColor || c.config.backgroundColor || "#244569");
				const label = String(c.config.text ?? c.config.title ?? c.name);
				return <svg key={c.id} x={c.x} y={c.y} width={c.width} height={c.height}>
					{c.type === "shape" ? <rect width={c.width} height={c.height} fill={fill} rx={Number(c.config.radius) || 0} /> :
						c.type === "title" ? <text y="60%" fontSize={Number(c.config.fontSize) || 22} fill={String(c.config.color || "#e6efff")}>{label}</text> :
						<foreignObject width={c.width} height={c.height}><div style={{ width: c.width, height: c.height, backgroundColor: fill, ...preview }}>{!preview && label}</div></foreignObject>}
				</svg>;
			})}
		</svg>
	</div>;
}

function BlockCard({ summary, onManage }: { summary: ScreenTemplateItem; onManage: () => void }) {
	const { state, dispatch, editorReadonly } = useScreen();
	const [block, setBlock] = useState<ScreenBlock | null>(null);
	const [error, setError] = useState("");
	const [visible, setVisible] = useState(false);
	const ref = useRef<HTMLDivElement | null>(null);
	useEffect(() => {
		const observer = new IntersectionObserver(entries => {
			if (entries.some(entry => entry.isIntersecting)) {
				setVisible(true);
				observer.disconnect();
			}
		});
		if (ref.current) observer.observe(ref.current);
		return () => observer.disconnect();
	}, []);
	useEffect(() => {
		if (!visible) return;
		let active = true;
		async function load() {
			const detail = summary.components ? summary : await analyticsApi.getScreenTemplate(summary.id);
			const publishedVersion = detail.publishedVersion;
			const readPublishedSnapshot = detail.listed && publishedVersion && (detail.canManage !== false || publishedVersion !== detail.templateVersion);
			const pinned = readPublishedSnapshot
				? await analyticsApi.getScreenTemplateVersion(summary.id, publishedVersion)
				: undefined;
			if (readPublishedSnapshot && !pinned?.snapshot) {
				throw new Error("已发布版本暂不可读取");
			}
			const decoded = decodeScreenBlock(detail, pinned);
			if (active) { setBlock(decoded); setError(""); }
		}
		setBlock(null);
		void load().catch(e => { if (active) setError(e instanceof Error ? e.message : "区块加载失败"); });
		return () => { active = false; };
	}, [summary, visible]);
	const [, drag] = useDrag(() => ({ type: BLOCK_DRAG_TYPE, item: () => block, canDrag: !!block && !editorReadonly }), [block, editorReadonly]);
	const attach = useCallback((node: HTMLDivElement | null) => { ref.current = node; drag(node); }, [drag]);
	return <div ref={attach} className="screen-block-card" data-testid="screen-block-card">
		{block && <BlockPreview block={block} />}
		<button type="button" disabled={!block || editorReadonly} title="拖到画布指定位置，或点击插入画布中央"
			onClick={() => {
				if (block && !editorReadonly) dispatch({ type: "INSERT_SCREEN_BLOCK", payload: {
					block, x: state.config.width / 2, y: state.config.height / 2,
				} });
			}}>{summary.name}</button>
		{summary.visibilityScope === "team" && <small>{summary.publishedVersion ? `部门 · 已发布 v${summary.publishedVersion}` : "部门 · 待发布"}</small>}
		<button type="button" className="screen-block-manage" aria-label={`管理区块 ${summary.name}`} onClick={onManage}>管理</button>
		{error && <small role="alert">{error}</small>}
	</div>;
}

export function BlockLibrary({ query }: { query: string }) {
	const { state, editorReadonly } = useScreen();
	const [list, setList] = useState<ScreenTemplateItem[]>([]);
	const [managed, setManaged] = useState<ScreenTemplateItem | null>(null);
	const [loading, setLoading] = useState(true);
	const [saving, setSaving] = useState(false);
	const [name, setName] = useState("");
	const [scope, setScope] = useState<"personal" | "team">("personal");
	const [filter, setFilter] = useState("");
	const [error, setError] = useState("");
	const [notice, setNotice] = useState("");
	useEffect(() => {
		let active = true;
		Promise.all([
			analyticsApi.listScreenTemplates({ category: BLOCK_CATEGORY, visibility: "personal" }),
			analyticsApi.listScreenTemplates({ category: BLOCK_CATEGORY, visibility: "team" }),
		])
			.then(([personal, team]) => { if (active) setList([...personal, ...team]); })
			.catch(e => { if (active) setError(String(e.message || e)); })
			.finally(() => { if (active) setLoading(false); });
		return () => { active = false; };
	}, []);
	const save = async () => {
		if (!name.trim() || editorReadonly || !state.selectedIds.length || saving || loading) return;
		setSaving(true); setError(""); setNotice("");
		const block = buildScreenBlock(state.config, state.selectedIds);
		const { width, height } = componentBounds(block.components);
		try {
			const created = await analyticsApi.createScreenTemplate({
				name: name.trim(), category: BLOCK_CATEGORY, visibilityScope: scope, listed: false,
				width, height, theme: state.config.theme, components: block.components, globalVariables: block.variables,
			});
			setList(previous => [created, ...previous]);
			setNotice(scope === "team" ? `已保存「${created.name}」为部门草稿` : `已保存「${created.name}」`); setName("");
		} catch (e) {
			setError(e instanceof Error ? e.message : "保存区块失败");
		} finally { setSaving(false); }
	};
	const matches = list.filter(row => (!filter || row.visibilityScope === filter) && row.name?.toLowerCase().includes(query.trim().toLowerCase()));
	const selectedCount = state.selectedIds.length;
	return <div className="screen-block-library">
		{!editorReadonly && selectedCount > 0 && <form onSubmit={e => { e.preventDefault(); void save(); }}>
			<strong>已选 {selectedCount} 个组件</strong>
			<label>区块名称<input className="property-input" value={name} maxLength={255} onChange={e => setName(e.target.value)} /></label>
			<label>保存范围<select className="property-input" value={scope}
				onChange={e => setScope(e.target.value === "team" ? "team" : "personal")}>
				<option value="personal">个人区块</option><option value="team">部门草稿</option>
			</select></label>
			<button type="submit" className="toolbar-btn" disabled={!name.trim() || saving || loading}>
				{saving ? "正在保存…" : "将选区保存为区块"}
			</button>
		</form>}
		{error && <div role="alert">{error}</div>}
		{notice && <small role="status">{notice}</small>}
		{list.length > 0 && <select aria-label="筛选区块范围" className="property-input" value={filter} onChange={event => setFilter(event.target.value)}>
			<option value="">全部区块</option><option value="personal">个人区块</option><option value="team">部门区块</option>
		</select>}
		{loading && <small>正在加载区块…</small>}
		{!loading && !error && list.length === 0 && <div className="screen-block-empty">
			<strong>暂无区块</strong>
			<p>保存一组组件及其布局，即可在其他大屏复用。</p>
			{!editorReadonly && selectedCount === 0 && <p>先在画布选中组件，按住 Shift 可多选。</p>}
		</div>}
		{list.length > 0 && matches.length === 0 && <small>没有匹配的区块</small>}
		{matches.map(row => <BlockCard key={row.id} summary={row} onManage={() => setManaged(row)} />)}
		{managed && <BlockManagement item={managed} onClose={() => setManaged(null)} onChange={updated => {
			setList(previous => {
				const index = previous.findIndex(row => row.id === managed.id);
				if (!updated) return previous.filter(row => row.id !== managed.id);
				if (updated.id !== managed.id) return [updated, ...previous];
				return previous.map((row, i) => i === index ? updated : row);
			});
			setManaged(null);
		}} />}
	</div>;
}
