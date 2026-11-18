import { useEffect, useRef, useState } from "react";
import {
	listModelWorkbenchCatalogPage,
	type ModelWorkbenchCatalogPage,
	type ModelWorkbenchCatalogEntry,
} from "@/api/modelSpecApi";
import { Button } from "./PrototypePrimitives";
import { normalizeModelingRequestFailure } from "./services/planningProjectionService";

const TYPES: [string, string][] = [
	["", "全部对象"],
	["SOURCE", "贴源表"],
	["DIMENSION", "维度表"],
	["FACT", "明细表"],
	["SUMMARY", "汇总表"],
	["APPLICATION", "应用表"],
];
export function ModelWorkbenchObjectDirectory({ onOpen }: { onOpen: (entry: ModelWorkbenchCatalogEntry) => void }) {
	const [query, setQuery] = useState(""),
		[type, setType] = useState(""),
		[page, setPage] = useState(0),
		[retry, setRetry] = useState(0);
	const [view, setView] = useState<ModelWorkbenchCatalogPage | null>(null),
		[loading, setLoading] = useState(false),
		[failure, setFailure] = useState("");
	const epoch = useRef(0);
	useEffect(() => {
		const current = ++epoch.current;
		setLoading(true);
		setFailure("");
		const timer = setTimeout(
			() =>
				void listModelWorkbenchCatalogPage({
					page,
					size: 30,
					query,
					objectType: (type || undefined) as ModelWorkbenchCatalogEntry["objectType"] | undefined,
				})
					.then((next) => {
						if (current === epoch.current) setView(next);
					})
					.catch((error) => {
						if (current === epoch.current) {
							setView(null);
							setFailure(normalizeModelingRequestFailure(error, "对象目录读取失败。").message);
						}
					})
					.finally(() => {
						if (current === epoch.current) setLoading(false);
					}),
			200,
		);
		return () => {
			clearTimeout(timer);
			epoch.current++;
		};
	}, [query, type, page, retry]);
	return (
		<aside className="dmx-object-directory" aria-label="模型对象目录">
			<h3>对象目录</h3>
			<input
				aria-label="搜索模型对象"
				placeholder="搜索名称或编码"
				value={query}
				onChange={(e) => {
					setQuery(e.target.value);
					setPage(0);
				}}
			/>
			<select
				aria-label="目录对象类型"
				value={type}
				onChange={(e) => {
					setType(e.target.value);
					setPage(0);
				}}
			>
				{TYPES.map(([value, label]) => (
					<option key={value} value={value}>
						{label}
					</option>
				))}
			</select>
			{loading ? (
				<p role="status">加载中…</p>
			) : failure ? (
				<>
					<p role="alert">{failure}</p>
					<Button onClick={() => setRetry((v) => v + 1)}>重试</Button>
				</>
			) : !view?.content.length ? (
				<p>当前范围暂无对象。</p>
			) : (
				<ul>
					{view.content.map((entry) => (
						<li key={entry.id}>
							<Button type="link" onClick={() => onOpen(entry)} title={entry.code}>
								{entry.name || entry.code}
							</Button>
							<small>
								{entry.layer || "维度"} · {entry.domainId ? "已归属" : "未归属草稿"}
							</small>
						</li>
					))}
				</ul>
			)}
			{(view?.totalPages || 0) > 1 || page > 0 ? (
				<div>
					<Button disabled={loading || !page} onClick={() => setPage((v) => v - 1)}>
						上一页
					</Button>
					<span>
						{page + 1} / {view?.totalPages || 1}
					</span>
					<Button disabled={loading || !view || page + 1 >= view.totalPages} onClick={() => setPage((v) => v + 1)}>
						下一页
					</Button>
				</div>
			) : null}
		</aside>
	);
}
