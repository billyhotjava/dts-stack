import { type ReactNode, useEffect, useId } from "react";
import { ModelDefinitionForm, type ModelDesignSection } from "./ModelDefinitionForm";
import { ModelFieldDisplaySettings } from "./ModelFieldDisplayPreferences";
import type { ModelingWorkbenchEditorProps } from "./ModelingWorkbenchEditor";
import { MODEL_KIND_CONFIG, type ModelSpecDraft } from "./services/modelWorkbenchService";

const LABELS: Record<ModelDesignSection, string> = {
	business: "业务定义",
	upstream: "上游模型设计",
	fields: "字段设计",
};

/** Switching the visible section never copies or replaces the model draft. */
export function ModelDesignSections({
	props,
	busy,
	readOnly,
	activeSection,
	onSectionChange,
}: {
	props: ModelingWorkbenchEditorProps & { draft: ModelSpecDraft };
	busy: boolean;
	readOnly: boolean;
	activeSection: ModelDesignSection;
	onSectionChange: (section: ModelDesignSection) => void;
}) {
	const id = useId();
	const type = MODEL_KIND_CONFIG[props.draft.createKind].modelType;
	const names: ModelDesignSection[] =
		type === "SOURCE" || type === "DIMENSION" ? ["business", "fields"] : ["business", "upstream", "fields"];
	const selected = names.includes(activeSection) ? activeSection : "business";
	const editing = Boolean(props.definitionOnly) && !readOnly && !busy && props.canMaintain;
	useEffect(() => {
		const errors = props.validationErrors,
			keys = Object.keys(errors);
		if (!keys.length) return;
		const target: ModelDesignSection = keys.some((key) => key !== "fields") ? "business" : "fields";
		onSectionChange(target);
	}, [props.validationErrors, onSectionChange]);
	const panel = (section: ModelDesignSection, description: string, extra?: ReactNode) => (
		<div
			key={section}
			role="tabpanel"
			id={`${id}-${section}`}
			aria-labelledby={`${id}-tab-${section}`}
			hidden={selected !== section}
			style={{ display: selected === section ? undefined : "none" }}
		>
			<section aria-label={LABELS[section]} className="dmx-design-section">
				<div className="dmx-editor-section-heading">
					<div className="dmx-design-section-title">
						<h3>{LABELS[section]}</h3>
						<p>{description}</p>
					</div>
					<span className="dmx-design-editing">{busy ? "处理中" : editing ? "编辑中" : "只读"}</span>
					{extra}
				</div>
				<fieldset className="dmx-editor-section-fieldset" disabled={!editing}>
					<ModelDefinitionForm {...props} section={section} definitionOnly readOnly={!editing} />
				</fieldset>
			</section>
		</div>
	);
	return (
		<>
			<div className="dmx-design-navigation" role="tablist" aria-label="模型设计内容">
				{names.map((section) => (
					<button
						key={section}
						type="button"
						role="tab"
						id={`${id}-tab-${section}`}
						aria-controls={`${id}-${section}`}
						aria-selected={selected === section}
						onClick={() => onSectionChange(section)}
					>
						{LABELS[section]}
						{section === "fields" ? (
							<small>{props.draft.fields.length}</small>
						) : section === "upstream" ? (
							<small>{props.draft.dependsOn.length}</small>
						) : null}
					</button>
				))}
			</div>
			{panel("business", "维护模型名称、业务归属、业务含义与使用场景。")}
			{names.includes("upstream")
				? panel("upstream", "维护设计依赖与引用版本；输入版本、关联与计算在加工配置中确认。")
				: null}
			{panel("fields", "维护模型输出的字段、类型、业务含义及标准关联。", <ModelFieldDisplaySettings />)}
		</>
	);
}
