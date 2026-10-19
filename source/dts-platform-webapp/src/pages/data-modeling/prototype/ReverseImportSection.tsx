import type { ReactNode } from "react";

/** One collapsible group of the 确认模型信息 step; optional groups start collapsed and keep their content mounted. */
export function ReverseImportSection({
	title,
	hint,
	summary,
	defaultOpen = true,
	children,
}: {
	title: string;
	hint?: ReactNode;
	summary?: ReactNode;
	defaultOpen?: boolean;
	children: ReactNode;
}) {
	return (
		<details aria-label={title} className="dmx-import-section" open={defaultOpen}>
			<summary>
				<span className="dmx-import-section-title">
					<strong>{title}</strong>
					{hint ? <small>{hint}</small> : null}
				</span>
				{summary ? <span className="dmx-import-section-summary">{summary}</span> : null}
			</summary>
			<div className="dmx-import-section-body">{children}</div>
		</details>
	);
}
