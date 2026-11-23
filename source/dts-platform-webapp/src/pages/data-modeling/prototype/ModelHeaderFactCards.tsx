import { useEffect, useRef, useState } from "react";
import {
	getModelFactScopes,
	getModelModuleFacts,
	type ModelModuleFacts,
} from "@/api/modelModuleFactsApi";
import type { ModelSpecView } from "@/features/modeling/contracts/modelSpecV2Contract";
import { statusLabel } from "@/utils/customerDisplayLabels";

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
	const [loading, setLoading] = useState(true);
	const [failed, setFailed] = useState(false);
	const [emptyScope, setEmptyScope] = useState(false);
	const epoch = useRef(0);

	useEffect(() => {
		const request = ++epoch.current;
		setLoading(true);
		setFailed(false);
		setEmptyScope(false);
		setFacts(null);

		void (async () => {
			try {
				const scopes = await getModelFactScopes(model.id);
				if (request !== epoch.current) return;
				if (!Array.isArray(scopes)) {
					setFailed(true);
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
					setFailed(true);
					return;
				}
				setFacts(result);
			} catch {
				if (request === epoch.current) {
					setFailed(true);
				}
			} finally {
				if (request === epoch.current) {
					setLoading(false);
				}
			}
		})();

		return () => {
			epoch.current++;
		};
	}, [model.id, model.revision, model.checksum, refreshKey]);

	const designText = dirty ? "草稿 · 未保存" : "已保存";

	const structureText = loading
		? "读取中…"
		: failed || facts?.structure.referenceStatus === "UNAVAILABLE"
			? "读取失败"
			: facts?.structure.referenceStatus === "UNKNOWN"
				? "待重新核验"
				: emptyScope || !facts?.structure.value || !facts.structure.value.relationExists
					? "未建表"
					: !facts.structure.value.verified
						? "已建表 · 待核验"
						: facts.structure.value.matchesRequestedDefinition
							? "已建表 · 与当前设计一致"
							: `已建表 · 已核验 V${facts.structure.value.model.revision}`;

	const latestJob = facts?.jobs.value?.content?.[0];
	const deployedStructure = facts?.structure.value;
	const verifiedImplementation = deployedStructure?.verified && deployedStructure.relationExists
		? deployedStructure.implementation?.revision
		: null;
	const jobText = loading
		? "读取中…"
		: failed ||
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
		: failed || facts?.runs.referenceStatus === "UNAVAILABLE"
			? "读取失败"
			: latestRun
				? `${statusLabel(latestRun.status)}${latestRun.createdAt ? ` · ${formatShortTime(latestRun.createdAt)}` : ""}`
				: committedRun
					? `已成功 · ${formatShortTime(committedRun.observedAt)}`
					: "未运行";

	return (
		<section className="dmx-header-fact-cards" aria-label="模型各环节状态">
			<div className="dmx-header-fact-card">
				<span className="dmx-header-fact-card__label">当前设计</span>
				<strong className="dmx-header-fact-card__value">{designText}</strong>
			</div>
			<div className="dmx-header-fact-card">
				<span className="dmx-header-fact-card__label">已部署结构</span>
				<strong className="dmx-header-fact-card__value">{structureText}</strong>
			</div>
			<div className="dmx-header-fact-card">
				<span className="dmx-header-fact-card__label">加工任务</span>
				<strong className="dmx-header-fact-card__value">{jobText}</strong>
			</div>
			<div className="dmx-header-fact-card">
				<span className="dmx-header-fact-card__label">最近运行</span>
				<strong className="dmx-header-fact-card__value">{runText}</strong>
			</div>
		</section>
	);
}
