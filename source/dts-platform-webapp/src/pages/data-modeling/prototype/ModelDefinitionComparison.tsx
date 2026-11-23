import { useEffect, useRef, useState } from "react";
import {
	type DefinitionValue,
	getModelRevisionComparison,
	type ModelDefinitionChange,
	type ModelRevisionComparison,
} from "@/api/modelRevisionComparisonApi";
import { type CompactColumns, CompactTable } from "@/components/table";
import { Button, RequestState } from "./PrototypePrimitives";
import { normalizeModelingRequestFailure } from "./services/planningProjectionService";

const PROPERTY_LABELS: Record<string, string> = {
	name: "编码/名称",
	description: "说明",
	dataType: "数据类型",
	nullable: "允许为空",
	role: "字段角色",
	securityLevel: "密级",
	displayName: "显示名称",
	revision: "固定修订",
	sourceFieldRef: "来源字段",
	standardElementId: "数据元",
	standardElementVersion: "数据元版本",
	referenceCode: "参考代码",
	referenceCodeVersion: "参考代码版本",
	measurementUnitId: "计量单位",
	measurementUnitVersion: "计量单位版本",
	fieldsOrder: "字段顺序",
	layer: "数仓分层",
	warehouseLayerCode: "分层编码",
	materialization: "存储方式",
	domainId: "数据域",
	planId: "数仓规划",
	modelType: "模型类型",
	grain: "粒度",
	keys: "粒度键",
	sourceRefs: "来源引用",
	dependsOn: "上游模型",
	dimensionRefs: "维度引用",
	metricRefs: "指标引用",
	standardBindings: "标准绑定",
	implementationMode: "加工方式",
	implementationPolicy: "加工策略",
	timeSemantics: "时间语义",
	dimensionProfile: "维度配置",
	generationStrategy: "生成策略",
};
function changeLocation(path: string) {
	const parts = path
		.split("/")
		.slice(1)
		.map((part) => part.replace(/~1/g, "/").replace(/~0/g, "~"));
	if (parts[0] === "fields")
		return `字段 ${parts[1]}${
			parts.length > 2
				? ` · ${parts
						.slice(2)
						.map((part) => PROPERTY_LABELS[part] || part)
						.join(" / ")}`
				: ""
		}`;
	return parts.map((part) => PROPERTY_LABELS[part] || part).join(" / ");
}
function DefinitionValueView({ value, missing }: { value: DefinitionValue; missing: boolean }) {
	if (missing) return <>不存在</>;
	if (value === null) return <>未填写</>;
	if (typeof value === "object" || (typeof value === "string" && value.length > 120)) {
		return (
			<details>
				<summary>查看完整定义</summary>
				<pre style={{ whiteSpace: "pre-wrap", overflowWrap: "anywhere" }}>{JSON.stringify(value, null, 2)}</pre>
			</details>
		);
	}
	return <>{typeof value === "boolean" ? (value ? "是" : "否") : String(value)}</>;
}

/** Compares authorized design snapshots; deployment decisions remain owned by the deployment plan. */
export function ModelDefinitionComparison({
	modelId,
	initialFromRevision,
	initialToRevision,
}: {
	modelId: string;
	initialFromRevision: number;
	initialToRevision: number;
}) {
	const [from, setFrom] = useState(String(initialFromRevision));
	const [to, setTo] = useState(String(initialToRevision));
	const [comparison, setComparison] = useState<ModelRevisionComparison | null>(null);
	const [failure, setFailure] = useState<ReturnType<typeof normalizeModelingRequestFailure> | null>(null);
	const [busy, setBusy] = useState(false);
	const epoch = useRef(0);
	const lastOffset = useRef(0);
	const valid = [from, to].every(
		(value) => Number.isInteger(Number(value)) && Number(value) > 0 && Number(value) <= 2147483647,
	);
	useEffect(() => {
		setComparison((current) => (current?.modelSpecId === modelId ? current : null));
		setFailure(null);
		setBusy(false);
		return () => {
			epoch.current++;
		};
	}, [modelId]);
	const choose = (side: "from" | "to", value: string) => {
		epoch.current++;
		if (side === "from") setFrom(value);
		else setTo(value);
		setComparison(null);
		setFailure(null);
		setBusy(false);
	};
	const load = async (offset = 0) => {
		if (!valid) return;
		const request = ++epoch.current;
		lastOffset.current = offset;
		setBusy(true);
		setFailure(null);
		try {
			const result = await getModelRevisionComparison(modelId, Number(from), Number(to), offset);
			if (request === epoch.current) setComparison(result);
		} catch (error) {
			if (request !== epoch.current) return;
			const normalized = normalizeModelingRequestFailure(error, "设计差异读取失败，请重试。");
			const status = (error as { response?: { status?: number } })?.response?.status;
			if (normalized.kind === "permission" || status === 404) setComparison(null);
			setFailure(
				status === 404 ? { ...normalized, message: "指定设计修订不存在或不可访问，请核对修订号。" } : normalized,
			);
		} finally {
			if (request === epoch.current) setBusy(false);
		}
	};
	const nextOffset = comparison?.differences.nextOffset;
	const columns: CompactColumns<ModelDefinitionChange> = [
		{ title: "变更位置", key: "location", render: (_, change) => changeLocation(change.path) },
		{
			title: "变更",
			key: "kind",
			render: (_, change) => ({ ADDED: "新增", REMOVED: "移除", MODIFIED: "修改" })[change.kind],
		},
		{
			title: "原设计",
			key: "before",
			render: (_, change) => <DefinitionValueView value={change.beforeValue} missing={change.kind === "ADDED"} />,
		},
		{
			title: "新设计",
			key: "after",
			render: (_, change) => <DefinitionValueView value={change.afterValue} missing={change.kind === "REMOVED"} />,
		},
		{
			title: "需关注",
			key: "attention",
			render: (_, change) =>
				change.attention.length ? change.attention.map((item) => item.message).join("；") : "说明类变更",
		},
	];
	return (
		<section aria-label="设计修订比较">
			<h3>比较设计修订</h3>
			<div style={{ display: "flex", flexWrap: "wrap", gap: 12, alignItems: "flex-end" }}>
				<label>
					基准修订
					<input
						aria-label="基准修订"
						type="number"
						min={1}
						max={2147483647}
						step={1}
						value={from}
						disabled={busy}
						onChange={(event) => choose("from", event.target.value)}
						style={{ display: "block", width: 100 }}
					/>
				</label>
				<label>
					对比修订
					<input
						aria-label="对比修订"
						type="number"
						min={1}
						max={2147483647}
						step={1}
						value={to}
						disabled={busy}
						onChange={(event) => choose("to", event.target.value)}
						style={{ display: "block", width: 100 }}
					/>
				</label>
				<Button disabled={!valid || busy} onClick={() => void load()}>
					比较设计
				</Button>
			</div>
			{!valid ? <p>请输入大于0的整数修订号。</p> : null}
			<p>比较范围：设计定义。加工配置和实际表结构由各自的版本与部署计划核对。</p>
			{busy ? <RequestState kind="loading" title="正在读取设计差异" /> : null}
			{failure ? (
				<RequestState
					kind={failure.kind === "permission" ? "permission" : "error"}
					title="设计差异读取失败"
					description={failure.message}
					onRetry={failure.kind === "request" ? () => void load(lastOffset.current) : undefined}
				/>
			) : null}
			{comparison ? (
				<div>
					<p>
						V{comparison.fromVersion.revision} → V{comparison.toVersion.revision}：共{" "}
						{comparison.differences.totalChanges} 项设计差异，{comparison.differences.totalAttentionChanges} 项需关注。
					</p>
					{comparison.differences.structureReviewRequired ? <p>结构相关变化需先核对部署计划。</p> : null}
					{comparison.differences.totalChanges === 0 ? (
						<RequestState kind="empty" title="两个设计修订的定义内容一致" />
					) : (
						<CompactTable<ModelDefinitionChange>
							columns={columns}
							dataSource={comparison.differences.content}
							rowKey="path"
							pagination={false}
						/>
					)}
					<div>
						{comparison.differences.offset > 0 ? (
							<Button disabled={busy} onClick={() => void load(0)}>
								返回首批差异
							</Button>
						) : null}
						{nextOffset != null ? (
							<Button disabled={busy} onClick={() => void load(nextOffset)}>
								下一批差异
							</Button>
						) : null}
					</div>
				</div>
			) : null}
		</section>
	);
}
