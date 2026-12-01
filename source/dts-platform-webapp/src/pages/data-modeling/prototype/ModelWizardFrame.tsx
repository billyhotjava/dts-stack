import { useWorkbenchSearchParams } from "./ModelWorkbenchTabScope";
import type { ReactNode } from "react";
import { MODEL_WIZARD_STEPS, type ModelWizardStep } from "@/api/modelDeliveryStatusApi";
import type { ModelSpecView } from "@/features/modeling/contracts/modelSpecV2Contract";
import { ModelPublishDialog } from "./ModelPublishDialog";
import { ModelCurrentProgressCard } from "./ModelCurrentProgressCard";
import { Button, RequestState } from "./PrototypePrimitives";
import { DESIGN_SECTION_LABELS, type ModelDesignSection } from "./modelDesignSections";
import "./model-wizard.css";

const STEP_LABELS: Record<ModelWizardStep, string> = {
	definition: "模型设计",
	implementation: "加工配置",
	verification: "结构与运行",
};

function WorkbenchTabIcon({ kind }: { kind: ModelDesignSection | "implementation" | "verification" }) {
	switch (kind) {
		case "fields":
			return (
				<span className="dmx-workbench-tab__icon" aria-hidden="true">
					<svg viewBox="0 0 16 16" width="14" height="14" fill="none">
						<rect x="2" y="2.5" width="12" height="11" rx="1.8" stroke="currentColor" strokeWidth="1.4" />
						<path d="M2 6.2h12M6.2 6.2v7.3" stroke="currentColor" strokeWidth="1.3" />
					</svg>
				</span>
			);
		case "business":
			return (
				<span className="dmx-workbench-tab__icon" aria-hidden="true">
					<svg viewBox="0 0 16 16" width="14" height="14" fill="none">
						<rect x="2.5" y="2.2" width="11" height="11.6" rx="1.8" stroke="currentColor" strokeWidth="1.4" />
						<path d="M5.2 5.6h5.6M5.2 8.2h5.6M5.2 10.8h3.6" stroke="currentColor" strokeWidth="1.3" strokeLinecap="round" />
					</svg>
				</span>
			);
		case "upstream":
			return (
				<span className="dmx-workbench-tab__icon" aria-hidden="true">
					<svg viewBox="0 0 16 16" width="14" height="14" fill="none">
						<circle cx="4" cy="4.5" r="1.8" stroke="currentColor" strokeWidth="1.4" />
						<circle cx="4" cy="11.5" r="1.8" stroke="currentColor" strokeWidth="1.4" />
						<circle cx="12" cy="8" r="1.8" stroke="currentColor" strokeWidth="1.4" />
						<path d="M5.8 5.2L10.2 7.3M5.8 10.8l4.4-2.1" stroke="currentColor" strokeWidth="1.3" strokeLinecap="round" />
					</svg>
				</span>
			);
		case "implementation":
			return (
				<span className="dmx-workbench-tab__icon" aria-hidden="true">
					<svg viewBox="0 0 16 16" width="14" height="14" fill="none">
						<path
							d="M5.3 4.6L2.2 8l3.1 3.4M10.7 4.6L13.8 8l-3.1 3.4M9 3.2L7 12.8"
							stroke="currentColor"
							strokeWidth="1.4"
							strokeLinecap="round"
							strokeLinejoin="round"
						/>
					</svg>
				</span>
			);
		case "verification":
			return (
				<span className="dmx-workbench-tab__icon" aria-hidden="true">
					<svg viewBox="0 0 16 16" width="14" height="14" fill="none">
						<ellipse cx="8" cy="4.2" rx="5" ry="2" stroke="currentColor" strokeWidth="1.4" />
						<path d="M3 4.2v7.6c0 1.1 2.2 2 5 2s5-.9 5-2V4.2" stroke="currentColor" strokeWidth="1.4" />
						<path d="M3 8c0 1.1 2.2 2 5 2s5-.9 5-2" stroke="currentColor" strokeWidth="1.3" />
					</svg>
				</span>
			);
	}
}

export function ModelWizardFrame({
	compact = false,
	model,
	enabled,
	children,
	step,
	refreshKey,
	onRefresh,
	onRefreshModel,
	canMaintain,
	commandsBlocked,
	uncommittedDraft = false,
	designSections = [],
	activeSection,
	onSectionChange,
}: {
	designSections?: { key: ModelDesignSection; count?: number }[];
	activeSection?: ModelDesignSection;
	onSectionChange?: (section: ModelDesignSection) => void;
	model: ModelSpecView | null;
	enabled: boolean;
	children: ReactNode;
	compact?: boolean;
	step: ModelWizardStep;
	refreshKey: number;
	onRefresh: () => void;
	onRefreshModel?: () => void;
	canMaintain: boolean;
	commandsBlocked: boolean;
	uncommittedDraft?: boolean;
}) {
	const [params, setParams] = useWorkbenchSearchParams();
	const environment = params.get("environment") || "dev";
	const navigateStep = (next: ModelWizardStep) =>
		setParams((current) => {
			const changed = new URLSearchParams(current);
			changed.set("step", next);
			return changed;
		});
	if (!enabled) return <>{children}</>;
	const blocked = !model && step !== "definition";
	return (
		<section className="dmx-model-wizard" aria-label="建模向导">
			{compact ? (
				// One tab row: the design sections of the draft, then processing and build.
				<nav className="dmx-wizard-navigation dmx-workbench-tabs" aria-label="模型内容">
					{designSections.map((section) => {
						const active = step === "definition" && activeSection === section.key;
						return (
							<Button
								key={section.key}
								className={active ? "active" : ""}
								onClick={() => onSectionChange?.(section.key)}
								aria-current={active ? "page" : undefined}
							>
								<WorkbenchTabIcon kind={section.key} />
								<span>{DESIGN_SECTION_LABELS[section.key]}</span>
								{section.count === undefined ? null : <small>{section.count}</small>}
							</Button>
						);
					})}
					<span className="dmx-workbench-tabs__divider" aria-hidden="true" />
					{(["implementation", "verification"] as const).map((key) => (
						<Button
							key={key}
							disabled={!model}
							title={model ? undefined : "请先保存模型草稿"}
							className={step === key ? "active" : ""}
							onClick={() => navigateStep(key)}
							aria-current={step === key ? "page" : undefined}
						>
							<WorkbenchTabIcon kind={key} />
							<span>{key === "implementation" ? "加工配置" : "结构与运行"}</span>
						</Button>
					))}
				</nav>
			) : (
				<nav className="dmx-wizard-navigation" aria-label="建模步骤">
					{MODEL_WIZARD_STEPS.map((key, index) => (
						<Button
							key={key}
							disabled={!model && key !== "definition"}
							className={step === key ? "active" : ""}
							onClick={() => navigateStep(key)}
							aria-current={step === key ? "step" : undefined}
						>
							{index + 1}. {STEP_LABELS[key]}
						</Button>
					))}
				</nav>
			)}
			{blocked ? (
				<RequestState
					title="请先保存模型设计"
					kind="empty"
					description="保存模型后即可配置加工和构建。"
					onRetry={() => navigateStep("definition")}
				/>
			) : step === "definition" || step === "implementation" ? (
				children
			) : !model ? null : (
				<>
					{commandsBlocked || uncommittedDraft ? (
						<aside className="dmx-verification-draft-banner" aria-label="未提交草稿提示">
							<div className="dmx-verification-draft-banner__body">
								<strong>{commandsBlocked ? "当前模型存在未保存的修改" : "当前加工配置草稿尚未提交"}</strong>
								<span>
									{commandsBlocked
										? "请先返回设计或加工页保存并提交修改，再执行物理表结构检查与创建。"
										: "物理表结构检查与建表均基于已提交的正式加工配置执行；您当前的加工草稿尚未提交生效。"}
								</span>
							</div>
							<Button primary onClick={() => navigateStep("implementation")}>
								前往加工配置提交
							</Button>
						</aside>
					) : null}
					<ModelCurrentProgressCard
						modelSpecId={model.id}
						revision={model.revision}
						checksum={model.checksum}
						environment={environment}
						refreshKey={refreshKey}
						onRefreshModel={onRefreshModel}
					/>
					<ModelPublishDialog
						key={`${model.id}:${model.revision}:${environment}:${step}`}
						models={[model]}
						step="verification"
						initialEnvironment={environment}
						canMaintain={canMaintain && !commandsBlocked}
						onChanged={onRefresh}
						onEnvironmentChange={(value) =>
							setParams((current) => {
								const changed = new URLSearchParams(current);
								changed.set("environment", value);
								changed.delete("candidateId");
								return changed;
							})
						}
						onClose={() => navigateStep("implementation")}
					/>
				</>
			)}
		</section>
	);
}
