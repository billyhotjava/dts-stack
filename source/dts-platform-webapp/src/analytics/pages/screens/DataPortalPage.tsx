import { Button, Input, Spin } from "antd";
import { useCallback, useEffect, useMemo, useState } from "react";
import { Link, Navigate, useLocation, useParams, useSearchParams } from "react-router";
import { useMenuRouteAccess } from "@/hooks/useMenuRouteAccess";
import { CompactTable } from "@/components/table";
import { analyticsApi, type ScreenListItem } from "../../api/analyticsApi";
import { PageContainer } from "../../components/PageContainer/PageContainer";
import { resolveRouteForOpen } from "../../helpers/resolveAnalyticsUrl";
import { ClassificationTag } from "./components/ClassificationTag";
import { PortalPreviewFrame } from "./PortalPreviewFrame";
import { filterScreenList, ScreenDomainSelect, ScreenDomainSidebar, useScreenDomains } from "./screenDomains";
import { portalScreenColumns } from "./screenListColumns";

export default function DataPortalPage() {
	const { contentType, contentId, screenId, bindingId } = useParams();
	const { search } = useLocation();
	const canOpen = useMenuRouteAccess();
	const [params, setParams] = useSearchParams();
	const [revision, setRevision] = useState(0);
	const [screens, setScreens] = useState<ScreenListItem[]>([]);
	const [legacyTarget, setLegacyTarget] = useState<{ bindingId: string; path: string } | null>(null);
	const [loading, setLoading] = useState(true);
	const [failed, setFailed] = useState(false);
	const [pageSize, setPageSize] = useState(10);
	const selectedDomain = params.get("domain") || undefined;
	const keyword = params.get("q") || "";
	const page = Math.max(1, Math.trunc(Number(params.get("page"))) || 1);
	const updateFilter = useCallback(
		(key: string, value?: string) => {
			setParams(
				(current) => {
					const next = new URLSearchParams(current);
					if (value) next.set(key, value);
					else next.delete(key);
					if (key !== "page") next.delete("page");
					return next;
				},
				{ replace: true },
			);
		},
		[setParams],
	);
	const setDomain = useCallback((value?: string) => updateFilter("domain", value), [updateFilter]);
	const domains = useScreenDomains(selectedDomain, setDomain, revision);
	useEffect(() => {
		let active = true;
		setLoading(true);
		setFailed(false);
		async function load() {
			if (bindingId) {
				const portal = await analyticsApi.getDataPortal();
				const item = portal.items.find((binding) => String(binding.id) === bindingId);
				if (active && item) {
					const path = item.content_type === "SCREEN" ? `/bi/portal/${item.content_id}` : "/bi/portal";
					setLegacyTarget({ bindingId, path });
				} else if (active) setLegacyTarget(null);
				return;
			}
			const rows = await analyticsApi.listScreens({ publishedOnly: true });
			if (active) setScreens(rows.filter((row) => Number(row.publishedVersionNo) > 0 && row.canRead !== false));
		}
		void load()
			.catch(() => {
				if (active) setFailed(true);
			})
			.finally(() => {
				if (active) setLoading(false);
			});
		return () => {
			active = false;
		};
	}, [bindingId, revision]);

	const rows = useMemo(() => filterScreenList(screens, domains, keyword, "published"), [screens, domains, keyword]);
	const id = contentId ?? screenId;
	const selected = id && screens.find((row) => String(row.id) === id);
	const listPath = `/bi/portal${search}`;
	const refresh = () => setRevision((value) => value + 1);
	if (contentType?.toUpperCase() === "DASHBOARD") return <Navigate replace to={listPath} />;
	if (bindingId && legacyTarget?.bindingId === bindingId && !failed)
		return <Navigate replace to={legacyTarget.path + search} />;

	return (
		<PageContainer padding="md">
			<div data-testid="data-portal-page" className="space-y-4">
				<header className="flex items-center justify-between gap-3">
					<h1 className="m-0 text-xl font-semibold">数据门户</h1>
					<div className="flex items-center gap-2">
						<Button onClick={refresh}>刷新</Button>
						{canOpen("/bi/screens") && (
							<Link
								to="/bi/screens"
								className="inline-flex min-h-8 items-center rounded-md border border-solid border-brand px-3 text-sm text-brand no-underline"
							>
								大屏管理
							</Link>
						)}
					</div>
				</header>
				{failed ? (
					<div role="alert" data-testid="data-portal-error">
						大屏加载失败。<Button onClick={refresh}>重新加载</Button>
					</div>
				) : loading ? (
					<div data-testid="data-portal-loading">
						<Spin /> 正在加载大屏
					</div>
				) : bindingId || id ? (
					<div className="space-y-3">
						<Link
							to={listPath}
							className="inline-flex min-h-8 items-center rounded-md border border-solid border-border px-3 text-sm text-text-primary no-underline"
						>
							返回大屏列表
						</Link>
						{selected && (!contentType || contentType.toUpperCase() === "SCREEN") ? (
							<PortalPreviewFrame available dark>
								<div className="flex h-full min-h-[680px] flex-col">
									<div className="flex flex-wrap items-center justify-between gap-2 border-0 border-b border-solid border-white/10 bg-[#101c2d] px-4 py-2 text-white">
										<div className="min-w-0 truncate font-medium">
											{selected.name || "未命名大屏"} · 已发布 v{selected.publishedVersionNo}
										</div>
										<ClassificationTag value={selected.classification} size="small" />
									</div>
									<iframe
										data-testid="data-portal-runtime"
										title={`${selected.name || "数据大屏"}运行页`}
										src={resolveRouteForOpen(
											`/bi/screens/${encodeURIComponent(String(selected.id))}/preview?mode=published&fallbackDraft=false&embed=1&scaleMode=fit`,
										)}
										className="min-h-[620px] w-full flex-1 border-0 bg-[#08121f]"
									/>
								</div>
							</PortalPreviewFrame>
						) : (
							<p role="status">该大屏当前不可用，可能已下线或没有查看权限。</p>
						)}
					</div>
				) : (
					<div className="flex min-h-[620px] gap-4 overflow-hidden">
						<ScreenDomainSidebar {...domains} />
						<div className="min-w-0 flex-1 space-y-4">
							<div className="flex flex-wrap items-center gap-3 rounded-lg border border-border-default bg-surface-card px-4 py-3">
								<ScreenDomainSelect {...domains} />
								<Input.Search
									className="w-full max-w-sm"
									placeholder="搜索大屏名称或描述"
									allowClear
									value={keyword}
									onChange={(e) => updateFilter("q", e.target.value)}
								/>
								<span>共 {rows.length} 个大屏</span>
							</div>
							{rows.length ? (
								<CompactTable<ScreenListItem>
									autoSort={false}
									rowKey="id"
									tableLayout="fixed"
									scroll={{ x: "100%" }}
									dataSource={rows}
									columns={portalScreenColumns((row) => (
										<Link to={`/bi/portal/${encodeURIComponent(String(row.id))}${search}`}>
											{row.name || "未命名大屏"}
										</Link>
									))}
									pagination={{
										current: Math.min(page, Math.ceil(rows.length / pageSize)),
										pageSize,
										total: rows.length,
										showSizeChanger: true,
										onChange: (next, size) => {
											setPageSize(size);
											updateFilter("page", String(size === pageSize ? next : 1));
										},
									}}
								/>
							) : (
								<p data-testid="data-portal-empty">{keyword ? "未找到匹配的大屏" : "该数据域暂无可查看的已发布大屏"}</p>
							)}
						</div>
					</div>
				)}
			</div>
		</PageContainer>
	);
}
