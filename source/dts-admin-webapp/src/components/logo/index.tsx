import { NavLink } from "react-router";
import WindMark from "@/assets/icons/ic-logo-badge.svg";
import { GLOBAL_CONFIG } from "@/global-config";
import { cn } from "@/utils";

interface Props {
	size?: number | string;
	className?: string;
}
function Logo({ size = 50, className }: Props) {
	return (
		<NavLink to="/" className={cn(className)}>
			<img src={WindMark} alt={GLOBAL_CONFIG.appName} width={size} height={size} />
		</NavLink>
	);
}

export default Logo;
