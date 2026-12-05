import { useCallback, useEffect, useMemo, useState } from "react";
import { Button, Card, Empty, Input, Space, Spin, Tag, message } from "antd";
import { analyticsApi, type ScreenTemplateItem } from "../../../api/analyticsApi";
import { ScreenImageAssetLibraryPanel } from "./ScreenImageLibraryModal";

export type ScreenResourceLibraryMode = "templates" | "assets";

interface ScreenResourceLibraryPanelProps {
	mode: ScreenResourceLibraryMode;
	onUseTemplate?: (template: ScreenTemplateItem) => void;
}

export function ScreenResourceLibraryPanel({ mode, onUseTemplate }: ScreenResourceLibraryPanelProps) {
	const [templates, setTemplates] = useState<ScreenTemplateItem[]>([]);
	const [loading, setLoading] = useState(false);
	const [error, setError] = useState<string | null>(null);
	const [keyword, setKeyword] = useState("");
	const [category, setCategory] = useState<string>("ALL");

	const loadTemplates = useCallback(async () => {
		if (mode !== "templates") return;
		setLoading(true);
		setError(null);
		try {
			const list = await analyticsApi.listScreenTemplates();
			setTemplates(Array.isArray(list) ? list : []);
		} catch (err) {
			setTemplates([]);
			setError(err instanceof Error ? err.message : "模板资源库加载失败");
		} finally {
			setLoading(false);
		}
	}, [mode]);

	useEffect(() => {
		if (mode === "templates") {
			void loadTemplates();
		}
	}, [loadTemplates, mode]);

	const categories = useMemo(() => {
		const set = new Set<string>();
		for (const item of templates) {
			const cat = String(item.category || "").trim();
			if (cat) set.add(cat);
		}
		return ["ALL", ...Array.from(set)];
	}, [templates]);

	const filteredTemplates = useMemo(() => {
		const q = keyword.trim().toLowerCase();
		return templates.filter((item) => {
			if (category !== "ALL" && String(item.category || "").trim() !== category) return false;
			if (!q) return true;
			const haystack = [item.name, item.description, item.category, ...(item.tags || [])]
				.filter(Boolean)
				.join(" ")
				.toLowerCase();
			return haystack.includes(q);
		});
	}, [category, keyword, templates]);

	if (mode === "assets") {
		return (
			<Card
				title="可视化图片素材资源库"
				extra={<span className="text-xs text-text-secondary">支持按背景、图标、装饰、通用分类浏览、上传、重命名与维护</span>}
				data-testid="screens-asset-library-page"
			>
				<ScreenImageAssetLibraryPanel active mode="manage" />
			</Card>
		);
	}

	return (
		<Card
			title="可视化模板资源库"
			data-testid="screens-template-library-page"
			extra={
				<Space wrap>
					<Tag color="blue">共 {templates.length} 个模板</Tag>
					<Button loading={loading} onClick={() => void loadTemplates()}>
						刷新
					</Button>
				</Space>
			}
		>
			<div className="space-y-4">
				<div className="flex flex-wrap items-center justify-between gap-3">
					<Space wrap size={6}>
						{categories.map((cat) => (
							<Button
								key={cat}
								size="small"
								type={category === cat ? "primary" : "default"}
								onClick={() => setCategory(cat)}
							>
								{cat === "ALL" ? "全部分类" : cat}
							</Button>
						))}
					</Space>
					<Input.Search
						allowClear
						placeholder="搜索模板名称、描述或标签"
						value={keyword}
						onChange={(e) => setKeyword(e.target.value)}
						style={{ width: 260 }}
					/>
				</div>

				{error ? (
					<div className="rounded-lg border border-red-200 bg-red-50 px-4 py-3 text-sm text-red-700">
						{error}
					</div>
				) : (
					<Spin spinning={loading}>
						{filteredTemplates.length === 0 ? (
							<Empty description="暂无匹配的大屏模板，可在大屏列表中将已设计大屏「保存为模板」" />
						) : (
							<div
								className="grid gap-4"
								style={{ gridTemplateColumns: "repeat(auto-fill, minmax(280px, 1fr))" }}
							>
								{filteredTemplates.map((tpl) => {
									const pageCount = Array.isArray((tpl as { pages?: unknown[] }).pages)
										? ((tpl as { pages?: unknown[] }).pages?.length ?? 0)
										: 0;
									const hasCarousel = Boolean((tpl as { carouselConfig?: { enabled?: boolean } }).carouselConfig?.enabled);
									return (
										<div
											key={String(tpl.id)}
											className="flex flex-col justify-between rounded-xl border border-border-default bg-surface-card p-4 shadow-xs"
										>
											<div className="space-y-2">
												<div className="flex items-start justify-between gap-2">
													<div className="text-base font-semibold text-text-primary">
														{tpl.name || `模板 ${tpl.id}`}
													</div>
													<Space size={4} wrap>
														{tpl.category ? <Tag color="blue">{tpl.category}</Tag> : null}
														{pageCount > 1 ? <Tag color="purple">{pageCount} 页</Tag> : null}
														{hasCarousel ? <Tag color="cyan">轮播</Tag> : null}
													</Space>
												</div>
												<div className="min-h-[40px] text-xs leading-relaxed text-text-secondary">
													{tpl.description || "支持一键复制并按业务需求自由调整组件、数据源与配色样式。"}
												</div>
												<div className="flex flex-wrap gap-1">
													{(tpl.tags || []).slice(0, 5).map((tag) => (
														<Tag key={tag} style={{ margin: 0, fontSize: 11 }}>
															{tag}
														</Tag>
													))}
												</div>
											</div>
											<div className="mt-4 flex items-center justify-between border-t border-border-default/60 pt-3">
												<span className="text-xs text-text-secondary">
													{tpl.width || 1920} × {tpl.height || 1080}
												</span>
												<Button
													type="primary"
													size="small"
													onClick={() => {
														if (onUseTemplate) {
															onUseTemplate(tpl);
														} else {
															message.info("请点击新建大屏并选择此模板");
														}
													}}
												>
													一键复制创建
												</Button>
											</div>
										</div>
									);
								})}
							</div>
						)}
					</Spin>
				)}
			</div>
		</Card>
	);
}
