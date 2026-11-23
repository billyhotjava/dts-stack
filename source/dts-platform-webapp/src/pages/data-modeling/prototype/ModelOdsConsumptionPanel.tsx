import { useEffect, useRef, useState } from "react";
import { useNavigate } from "react-router";
import { getModelOdsConsumption, type ModelOdsConsumer } from "@/api/modelOdsConsumptionApi";
import { CompactTable } from "@/components/table";
import type { ModelSpecView } from "@/features/modeling/contracts/modelSpecV2Contract";
import { Button } from "./PrototypePrimitives";
import { ModelOdsDraftEntry } from "./ModelOdsDraftEntry";
import { normalizeModelingRequestFailure } from "./services/planningProjectionService";

export function ModelOdsConsumptionPanel({ model }: { model: ModelSpecView }) {
	const [rows, setRows] = useState<ModelOdsConsumer[]>([]);
	const [inspected, setInspected] = useState(0);
	const [next, setNext] = useState<string | null>(null);
	const [loaded, setLoaded] = useState(false);
	const [observedAt, setObservedAt] = useState("");
	const [busy, setBusy] = useState(false);
	const [failure, setFailure] = useState("");
	const epoch = useRef(0);
	const navigate = useNavigate();
	useEffect(() => {
		epoch.current++;
		setRows([]);
		setInspected(0);
		setNext(null);
		setLoaded(false);
		setFailure("");
		setBusy(false);
		return () => {
			epoch.current++;
		};
	}, [model.id, model.revision, model.checksum]);
	if (model.modelType !== "SOURCE" || model.layer !== "ODS") return null;
	const read = async (after?: string) => {
		const request = ++epoch.current;
		setBusy(true);
		setFailure("");
		try {
			const result = await getModelOdsConsumption(model.id, {
				revision: model.revision,
				checksum: model.checksum,
				afterModelId: after,
			});
			if (request !== epoch.current) return;
			setRows((old) => [
				...new Map([...(after ? old : []), ...result.content].map((row) => [row.modelSpecId, row])).values(),
			]);
			setInspected((old) => (after ? old : 0) + result.inspectedVisibleModels);
			setNext(result.nextAfterModelId);
			setObservedAt(result.observedAt);
			setLoaded(true);
		} catch (error) {
			if (request === epoch.current)
				setFailure(normalizeModelingRequestFailure(error, "ODS消费关系读取失败。").message);
		} finally {
			if (request === epoch.current) setBusy(false);
		}
	};
	return (
		<section aria-label="ODS消费关系">
			<h4>ODS 来源 V{model.revision} 的模型使用情况</h4>
			<ModelOdsDraftEntry model={model} structure={null} environment="" />
			<Button disabled={busy} onClick={() => void read()}>
				{busy ? "正在读取…" : "读取可见消费关系"}
			</Button>
			{failure ? <p role="alert">{failure}</p> : null}
			{loaded ? (
				<>
					<p>最近读取时间：{new Date(observedAt).toLocaleString("zh-CN")}</p>
					<p>
						已检查 {inspected} 个当前可见模型，发现 {rows.length} 个使用该来源修订的模型。
						{next ? "仍有未检查范围。" : "已到当前可见范围末尾。"}
					</p>
					<p>设计引用与加工引用分别统计；引用记录不代表已部署或已运行。</p>
					<CompactTable
						rowKey="modelSpecId"
						dataSource={rows}
						pagination={{ defaultPageSize: 10 }}
						columns={[
							{ title: "模型", dataIndex: "name" },
							{ title: "设计修订", dataIndex: "revision", render: (value: number) => `V${value}` },
							{
								title: "逻辑设计引用",
								dataIndex: "logicalReference",
								render: (value: boolean) => (value ? "已声明" : "未声明"),
							},
							{
								title: "当前加工引用",
								dataIndex: "implementationReference",
								render: (value: boolean) => (value ? "已固定来源" : "未发现"),
							},
							{
								title: "操作",
								render: (_: unknown, row: ModelOdsConsumer) => (
									<Button
										onClick={() =>
											navigate(
												`/data-modeling/dimensions/workbench?${new URLSearchParams({ modelSpecId: row.modelSpecId, revision: String(row.revision) })}`,
											)
										}
									>
										查看模型
									</Button>
								),
							},
						]}
					/>
					{next ? (
						<Button disabled={busy || inspected >= 5000} onClick={() => void read(next)}>
							继续检查可见范围
						</Button>
					) : null}
					{next && inspected >= 5000 ? (
						<p>本次已检查5000个模型；当前数量仅代表已加载范围，请按规划缩小查询范围。</p>
					) : null}
				</>
			) : null}
		</section>
	);
}
