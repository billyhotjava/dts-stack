import { type ReactNode, useEffect, useState } from "react";

/**
 * One collapsible group of the import wizard. It starts open when `defaultOpen` is set and opens again whenever
 * `defaultOpen` turns true (something now needs attention); otherwise it keeps the user's own toggle. Content stays
 * mounted while collapsed. `nested` renders a lighter group inside another section.
 */
export function ReverseImportSection({
	title,
	summary,
	defaultOpen = true,
	nested = false,
	children,
}: {
	title: string;
	summary?: ReactNode;
	defaultOpen?: boolean;
	nested?: boolean;
	children: ReactNode;
}) {
	const [open, setOpen] = useState(defaultOpen);
	useEffect(() => {
		if (defaultOpen) setOpen(true);
	}, [defaultOpen]);
	return (
		<details
			aria-label={title}
			className={nested ? "dmx-import-section dmx-import-section--nested" : "dmx-import-section"}
			onToggle={(event) => setOpen(event.currentTarget.open)}
			open={open}
		>
			<summary>
				<strong className="dmx-import-section-title">{title}</strong>
				{summary ? <span className="dmx-import-section-summary">{summary}</span> : null}
			</summary>
			<div className="dmx-import-section-body">{children}</div>
		</details>
	);
}
