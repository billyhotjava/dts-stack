import { useId, useMemo } from "react";
import { detectInteractionCycles } from "../interactionGraph";
import { buildScreenLinkages, type LinkageLocation } from "../screenLinkages";
import type { ScreenConfig } from "../types";

interface LinkageGraphPanelProps {
	config: ScreenConfig;
	selectedIds: string[];
	onClose: () => void;
	onLocate?: (location: LinkageLocation) => void;
}

export function LinkageGraphPanel({ config, selectedIds, onClose, onLocate }: LinkageGraphPanelProps) {
	const markerId = useId();
	const links = useMemo(() => buildScreenLinkages(config), [config]);
	const hasCycles = useMemo(() => config.pages?.length
		? config.pages.some(page => detectInteractionCycles({ ...config, components: page.components }).length > 0)
		: detectInteractionCycles(config).length > 0, [config]);
	const { nodes, height } = useMemo(() => {
		const emitters = new Set(links.filter(link => link.from.kind === "component").map(link => link.from.id));
		const unique = new Map(links.flatMap(link => [[link.from.id, link.from], [link.to.id, link.to]] as const));
		const rows = [0, 0, 0];
		const nodes = new Map(Array.from(unique, ([id, node]) => {
			const column = node.kind === "variable" ? 1 : emitters.has(id) ? 0 : 2;
			return [id, { ...node, x: 14 + column * 207, y: 26 + rows[column]++ * 45 }] as const;
		}));
		return { nodes, height: Math.max(130, Math.max(...rows) * 45 + 30) };
	}, [links]);

	function locate(location: LinkageLocation) {
		onLocate?.(location);
		onClose();
	}

	return (
		<aside aria-label="联动关系图" className="fixed inset-y-0 right-0 z-[1200] flex w-[660px] max-w-full flex-col border-l border-border-default bg-surface-card shadow-2xl">
			<header className="flex items-center justify-between border-b border-border-default p-4">
				<h3 className="m-0 text-sm font-semibold text-text-primary">联动关系图</h3>
				{hasCycles && <span className="text-xs text-error">检测到循环依赖</span>}
				<button type="button" className="property-btn-small" onClick={onClose}>关闭</button>
			</header>
			<div className="min-h-0 flex-1 overflow-auto p-4">
				{links.length === 0 ? <p className="text-sm text-text-secondary">暂无联动关系</p> : (
					<>
						<div className="overflow-x-auto">
							<svg role="img" aria-label="组件、变量与动作的连接关系" width={627} height={height} className="block text-text-secondary">
								<defs>
									<marker id={markerId} markerWidth="8" markerHeight="6" refX="7" refY="3" orient="auto">
										<path d="M0 0L8 3L0 6Z" fill="currentColor" />
									</marker>
								</defs>
								{links.map((link, index) => {
									const from = nodes.get(link.from.id)!;
									const to = nodes.get(link.to.id)!;
									const direction = Math.sign(to.x - from.x);
									const fromX = from.x + (direction > 0 ? 180 : 0);
									const toX = to.x + (direction < 0 ? 184 : -4);
									const fromY = from.y + 15;
									const toY = to.y + 15;
									return <path key={index} d={`M${fromX},${fromY} C${fromX + direction * 22},${fromY} ${toX - direction * 22},${toY} ${toX},${toY}`}
										fill="none" stroke="currentColor" strokeOpacity={0.65} markerEnd={`url(#${markerId})`}>
										<title>{link.label}</title>
									</path>;
								})}
								{Array.from(nodes.values(), node => (
									<g key={node.id} transform={`translate(${node.x},${node.y})`}>
										<rect width={180} height={30} rx={6} fill="var(--color-surface)" stroke={node.kind === "variable" ? "var(--color-brand)" : "var(--color-border)"} />
										<text x={8} y={19} fill="currentColor" fontSize={12} fontWeight={selectedIds.some(id => node.id.endsWith(`:${id}`)) ? 700 : 400}>
											{node.label.length > 13 ? `${node.label.slice(0, 13)}…` : node.label}
										</text>
										<title>{node.label}</title>
									</g>
								))}
							</svg>
						</div>
						<ul className="space-y-2 pl-0" aria-label="联动配置入口">
							{links.map((link, index) => (
								<li key={index} className="flex items-center justify-between gap-3 rounded-md border border-border-default p-2 text-xs">
									<span className="min-w-0 break-words text-text-primary">{link.from.label} → {link.to.label}<br /><span className="text-text-secondary">{link.label}</span></span>
									{onLocate && <button type="button" className="property-btn-small shrink-0" onClick={() => locate(link.location)}>定位配置</button>}
								</li>
							))}
						</ul>
					</>
				)}
			</div>
		</aside>
	);
}
