import { Alert, Button, Modal, Select, Typography } from "antd";
import { useEffect, useRef, useState } from "react";
import {
	type DefinitionTaskDeploymentRequest,
	type DefinitionTaskOption,
	deployDefinitionTask,
	listDefinitionTaskOptions,
	type ReadyDefinitionTaskInput,
	type ReadyDefinitionTaskOption,
} from "@/api/modelDefinitionJobDeploymentApi";
import type { WarehousePlanHeader } from "@/api/warehousePlanApi";
import { normalizeModelingRequestFailure } from "@/pages/data-modeling/prototype/services/planningProjectionService";

const ENVIRONMENTS = [
	{ value: "dev", label: "开发环境" },
	{ value: "test", label: "测试环境" },
	{ value: "prod", label: "生产环境" },
];
type Pending = {
	planId: string;
	planName: string;
	signature: string;
	request: DefinitionTaskDeploymentRequest;
	entries: ReadyDefinitionTaskInput[];
};

export function DefinitionJobDeploymentPicker({
	plans,
	onDeployed,
	refreshKey,
	active = true,
}: {
	plans: WarehousePlanHeader[];
	onDeployed: () => Promise<void>;
	refreshKey: unknown;
	active?: boolean;
}) {
	const [planId, setPlanId] = useState<string>();
	const [environment, setEnvironment] = useState("dev");
	const [items, setItems] = useState<DefinitionTaskOption[]>([]);
	const [selected, setSelected] = useState<string[]>([]);
	const [cursor, setCursor] = useState<string | null>(null);
	const [hasMore, setHasMore] = useState(false);
	const [loaded, setLoaded] = useState(false);
	const [loading, setLoading] = useState(false);
	const [moreBusy, setMoreBusy] = useState(false);
	const [busy, setBusy] = useState(false);
	const [failure, setFailure] = useState("");
	const [notice, setNotice] = useState("");
	const [pending, setPending] = useState<Pending | null>(null);
	const [confirming, setConfirming] = useState(false);
	const sequence = useRef(0);
	const plan = plans.find((value) => value.id === planId);
	const planAvailable = !!plan;

	// biome-ignore lint/correctness/useExhaustiveDependencies: refreshKey explicitly reloads published metadata.
	useEffect(() => {
		const current = ++sequence.current;
		setItems([]);
		setSelected([]);
		setCursor(null);
		setHasMore(false);
		setFailure("");
		setLoaded(false);
		setMoreBusy(false);
		if (!active || !planId || !planAvailable) {
			setLoading(false);
			return;
		}
		setLoading(true);
		void listDefinitionTaskOptions(planId, environment)
			.then((page) => {
				if (current !== sequence.current) return;
				setItems(page.items);
				setCursor(page.nextCursor);
				setHasMore(page.hasMore);
			})
			.catch((error) => {
				if (current === sequence.current)
					setFailure(normalizeModelingRequestFailure(error, "定义版本读取失败，请刷新后重试。").message);
			})
			.finally(() => {
				if (current === sequence.current) {
					setLoading(false);
					setLoaded(true);
				}
			});
		return () => {
			sequence.current++;
		};
	}, [planId, environment, planAvailable, refreshKey, active]);

	const more = async () => {
		if (!planId || !cursor || loading || moreBusy) return;
		const current = sequence.current;
		setMoreBusy(true);
		setFailure("");
		try {
			const page = await listDefinitionTaskOptions(planId, environment, cursor);
			if (current !== sequence.current) return;
			setItems((previous) => previous.concat(page.items));
			setCursor(page.nextCursor);
			setHasMore(page.hasMore);
		} catch (error) {
			if (current === sequence.current)
				setFailure(normalizeModelingRequestFailure(error, "更多定义版本读取失败。").message);
		} finally {
			if (current === sequence.current) setMoreBusy(false);
		}
	};
	const ready = items.filter(
		(item): item is ReadyDefinitionTaskOption => item.canDeploy && selected.includes(item.input.publicationId),
	);
	const confirm = () => {
		if (!plan || !ready.length) return;
		const selections = ready
			.map(({ input }) => ({
				publicationId: input.publicationId,
				implementationRevision: input.implementationRevision,
				implementationChecksum: input.implementationChecksum,
			}))
			.sort((left, right) => left.publicationId.localeCompare(right.publicationId));
		const signature = JSON.stringify({ planId: plan.id, environment, selections });
		if (!pending || pending.signature !== signature) {
			setPending({
				planId: plan.id,
				planName: plan.name,
				signature,
				request: { deploymentId: crypto.randomUUID(), environment, selections },
				entries: ready.map(({ input }) => input),
			});
		}
		setConfirming(true);
	};
	const deploy = async () => {
		if (!pending) return;
		const submitted = pending;
		setBusy(true);
		setFailure("");
		setNotice("");
		let revision: number;
		try {
			const result = await deployDefinitionTask(submitted.planId, submitted.request);
			revision = result.jobRevision;
		} catch (error) {
			setFailure(
				normalizeModelingRequestFailure(error, "部署结果尚未确认，可使用同一请求重试，或刷新查看任务。").message,
			);
			return;
		} finally {
			setBusy(false);
		}
		setConfirming(false);
		setPending(null);
		setSelected([]);
		setNotice(`「${submitted.planName}」任务版本 r${revision} 已提交部署，完成后需单独启用。`);
		try {
			await onDeployed();
		} catch (error) {
			setFailure(normalizeModelingRequestFailure(error, "任务已提交部署，列表刷新失败，请手动刷新。").message);
		}
	};

	return (
		<section aria-label="从定义版本部署加工任务" style={{ marginTop: 12 }}>
			<Typography.Text strong>从模型定义部署加工任务</Typography.Text>
			<div style={{ display: "flex", flexWrap: "wrap", gap: 8, marginTop: 8 }}>
				<Select
					aria-label="选择任务所属规划"
					value={plan ? planId : undefined}
					disabled={busy}
					onChange={setPlanId}
					placeholder="选择建模规划"
					style={{ width: 300, maxWidth: "100%" }}
					options={plans.map((value) => ({ value: value.id, label: value.name }))}
				/>
				<Select
					aria-label="选择任务执行环境"
					value={environment}
					disabled={busy}
					onChange={setEnvironment}
					options={ENVIRONMENTS}
					style={{ width: 140 }}
				/>
				<Button disabled={!ready.length || busy || loading} onClick={confirm}>
					部署所选模型
				</Button>
				<Button disabled={busy || loading} onClick={() => void onDeployed()}>
					刷新
				</Button>
			</div>
			{plan ? (
				<div style={{ marginTop: 12 }}>
					<Select
						mode="multiple"
						aria-label="选择模型定义与加工版本"
						value={selected}
						loading={loading}
						disabled={busy || loading}
						style={{ width: "100%" }}
						maxTagCount="responsive"
						placeholder="选择已发布定义及其已编译的加工版本"
						onChange={(values: string[]) => {
							if (values.length > 100) {
								setFailure("每个任务最多选择100个模型。");
								return;
							}
							setSelected(values);
						}}
						options={items.map((item) => ({
							value: item.input.publicationId,
							disabled: !item.canDeploy,
							label:
								item.input.modelName +
								" · 模型 r" +
								item.input.modelRevision +
								(typeof item.input.implementationRevision !== "number" ? "" : ` · 加工 r${item.input.implementationRevision}`) +
								(item.canDeploy ? "" : ` · ${item.blocker}`),
						}))}
					/>
					{hasMore ? (
						<Button disabled={busy || loading || moreBusy} loading={moreBusy} onClick={() => void more()}>
							加载更多模型
						</Button>
					) : null}
					{loaded && !items.length && !failure ? <p>当前页没有可读取的已发布定义。</p> : null}
					<p>所选定义和加工版本将固定在任务中。部署、启用和运行分别操作。</p>
				</div>
			) : null}
			{notice ? <Alert type="success" showIcon message={notice} /> : null}
			{failure ? <Alert type="error" showIcon message={failure} /> : null}
			{pending && !confirming ? (
				<Button disabled={busy} onClick={() => setConfirming(true)}>
					继续确认部署范围
				</Button>
			) : null}
			<Modal
				open={confirming && !!pending}
				title="确认加工任务版本"
				okText="确认部署"
				cancelText="关闭"
				confirmLoading={busy}
				onOk={() => void deploy()}
				onCancel={() => !busy && setConfirming(false)}
			>
				<p>
					{pending?.planName} · {ENVIRONMENTS.find((item) => item.value === pending?.request.environment)?.label}
				</p>
				<ul>
					{pending?.entries.map((input) => (
						<li key={input.publicationId}>
							{input.modelName} · 模型 r{input.modelRevision} · 加工 r{input.implementationRevision}
						</li>
					))}
				</ul>
				<p>部署保存独立任务版本，完成后默认暂停。已有任务继续使用原来固定的版本。</p>
				{failure ? <Alert type="error" showIcon message={failure} /> : null}
			</Modal>
		</section>
	);
}
