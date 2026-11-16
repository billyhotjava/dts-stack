import { Modal } from "antd";
import { lazy, Suspense, useMemo, useState } from "react";
import type { DbtDraftFile } from "@/api/dbtImplementationDraftApi";
import { Button } from "./PrototypePrimitives";

const LazyDiff = lazy(() => import("./DbtCodeDiff").then((module) => ({ default: module.DbtCodeDiff })));

export function DbtProjectChanges({
	files,
	savedFiles,
	initialPath,
	scopeId,
	onClose,
}: {
	files: DbtDraftFile[];
	savedFiles: DbtDraftFile[];
	initialPath: string;
	scopeId: string;
	onClose: () => void;
}) {
	const before = useMemo(() => new Map(savedFiles.map((file) => [file.path, file.content])), [savedFiles]);
	const after = useMemo(() => new Map(files.map((file) => [file.path, file.content])), [files]);
	const paths = useMemo(
		() =>
			[...new Set([...before.keys(), ...after.keys()])]
				.sort()
				.filter((path) => before.has(path) !== after.has(path) || before.get(path) !== after.get(path)),
		[before, after],
	);
	const [selection, setSelection] = useState(initialPath);
	const path = paths.includes(selection) ? selection : paths[0] || "";
	const status = (item: string) => (!before.has(item) ? "新增" : !after.has(item) ? "待删除" : "修改");
	return (
		<Modal
			title="未保存文件变更"
			open
			footer={null}
			onCancel={onClose}
			width={1100}
			style={{ maxWidth: "calc(100vw - 24px)" }}
			destroyOnClose
		>
			{!paths.length ? (
				<output>当前文件内容已保存</output>
			) : (
				<div style={{ display: "flex", flexWrap: "wrap", gap: 12, minWidth: 0 }}>
					<nav aria-label="变更文件" style={{ flex: "1 1 200px", maxWidth: "100%", maxHeight: 460, overflow: "auto" }}>
						{paths.map((item) => (
							<Button
								key={item}
								type="text"
								className={path === item ? "active" : ""}
								onClick={() => setSelection(item)}
								aria-pressed={path === item}
								style={{ display: "block", width: "100%", textAlign: "left", overflowWrap: "anywhere" }}
							>
								{item} · {status(item)}
							</Button>
						))}
					</nav>
					<section aria-label="文件内容对比" style={{ flex: "3 1 620px", maxWidth: "100%", minWidth: 0 }}>
						<p>
							{path} · {status(path)}
						</p>
						<div style={{ display: "flex", justifyContent: "space-around" }}>
							<span>上次保存</span>
							<span>当前草稿</span>
						</div>
						<Suspense fallback={<output>正在打开文件对比…</output>}>
							<LazyDiff
								key={`${scopeId}:${path}`}
								scopeId={scopeId}
								path={path}
								before={before.get(path) || ""}
								after={after.get(path) || ""}
							/>
						</Suspense>
					</section>
				</div>
			)}
		</Modal>
	);
}
