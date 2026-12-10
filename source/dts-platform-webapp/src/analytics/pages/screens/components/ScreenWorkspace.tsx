import { Alert, Button, Input, Modal, Select, Spin } from "antd";
import { useEffect, useMemo, useState } from "react";
import { toast } from "sonner";
import { useUserInfo } from "@/store/userStore";
import { analyticsApi, type ScreenListItem } from "../../../api/analyticsApi";

type View = "all" | "created" | "shared" | "favorite";
type Workspace = { favorites: string[]; folders: { name: string; screens: string[] }[] };
const EMPTY_WORKSPACE: Workspace = { favorites: [], folders: [] };

function readWorkspace(key: string): Workspace | undefined {
	let value: Partial<Workspace> | null;
	try {
		const raw = localStorage.getItem(key);
		if (!raw) return EMPTY_WORKSPACE;
		value = JSON.parse(raw) as Partial<Workspace> | null;
	} catch {
		return undefined;
	}
	if (!value || !Array.isArray(value.favorites) || !Array.isArray(value.folders)) return undefined;
	return {
		favorites: value.favorites.filter(id => typeof id === "string"),
		folders: value.folders.filter(folder => typeof folder?.name === "string" && Array.isArray(folder.screens)),
	};
}

export function useScreenWorkspace() {
	const user = useUserInfo();
	const owner = user.id || user.username;
	const key = owner ? `dts.analytics.screens.workspace.v1:${owner}` : "";
	const saved = useMemo(() => key ? readWorkspace(key) : EMPTY_WORKSPACE, [key]);
	const [updated, setUpdated] = useState<{ key: string; workspace: Workspace }>();
	const workspace = updated?.key === key ? updated.workspace : saved ?? EMPTY_WORKSPACE;
	const [view, setView] = useState<View>("all");
	const [folder, setFolder] = useState("");
	const [dialog, setDialog] = useState<{ type: "folder" | "move"; target?: ScreenListItem }>();
	const [input, setInput] = useState("");
	const [error, setError] = useState("");
	useEffect(() => {
		if (saved === undefined) toast.warning("无法读取此浏览器中的星标和文件夹。");
	}, [saved]);

	function save(next: Workspace) {
		if (key) {
			try {
				localStorage.setItem(key, JSON.stringify(next));
			} catch {
				toast.warning("当前浏览器无法保存个人整理，本次会话内仍可使用。");
			}
		}
		setUpdated({ key, workspace: next });
	}

	const isFavorite = (id: ScreenListItem["id"]) => workspace.favorites.includes(String(id));
	function toggleFavorite(id: ScreenListItem["id"]) {
		const screenId = String(id);
		save({ ...workspace, favorites: isFavorite(id) ? workspace.favorites.filter(value => value !== screenId) : [...workspace.favorites, screenId] });
	}
	function openFolderDialog(target?: ScreenListItem) {
		setDialog({ type: target ? "move" : "folder", target });
		setInput(target ? workspace.folders.find(item => item.screens.includes(String(target.id)))?.name ?? "" : "");
		setError("");
	}
	function confirmFolder() {
		if (!dialog) return;
		if (dialog.type === "move" && dialog.target) {
			const id = String(dialog.target.id);
			save({ ...workspace, folders: workspace.folders.map(item => ({
				...item, screens: [...item.screens.filter(screenId => screenId !== id), ...(item.name === input ? [id] : [])],
			})) });
		} else {
			const name = input.trim();
			if (!name || workspace.folders.some(item => item.name === name)) {
				setError(name ? "已有同名文件夹。" : "请输入文件夹名称。");
				return;
			}
			save({ ...workspace, folders: [...workspace.folders, { name, screens: [] }] });
			setFolder(name);
		}
		setDialog(undefined);
	}
	function removeFolder() {
		save({ ...workspace, folders: workspace.folders.filter(item => item.name !== folder) });
		setFolder("");
	}

	const matches = (screen: ScreenListItem) => {
		if (view === "created" && screen.createdByMe !== true) return false;
		if (view === "shared" && screen.createdByMe !== false) return false;
		if (view === "favorite" && !isFavorite(screen.id)) return false;
		return !folder || workspace.folders.some(item => item.name === folder && item.screens.includes(String(screen.id)));
	};
	const controls = <>
		<Select<View> aria-label="大屏范围" size="small" value={view} onChange={setView} options={[
			{ value: "all", label: "全部大屏" }, { value: "created", label: "我创建的" },
			{ value: "shared", label: "与我共享" }, { value: "favorite", label: "我的星标" },
		]} />
		<Select aria-label="个人文件夹" size="small" value={folder} onChange={setFolder} options={[
			{ value: "", label: "全部文件夹" }, ...workspace.folders.map(item => ({ value: item.name, label: item.name })),
		]} />
		<Button size="small" onClick={() => openFolderDialog()}>新建文件夹</Button>
		{folder && <Button size="small" onClick={() => Modal.confirm({
			title: `移除文件夹「${folder}」？`, content: "文件夹中的大屏仍可在列表中找到。", onOk: removeFolder,
		})}>移除文件夹</Button>}
	</>;
	const folderDialog = <Modal open={Boolean(dialog)} title={dialog?.type === "move" ? "移入个人文件夹" : "新建个人文件夹"}
		onCancel={() => setDialog(undefined)} onOk={confirmFolder}>
		{error && <Alert type="error" message={error} />}
		{dialog?.type === "move" ? <Select aria-label="目标文件夹" className="w-full" value={input} onChange={setInput} options={[
			{ value: "", label: "未归入文件夹" }, ...workspace.folders.map(item => ({ value: item.name, label: item.name })),
		]} /> : <Input aria-label="文件夹名称" maxLength={60} value={input} onChange={event => setInput(event.target.value)} onPressEnter={confirmFolder} />}
	</Modal>;
	return { controls, folderDialog, filterKey: `${view}:${folder}`, matches, isFavorite, openFolderDialog, toggleFavorite };
}

type ArchivedScreen = Awaited<ReturnType<typeof analyticsApi.listArchivedScreens>>[number];

export function ScreenRecycleBin({ onClose, onRestore }: { onClose: () => void; onRestore: () => void }) {
	const [rows, setRows] = useState<ArchivedScreen[]>([]);
	const [loading, setLoading] = useState(true);
	const [busy, setBusy] = useState<number>();
	const [error, setError] = useState("");
	useEffect(() => {
		let active = true;
		void analyticsApi.listArchivedScreens().then(items => { if (active) setRows(items); })
			.catch(() => { if (active) setError("回收站读取失败，请重新打开后再试。"); })
			.finally(() => { if (active) setLoading(false); });
		return () => { active = false; };
	}, []);
	async function restore(item: ArchivedScreen) {
		setBusy(item.id);
		setError("");
		try {
			await analyticsApi.restoreArchivedScreen(item.id);
		} catch {
			setError("恢复失败，请稍后重试。");
			return;
		} finally {
			setBusy(undefined);
		}
		setRows(current => current.filter(row => row.id !== item.id));
		onRestore();
	}
	return <Modal open title="大屏回收站" footer={null} closable={busy === undefined} maskClosable={false} onCancel={onClose}>
		<p>可将自己创建的大屏恢复为草稿。确认发布后可重新配置共享权限。</p>
		{error && <Alert type="error" showIcon message={error} />}
		{loading ? <Spin /> : rows.length === 0 && !error ? <p>回收站为空。</p> : <ul className="max-h-96 overflow-auto pl-0">
			{rows.map(item => <li key={item.id} className="flex items-center justify-between gap-3 border-b border-border-default py-2">
				<span className="break-all">{item.name}</span>
				<Button size="small" disabled={busy !== undefined} loading={busy === item.id} onClick={() => void restore(item)}>恢复草稿</Button>
			</li>)}
		</ul>}
	</Modal>;
}
