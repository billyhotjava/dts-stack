import { useEffect } from "react";
import { ModelDefinitionForm } from "./ModelDefinitionForm";
import type { ModelingWorkbenchEditorProps } from "./ModelingWorkbenchEditor";
import { type ModelDesignSection, designSectionsFor } from "./modelDesignSections";
import { MODEL_KIND_CONFIG, type ModelSpecDraft } from "./services/modelWorkbenchService";

const SECTION_NAMES: Record<ModelDesignSection, string> = {
	business: "业务定义",
	upstream: "上游模型设计",
	fields: "字段设计",
};

const SECTION_META: Record<ModelDesignSection, { title: string; subtitle: string }> = {
	fields: {
		title: "字段列表",
		subtitle: "维护模型输出列、数据类型、主键非空约束与数据标准关联",
	},
	business: {
		title: "业务定义",
		subtitle: "配置模型所属数据域、集市主题、命名规范与生命周期语义",
	},
	upstream: {
		title: "上游模型",
		subtitle: "声明平台设计期上游模型血缘依赖与版本锁定",
	},
};

function SectionHeaderIcon({ section }: { section: ModelDesignSection }) {
	if (section === "fields") {
		return (
			<svg viewBox="0 0 16 16" width="15" height="15" fill="none" aria-hidden="true">
				<rect x="2" y="2.5" width="12" height="11" rx="1.8" stroke="currentColor" strokeWidth="1.4" />
				<path d="M2 6.2h12M6.2 6.2v7.3" stroke="currentColor" strokeWidth="1.3" />
			</svg>
		);
	}
	if (section === "business") {
		return (
			<svg viewBox="0 0 16 16" width="15" height="15" fill="none" aria-hidden="true">
				<rect x="2.5" y="2.2" width="11" height="11.6" rx="1.8" stroke="currentColor" strokeWidth="1.4" />
				<path d="M5.2 5.6h5.6M5.2 8.2h5.6M5.2 10.8h3.6" stroke="currentColor" strokeWidth="1.3" strokeLinecap="round" />
			</svg>
		);
	}
	return (
		<svg viewBox="0 0 16 16" width="15" height="15" fill="none" aria-hidden="true">
			<circle cx="4" cy="4.5" r="1.8" stroke="currentColor" strokeWidth="1.4" />
			<circle cx="4" cy="11.5" r="1.8" stroke="currentColor" strokeWidth="1.4" />
			<circle cx="12" cy="8" r="1.8" stroke="currentColor" strokeWidth="1.4" />
			<path d="M5.8 5.2L10.2 7.3M5.8 10.8l4.4-2.1" stroke="currentColor" strokeWidth="1.3" strokeLinecap="round" />
		</svg>
	);
}

/**
 * The section is chosen in the workbench tab row; this component only shows it. All sections stay mounted and
 * edit the same draft, so switching never copies or drops input.
 */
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
	const names = designSectionsFor(MODEL_KIND_CONFIG[props.draft.createKind].modelType);
	const selected = names.includes(activeSection) ? activeSection : names[0];
	const editing = Boolean(props.definitionOnly) && !readOnly && !busy && props.canMaintain;
	useEffect(() => {
		const keys = Object.keys(props.validationErrors);
		if (!keys.length) return;
		onSectionChange(keys.some((key) => key !== "fields") ? "business" : "fields");
	}, [props.validationErrors, onSectionChange]);
	return (
		<>
			{names.map((section) => (
				<div
					key={section}
					role="tabpanel"
					aria-label={SECTION_NAMES[section]}
					hidden={selected !== section}
					style={{ display: selected === section ? undefined : "none" }}
				>
					<section aria-label={SECTION_NAMES[section]} className={`dmx-design-section dmx-design-section--${section}`}>
						<header className="dmx-design-section__header">
							<div className="dmx-design-section__heading">
								<span className="dmx-design-section__icon">
									<SectionHeaderIcon section={section} />
								</span>
								<div className="dmx-design-section__titles">
									<strong className="dmx-design-section__title">{SECTION_META[section].title}</strong>
									<span className="dmx-design-section__subtitle">{SECTION_META[section].subtitle}</span>
								</div>
							</div>
							{editing ? (
								<span className="dmx-design-section__badge dmx-design-section__badge--editing">可编辑</span>
							) : (
								<span className="dmx-design-readonly">{busy ? "处理中" : "只读"}</span>
							)}
						</header>
						{/* Field controls disable themselves, so the display settings in the field toolbar stay usable read-only. */}
						<fieldset className="dmx-editor-section-fieldset" disabled={!editing && section !== "fields"}>
							<ModelDefinitionForm {...props} section={section} definitionOnly readOnly={!editing} />
						</fieldset>
					</section>
				</div>
			))}
		</>
	);
}
