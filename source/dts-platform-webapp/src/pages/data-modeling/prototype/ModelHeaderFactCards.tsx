import { useEffect, useRef, useState } from "react";
import { getModelWorkbenchSummaries, type ModelWorkbenchSummary } from "@/api/modelDeliveryStatusApi";
import {
	getModelFactScopes,
	getModelModuleFacts,
	type ModelModuleFacts,
} from "@/api/modelModuleFactsApi";
import type { ModelSpecView } from "@/features/modeling/contracts/modelSpecV2Contract";
import { statusLabel } from "@/utils/customerDisplayLabels";

const ENVIRONMENT_LABELS: Record<string, string> = { dev: "开发环境", test: "测试环境", prod: "生产环境" };

const formatShortTime = (value?: string | null) =>
	value ? new Date(value).toLocaleString("zh-CN", { hour12: false }) : "";

export function ModelHeaderFactCards({
	model,
	dirty,
	uncommittedDraft,
	refreshKey = 0,
}: {
	model: ModelSpecView;
	dirty: boolean;
	uncommittedDraft?: boolean;
	refreshKey?: number;
}) {
	const [facts, setFacts] = useState<ModelModuleFacts | null>(null);
	const [summary, setSummary] = useState<ModelWorkbenchSummary | null>(null);
	const [loading, setLoading] = useState(true);
	const [factsFailed, setFactsFailed] = useState(false);
	const [summaryFailed, setSummaryFailed] = useState(false);
	const [emptyScope, setEmptyScope] = useState(false);
	const epoch = useRef(0);

	useEffect(() => {
		const request = ++epoch.current;
		setLoading(true);
		setFactsFailed(false);
		setSummaryFailed(false);
		setEmptyScope(false);
		setFacts(null);
		setSummary(null);

		const loadFacts = async () => {
			try {
				const scopes = await getModelFactScopes(model.id);
				if (request !== epoch.current) return;
				if (!Array.isArray(scopes)) {
					setFactsFailed(true);
					return;
				}
				if (scopes.length === 0) {
					setEmptyScope(true);
					return;
				}
				const result = await getModelModuleFacts(model.id, {
					...scopes[0],
					revision: model.revision,
					checksum: model.checksum,
					limit: 1,
				});
				if (request !== epoch.current) return;
				if (!result) {
					setFactsFailed(true);
					return;
				}
				setFacts(result);
			} catch {
				if (request === epoch.current) {
					setFactsFailed(true);
				}
			}
		};

		const loadSummary = async () => {
			try {
				const rows = await getModelWorkbenchSummaries([model.id]);
				if (request !== epoch.current) return;
				if (!Array.isArray(rows)) {
					setSummaryFailed(true);
					return;
				}
				const matched = rows.find((item) => item.modelSpecId === model.id) || null;
				setSummary(matched);
			} catch {
				if (request === epoch.current) {
					setSummaryFailed(true);
				}
			}
		};

		void Promise.all([loadFacts(), loadSummary()]).finally(() => {
			if (request === epoch.current) {
				setLoading(false);
			}
		});

		return () => {
			epoch.current++;
		};
	}, [model.id, model.revision, model.checksum, refreshKey]);

	const designText = dirty ? `V${model.revision} · 草稿 · 未保存` : `V${model.revision} · 已保存`;
	const designSub = uncommittedDraft ? "加工草稿未提交" : statusLabel(model.status);

	const progressState = summary?.readState === "OK" ? summary.progress?.state : null;
	const structureText = loading
		? "读取中…"
		: factsFailed || facts?.structure.referenceStatus === "UNAVAILABLE"
			? "读取失败"
			: progressState === "PROCESSING"
				? "构建中"
				: facts?.structure.referenceStatus === "UNKNOWN"
					? "待重新核验"
					: emptyScope || !facts?.structure.value || !facts.structure.value.relationExists
						? progressState === "NEEDS_ATTENTION"
							? "构建失败 · 未建表"
							: "未建表"
						: !facts.structure.value.verified
							? "已建表 · 待核验"
							: facts.structure.value.matchesRequestedDefinition
								? "已建表 · 与当前设计一致"
								: `已建表 · 已核验 V${facts.structure.value.model.revision}`;
	const structureSub = loading
		? ""
		: facts?.scope?.environment
			? `${ENVIRONMENT_LABELS[facts.scope.environment] || facts.scope.environment}${summary?.progress?.message ? ` · ${summary.progress.message}` : ""}`
			: summary?.progress?.message || "";

	const published = summary?.published || null;
	const publishedText = loading
		? "读取中…"
		: summaryFailed || summary?.publishedReadState === "FAILED"
			? "读取失败"
			: published
				? `V${published.modelRevision}${published.environment ? ` · ${ENVIRONMENT_LABELS[published.environment] || published.environment}` : ""}`
				: "未发布";
	const publishedSub = loading
		? ""
		: summaryFailed || summary?.publishedReadState === "FAILED"
			? "发布记录读取失败"
			: published
				? published.modelRevision !== model.revision
					? `当前设计 V${model.revision} 尚未发布`
					: published.publishedAt
						? formatShortTime(published.publishedAt)
						: "与当前设计一致"
				: "暂无正式发布记录";

	const latestJob = facts?.jobs.value?.content?.[0];
	const deployedStructure = facts?.structure.value;
	const verifiedImplementation =
		deployedStructure?.verified && deployedStructure.relationExists ? deployedStructure.implementation?.revision : null;
	const jobText = loading
		? "读取中…"
		: factsFailed ||
				facts?.jobs.referenceStatus === "UNAVAILABLE" ||
				facts?.implementation.referenceStatus === "UNAVAILABLE"
			? "读取失败"
			: latestJob
				? `${statusLabel(latestJob.deploymentStatus)}${latestJob.paused == null ? "" : latestJob.paused ? " · 已暂停" : " · 已启用"}`
				: facts?.implementation.value != null
					? "配置已提交 · 未生成任务"
					: uncommittedDraft
						? "草稿未提交"
						: verifiedImplementation
							? `已核验加工 V${verifiedImplementation} · 未生成任务`
							: "未提交加工配置";

	const latestRun = facts?.runs.value?.content?.[0];
	const committedRun = facts?.lastCommittedRun.value;
	const runText = loading
		? "读取中…"
		: factsFailed || facts?.runs.referenceStatus === "UNAVAILABLE"
			? "读取失败"
			: latestRun
				? `${statusLabel(latestRun.status)}${latestRun.createdAt ? ` · ${formatShortTime(latestRun.createdAt)}` : ""}`
				: committedRun
					? `已成功 · ${formatShortTime(committedRun.observedAt)}`
					: "未运行";

	const physicalTarget = deployedStructure?.physicalTarget;
	const physicalTargetName = physicalTarget
		? [physicalTarget.schemaName, physicalTarget.identifier].filter(Boolean).join(".")
		: "";
	const assetConsumptionText = loading
		? "读取中…"
		: (factsFailed && summaryFailed) ||
				summary?.readState === "FAILED" ||
				facts?.structure.referenceStatus === "UNAVAILABLE"
			? "读取失败"
			: progressState === "PROCESSING"
				? "构建中 · 等待就绪"
				: progressState === "NEEDS_ATTENTION"
					? "需处理 · 暂不可消费"
					: published && progressState === "READY"
						? "已发布 · 可消费"
						: progressState === "READY"
							? "已就绪 · 可查看资产"
							: deployedStructure?.verified && deployedStructure.relationExists
								? "结构已核验 · 待发布消费"
								: "未就绪 · 尚未入资产";
	const assetConsumptionSub = loading ? "" : physicalTargetName || (published ? "已关联发布版本" : "只读状态汇总");

	return (
		<section className="dmx-header-fact-cards" aria-label="模型各环节状态">
			<div className="dmx-header-fact-card" title={`${designText} · ${designSub}`}>
				<span className="dmx-header-fact-card__label">设计版本</span>
				<strong className="dmx-header-fact-card__value">{designText}</strong>
				<span className="dmx-header-fact-card__sub">{designSub}</span>
			</div>
			<div className="dmx-header-fact-card" title={[structureText, structureSub].filter(Boolean).join(" · ")}>
				<span className="dmx-header-fact-card__label">已部署结构</span>
				<strong className="dmx-header-fact-card__value">{structureText}</strong>
				{structureSub ? <span className="dmx-header-fact-card__sub">{structureSub}</span> : null}
			</div>
			<div className="dmx-header-fact-card" title={[publishedText, publishedSub].filter(Boolean).join(" · ")}>
				<span className="dmx-header-fact-card__label">已发布版本</span>
				<strong className="dmx-header-fact-card__value">{publishedText}</strong>
				{publishedSub ? <span className="dmx-header-fact-card__sub">{publishedSub}</span> : null}
			</div>
			<div className="dmx-header-fact-card" title={`${runText} · 加工任务：${jobText}`}>
				<span className="dmx-header-fact-card__label">最近运行</span>
				<strong className="dmx-header-fact-card__value">{runText}</strong>
				<span className="dmx-header-fact-card__sub">加工任务：{jobText}</span>
			</div>
			<div className="dmx-header-fact-card" title={[assetConsumptionText, assetConsumptionSub].filter(Boolean).join(" · ")}>
				<span className="dmx-header-fact-card__label">资产与消费状态</span>
				<strong className="dmx-header-fact-card__value">{assetConsumptionText}</strong>
				{assetConsumptionSub ? <span className="dmx-header-fact-card__sub">{assetConsumptionSub}</span> : null}
			</div>
		</section>
	);
}
