import { NavLink } from "react-router";
import WindMark from "@/assets/icons/ic-logo-badge.svg";
import { GLOBAL_CONFIG } from "@/global-config";

export default function Brand() {
	return (
		<NavLink
			to="/"
			aria-label={GLOBAL_CONFIG.appName}
			title={GLOBAL_CONFIG.appName}
			className="inline-flex items-center gap-2 select-none"
		>
			<img src={WindMark} width={36} height={36} alt="" />
			<div className="flex flex-col leading-tight text-foreground whitespace-nowrap">
				<span className="text-[15px] font-bold tracking-wide">海上风电智能化</span>
				<span className="text-xs font-medium">数据与模型训练平台</span>
				<span className="text-[10px] text-muted-foreground">机密 (Confidential)</span>
			</div>
		</NavLink>
	);
}
