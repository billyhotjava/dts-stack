import { Button } from "antd";
import { ArrowLeft } from "lucide-react";
import type { ReactNode } from "react";
import { cn } from "@/utils";

type PageHeaderProps = {
	title: string;
	actions?: ReactNode;
	className?: string;
	onBack?: () => void;
	backLabel?: string;
};

export function PageHeader({ title, actions, className, onBack, backLabel = "返回" }: PageHeaderProps) {
	return (
		<div className={cn("flex flex-wrap items-center justify-between gap-3", className)}>
			<div className="flex flex-wrap items-center gap-2.5">
				{onBack ? (
					<Button aria-label={backLabel} className="inline-flex items-center gap-1.5" onClick={onBack} size="small">
						<ArrowLeft size={14} aria-hidden="true" />
						<span>{backLabel}</span>
					</Button>
				) : null}
				<h1 className="text-xl font-semibold text-text-primary">{title}</h1>
			</div>
			{actions ? <div className="flex flex-wrap items-center gap-2">{actions}</div> : null}
		</div>
	);
}
