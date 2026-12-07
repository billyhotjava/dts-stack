import { Button, Input, Spin } from "antd";
import { useEffect, useState } from "react";
import { Navigate, useNavigate, useLocation, useParams, useSearchParams } from "react-router";
import { analyticsApi, type ScreenListItem } from "../../api/analyticsApi";
import { PageContainer } from "../../components/PageContainer/PageContainer";
import { resolveRouteForOpen } from "../../helpers/resolveAnalyticsUrl";
import { ClassificationTag } from "./components/ClassificationTag";
import { PortalPreviewFrame } from "./PortalPreviewFrame";
import { PortalScreenTree } from "./PortalScreenTree";
import { useScreenDomainCatalog } from "./screenDomains";

export default function DataPortalPage() {
	const { contentType, contentId, screenId, bindingId } = useParams();
	const { search } = useLocation();
	const navigate = useNavigate();
	const [params, setParams] = useSearchParams();
	const [revision, setRevision] = useState(0);
	const [screens, setScreens] = useState<ScreenListItem[]>([]);
	const [legacyTarget, setLegacyTarget] = useState<{ bindingId: string; path: string } | null>(null);
	const [loading, setLoading] = useState(true);
	const [failed, setFailed] = useState(false);
	const keyword = params.get("q") || "";
	const domains = useScreenDomainCatalog(revision);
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
					return;
				} else if (active) setLegacyTarget(null);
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

	const id = contentId ?? screenId;
	const selected =
		(!contentType || contentType.toUpperCase() === "SCREEN") && screens.find((row) => String(row.id) === id);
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
					<Button onClick={refresh}>刷新</Button>
				</header>
				{failed ? (
					<div role="alert" data-testid="data-portal-error">
						大屏加载失败。<Button onClick={refresh}>重新加载</Button>
					</div>
				) : loading ? (
					<div data-testid="data-portal-loading">
						<Spin /> 正在加载大屏
					</div>
				) : (
					<div className="flex min-h-[620px] flex-col gap-4 lg:flex-row">
						<aside
							aria-label="数据域"
							className="w-full min-w-0 shrink-0 rounded-lg border border-solid border-border-default bg-surface-card p-3 lg:w-[280px] xl:w-[300px]"
						>
							<h2 className="mb-3 mt-0 text-sm font-semibold">数据域</h2>
							<Input.Search
								aria-label="搜索大屏名称或描述"
								placeholder="搜索大屏名称或描述"
								allowClear
								value={keyword}
								onChange={(e) => setParams(e.target.value ? { q: e.target.value } : {}, { replace: true })}
							/>
							<div className="mt-3 max-h-[45vh] overflow-auto lg:max-h-[75vh]">
								{domains.domainError ? (
									<p role="alert">数据域加载失败，请刷新重试。</p>
								) : domains.domainTreeLoading ? (
									<Spin />
								) : (
									<PortalScreenTree
										key={keyword.trim()}
										catalog={domains}
										screens={screens}
										keyword={keyword}
										selectedId={selected ? id : undefined}
										onSelect={(next) => navigate(`/bi/portal/${encodeURIComponent(next)}${search}`)}
									/>
								)}
							</div>
						</aside>
						<PortalPreviewFrame available={Boolean(selected)} dark={Boolean(selected)}>
							{selected ? (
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
							) : (
								<div
									className="flex min-h-[520px] items-center justify-center p-4 text-center text-text-secondary"
									role="status"
								>
									{id || bindingId ? (
										"该大屏当前不可用，可能已下线或没有查看权限。"
									) : screens.length ? (
										"请选择大屏预览"
									) : (
										<span data-testid="data-portal-empty">暂无可查看的已发布大屏</span>
									)}
								</div>
							)}
						</PortalPreviewFrame>
					</div>
				)}
			</div>
		</PageContainer>
	);
}
