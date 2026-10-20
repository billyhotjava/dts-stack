import { type ReactNode, useRef, useState } from "react";
import type { DbtArchiveInspection, ModelSpecImportSemanticOverride } from "@/api/modelSpecImportApi";
import { CLASSIFICATION_LABELS_ZH } from "@/utils/classification";
import { Button } from "./PrototypePrimitives";
import {
	type FieldLevelPlan,
	type ImportClassificationFloors,
	planFieldLevelConfirmation,
} from "./ReverseImportFieldLevelPlan";
import type { ImportField } from "./ReverseImportValueSources";

type Pending = { version: string; plan: Extract<FieldLevelPlan, { ok: true }> };
export function ReverseImportFieldConfirmation({
	inspection,
	effective,
	floors,
	version,
	disabled,
	onApply,
	children,
}: {
	inspection: DbtArchiveInspection;
	effective: Record<string, ModelSpecImportSemanticOverride>;
	floors: ImportClassificationFloors;
	version: string;
	disabled: boolean;
	onApply: (changes: Record<string, ModelSpecImportSemanticOverride>, fields?: ImportField[]) => void;
	/** Extra controls shown before the level select, e.g. the scope picker. */
	children?: ReactNode;
}) {
	const [level, setLevel] = useState("");
	const [pending, setPending] = useState<Pending | null>(null);
	const [error, setError] = useState("");
	const applied = useRef<Pending | null>(null);
	const stale = pending !== null && pending.version !== version;
	const prepare = () => {
		setPending(null);
		setError("");
		if (disabled) return;
		const plan = planFieldLevelConfirmation(inspection, effective, floors, level);
		if (!plan.ok) {
			setError(plan.errors.join("；"));
			return;
		}
		setPending({ version, plan });
	};
	const apply = () => {
		if (!pending || stale || disabled || applied.current === pending) return;
		applied.current = pending;
		setPending(null);
		onApply(pending.plan.changes, ["standardBindings"]);
	};
	return (
		<section aria-label="字段密级批量确认" className="dmx-import-batch-settings">
			<h4>字段密级批量确认</h4>
			<div className="dmx-import-inline">
				{children}
				<label>
					<span>统一确认密级</span>
					<select
						aria-label="统一确认密级"
						value={level}
						disabled={disabled}
						onChange={(event) => {
							setLevel(event.target.value);
							setPending(null);
							setError("");
						}}
					>
						<option value="">请选择</option>
						{Object.entries(CLASSIFICATION_LABELS_ZH).map(([value, label]) => (
							<option key={value} value={value}>
								{label}
							</option>
						))}
					</select>
				</label>
				<Button
					disabled={disabled || !level || !inspection.package.models.length}
					onClick={prepare}
					title="作用于范围内已勾选模型的全部字段；不低于包内声明下限、上游封存密级和已有确认值，确认后固定为单项设置。"
				>
					预览批量确认
				</Button>
			</div>
			{pending && !stale ? (
				<div className="dmx-import-pending">
					<p>
						将确认 {Object.keys(pending.plan.changes).length} 个模型、{pending.plan.confirmedFields} 个字段； 其中{" "}
						{pending.plan.changedFields} 个字段的显示密级会变化。
					</p>
					<Button disabled={disabled} onClick={apply}>
						确认应用字段密级
					</Button>
				</div>
			) : null}
			{error || stale ? <p role="alert">{stale ? "范围或配置已变化，请重新预览批量确认。" : error}</p> : null}
		</section>
	);
}
