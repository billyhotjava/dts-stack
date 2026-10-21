import { Alert, Descriptions } from "antd";
import { statusLabel } from "@/utils/customerDisplayLabels";
import { governanceGapLabel } from "./assets/assetEnumLabels";
import type { AssetContractError } from "./assetContractError";
import { DatasetFieldsTab, MetadataJsonBlock } from "./DatasetDetailSupportTabs";

/** 字段契约页签：读取失败时给出明确原因，而不是停留在“读取中”（S10DC-169）。 */
export function DatasetSchemaContractTab({
	dataset,
	assetContract,
	schemaContract,
	contractLoading,
	contractError,
	datasetId,
	columns,
}: {
	dataset: Record<string, any>;
	assetContract?: Record<string, any> | null;
	schemaContract?: Record<string, any> | null;
	contractLoading?: boolean;
	contractError?: AssetContractError | null;
	datasetId: string;
	columns?: any[];
}) {
	const missingFields = Array.isArray(assetContract?.missingGovernanceFields)
		? assetContract?.missingGovernanceFields
		: [];
	const schemaSource = schemaContract?.schemaSource || dataset.metadataSource || "-";
	const columnCount =
		schemaContract?.columnCount ?? dataset.columnCount ?? (Array.isArray(columns) ? columns.length : undefined);
	const schemaNotGenerated = !contractLoading && !contractError && Boolean(schemaContract) && columnCount === 0;
	const contractState = contractLoading
		? "读取中"
		: contractError
			? contractError.kind === "PENDING_CLASSIFICATION"
				? "待定级后开放"
				: "不可读取"
			: assetContract?.consumable === false
				? "不可引用"
				: assetContract
					? "可引用"
					: "尚未生成";
	return (
		<div className="space-y-4 py-2">
			{contractError ? (
				<Alert
					type={contractError.kind === "FAILED" ? "error" : "warning"}
					showIcon
					message={contractError.kind === "PENDING_CLASSIFICATION" ? "字段契约待定级后开放" : "资产合同不可读取"}
					description={contractError.message}
				/>
			) : (
				<Alert
					type={missingFields.length || schemaNotGenerated ? "warning" : "info"}
					showIcon
					message={
						schemaNotGenerated
							? "字段契约尚未生成"
							: missingFields.length
								? "字段契约暂不可作为生产引用"
								: "字段契约是指标、DWS/ADS 和 BI 消费的读取边界"
					}
					description={
						contractLoading
							? "正在读取资产合同和字段合同..."
							: schemaNotGenerated
								? "尚未采集到该资产的字段结构，请在“数据源结构采集”中对其数据源执行“立即采集”后刷新本页。"
								: missingFields.length
									? `请完善治理信息：${missingFields.map(governanceGapLabel).join("；")}。发布指标或数据产品前需要先补齐。`
									: "下游应通过资产合同中的授权资产标识和字段清单引用该资产，避免直接依赖临时元数据 ID。"
					}
				/>
			)}
			<Descriptions bordered size="small" column={2}>
				<Descriptions.Item label="合同状态">{contractState}</Descriptions.Item>
				<Descriptions.Item label="字段来源">{schemaSource}</Descriptions.Item>
				<Descriptions.Item label="字段数量">{contractError ? "-" : (columnCount ?? "未同步")}</Descriptions.Item>
				<Descriptions.Item label="资产键">
					{assetContract?.assetKey || dataset.__fqn || dataset.id || "-"}
				</Descriptions.Item>
				<Descriptions.Item label="授权资产">
					{assetContract?.grantAssetType && assetContract?.grantAssetId
						? `${assetContract.grantAssetType}:${assetContract.grantAssetId}`
						: "-"}
				</Descriptions.Item>
				<Descriptions.Item label="物理对象">
					{dataset.hiveDatabase && dataset.hiveTable
						? `${dataset.hiveDatabase}.${dataset.hiveTable}`
						: dataset.__fqn || "-"}
				</Descriptions.Item>
			</Descriptions>
			<DatasetFieldsTab datasetId={datasetId} columns={columns} />
			<DatasetTechnicalTab dataset={dataset} assetContract={assetContract} schemaContract={schemaContract} />
		</div>
	);
}

function DatasetTechnicalTab({
	dataset,
	assetContract,
	schemaContract,
}: {
	dataset: Record<string, any>;
	assetContract?: Record<string, any> | null;
	schemaContract?: Record<string, any> | null;
}) {
	const metadataRows = [
		{ key: "assetKey", label: "资产键", value: assetContract?.assetKey },
		{
			key: "grantAsset",
			label: "授权资产",
			value:
				assetContract?.grantAssetType && assetContract?.grantAssetId
					? `${assetContract.grantAssetType}:${assetContract.grantAssetId}`
					: undefined,
		},
		{ key: "sourceRef", label: "来源引用", value: assetContract?.sourceRef },
		{ key: "service", label: "Service", value: dataset.service },
		{ key: "database", label: "Database", value: dataset.hiveDatabase },
		{ key: "schema", label: "Schema", value: dataset.schema },
		{ key: "table", label: "Table", value: dataset.hiveTable },
		{ key: "columnCount", label: "字段数", value: schemaContract?.columnCount ?? dataset.columnCount },
		{ key: "schemaSource", label: "字段来源", value: schemaContract?.schemaSource },
		{ key: "syncStatus", label: "同步状态", value: dataset.syncStatus ? statusLabel(dataset.syncStatus) : undefined },
		{ key: "syncMessage", label: "同步说明", value: dataset.syncMessage },
	].filter((item) => item.value !== undefined && item.value !== null && item.value !== "");

	return (
		<div className="space-y-4 py-2">
			{metadataRows.length ? (
				<Descriptions bordered size="small" column={2}>
					{metadataRows.map((item) => (
						<Descriptions.Item key={item.key} label={item.label}>
							{String(item.value)}
						</Descriptions.Item>
					))}
				</Descriptions>
			) : (
				<Alert type="info" showIcon message="暂无技术同步摘要" />
			)}
			<MetadataJsonBlock title="Profile JSON" value={dataset.__profileJson} />
			<MetadataJsonBlock title="Raw Metadata JSON" value={dataset.__rawJson} />
		</div>
	);
}
