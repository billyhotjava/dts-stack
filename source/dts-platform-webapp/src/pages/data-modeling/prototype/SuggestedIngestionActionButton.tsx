import { useContext } from "react";
import { UNSAFE_NavigationContext } from "react-router";
import { Button } from "./PrototypePrimitives";
import {
	resolveSuggestedIngestionNavigationTarget,
	type SuggestedIngestionAction,
} from "./services/planningProjectionService";

export const SUGGESTED_INGESTION_BUTTON_LABEL = "前往数据接入前置入湖 (ODS)";

export function SuggestedIngestionActionButton({
	action,
	recommendedRoute,
}: {
	action?: SuggestedIngestionAction | null;
	recommendedRoute?: string | null;
}) {
	const navContext = useContext(UNSAFE_NavigationContext);
	const rawRoute = action?.recommendedRoute || recommendedRoute || "";
	const target = resolveSuggestedIngestionNavigationTarget(rawRoute);
	if (!target) return null;
	return (
		<Button
			data-testid="modeling-suggested-ingestion-action"
			onClick={() => {
				if (navContext?.navigator) {
					navContext.navigator.push(target);
				} else if (typeof window !== "undefined") {
					window.location.assign(target);
				}
			}}
			primary
			title={action?.label || SUGGESTED_INGESTION_BUTTON_LABEL}
		>
			{SUGGESTED_INGESTION_BUTTON_LABEL}
		</Button>
	);
}
