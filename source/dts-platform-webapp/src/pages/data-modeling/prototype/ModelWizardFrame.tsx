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
	verification: "构建",
};

export function ModelWizardFrame({
	compact = false,
	model,
	enabled,
	children,
	step,
	refreshKey,
	onRefresh,
	canMaintain,
	commandsBlocked,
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
	canMaintain: boolean;
	commandsBlocked: boolean;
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
								{DESIGN_SECTION_LABELS[section.key]}
								{section.count === undefined ? null : <small>{section.count}</small>}
							</Button>
						);
					})}
					{(["implementation", "verification"] as const).map((key) => (
						<Button
							key={key}
							disabled={!model}
							title={model ? undefined : "请先保存模型草稿"}
							className={step === key ? "active" : ""}
							onClick={() => navigateStep(key)}
							aria-current={step === key ? "page" : undefined}
						>
							{key === "implementation" ? "加工配置" : "结构与运行"}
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
					<ModelCurrentProgressCard
						modelSpecId={model.id}
						revision={model.revision}
						checksum={model.checksum}
						environment={environment}
						refreshKey={refreshKey}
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
