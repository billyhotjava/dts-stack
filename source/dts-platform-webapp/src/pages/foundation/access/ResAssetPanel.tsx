import { Alert, Button, Collapse, Select, Space, Spin, Tabs, Typography } from "antd";
import { useEffect, useState } from "react";
import api from "@/api/apiClient";
import type { WarehousePlanSourceBindingView } from "@/api/warehousePlanApi";
import { useQualityMaintainerAccess } from "@/features/data-quality/useQualityAccess";
import { ResAnalysisPanel } from "./ResAnalysisPanel";
import { ResQualityPanelContent } from "./ResQualityPanel";
import { resCases } from "./resCases";
import { type ResCatalogItem, resCatalog } from "./resCatalog";
import { qualityError } from "./resQuality";

type AssetKey = { assetId: string } | { tableId: string } | { sourceId: string; table: string };
type ResTarget = { sourceId: string; table: string };

async function resAssetTarget(key: AssetKey): Promise<ResTarget | null> {
	if ("sourceId" in key) {
		const projects = await resCases.projects(key.sourceId);
		return projects.some((p) => p.table === key.table) ? key : null;
	}
	const data = await api.get<Partial<ResTarget>>({ url: "/ingestion/wind/asset-target", params: key });
	return data?.sourceId && data.table ? { sourceId: data.sourceId, table: data.table } : null;
}

export function ResModelSources({
	sources,
	bindings,
}: {
	sources: WarehousePlanSourceBindingView[];
	bindings: { sourceBindingId: string | null }[];
}) {
	const ids = new Set(bindings.map((b) => b.sourceBindingId));
	return (
		<>
			{sources.map((source) => {
				if (
					!ids.has(source.bindingId) ||
					source.confirmationStatus !== "CONFIRMED" ||
					source.resolutionStatus !== "AVAILABLE" ||
					source.freshness !== "CURRENT"
				)
					return null;
				const locator = source.locator;
				if (source.sourceType === "CATALOG_TABLE" && locator?.assetId)
					return <ResAssetPanel key={source.bindingId} tableId={locator.assetId} />;
				if (
					source.sourceType === "CONNECTION_TABLE" &&
					locator?.connectionId &&
					locator.namespace &&
					locator.objectName
				)
					return (
						<ResAssetPanel
							key={source.bindingId}
							sourceId={locator.connectionId}
							table={`${locator.namespace}.${locator.objectName}`}
						/>
					);
				return null;
			})}
		</>
	);
}

export function ResAssetPanel(props: AssetKey) {
	const authorized = useQualityMaintainerAccess();
	if (!authorized) return null;
	return <ResAssetPanelContent key={JSON.stringify(props)} identity={props} />;
}

function ResAssetPanelContent({ identity }: { identity: AssetKey }) {
	const [asset] = useState(identity);
	const [target, setTarget] = useState<ResTarget>();
	const [failed, setFailed] = useState(false);
	const [refresh, setRefresh] = useState(0);
	// biome-ignore lint/correctness/useExhaustiveDependencies: 重试重新核对资产对应的数据源和项目绑定关系。
	useEffect(() => {
		let active = true;
		setFailed(false);
		resAssetTarget(asset).then(
			(result) => {
				if (active && result) setTarget(result);
			},
			(reason) => {
				if (active && ![403, 404].includes(reason?.response?.status)) setFailed(true);
			},
		);
		return () => {
			active = false;
		};
	}, [asset, refresh]);
	if (failed)
		return (
			<Alert
				type="warning"
				message="暂时无法核对项目来源"
				action={<Button onClick={() => setRefresh((value) => value + 1)}>重试</Button>}
			/>
		);
	if (!target) return null;
	return (
		<Collapse
			size="small"
			destroyInactivePanel
			items={[
				{
					key: "res",
					label: `RES 有效算例 · ${target.table}`,
					children: <ResProjectDetails {...target} />,
				},
			]}
		/>
	);
}

function ResProjectDetails({ sourceId, table }: ResTarget) {
	const [cases, setCases] = useState<ResCatalogItem[]>();
	const [selected, setSelected] = useState<string>();
	const [failure, setFailure] = useState("");
	const [refresh, setRefresh] = useState(0);
	// biome-ignore lint/correctness/useExhaustiveDependencies: 重新读取当前有效版本，避免继续显示已替换版本的统计。
	useEffect(() => {
		let active = true;
		setCases(undefined);
		setFailure("");
		resCatalog.list(sourceId, table).then(
			(rows) => {
				if (active) setCases(rows);
			},
			(reason) => {
				if (active) setFailure(qualityError(reason, "有效算例清单暂不可用。"));
			},
		);
		return () => {
			active = false;
		};
	}, [sourceId, table, refresh]);
	const current = cases?.find((item) => item.revisionId === selected) ?? cases?.[0];
	return (
		<Space direction="vertical" style={{ width: "100%" }}>
			<Space wrap>
				{current && (
					<Select
						aria-label="有效算例"
						style={{ width: 260, maxWidth: "100%" }}
						showSearch
						optionFilterProp="label"
						value={current.revisionId}
						onChange={setSelected}
						options={cases?.map((item) => ({ value: item.revisionId, label: `${item.caseKey} · V${item.version}` }))}
					/>
				)}
				<Button size="small" onClick={() => setRefresh((value) => value + 1)}>
					刷新有效版本
				</Button>
			</Space>
			{failure ? (
				<Alert type="warning" message={failure} />
			) : !cases ? (
				<Spin />
			) : !current ? (
				<Typography.Text type="secondary">暂无已发布的算例。</Typography.Text>
			) : (
				<Tabs
					key={current.revisionId}
					destroyInactiveTabPane
					items={[
						{
							key: "quality",
							label: "质量报告与来源",
							children: <ResQualityPanelContent taskId={current.taskId} revisionId={current.revisionId} />,
						},
						{
							key: "analysis",
							label: "明细、统计与导出",
							children: (
								<ResAnalysisPanel
									task={{
										sourceConfig: {
											_fileLanding: { targetDataSourceId: sourceId, targetTable: table },
											_resCase: { caseId: current.caseId },
										},
									}}
								/>
							),
						},
					]}
				/>
			)}
		</Space>
	);
}
