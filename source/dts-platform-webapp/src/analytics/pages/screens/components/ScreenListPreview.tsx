import { createContext, type PropsWithChildren, useContext } from "react";
import type { ScreenListItem } from "../../../api/analyticsApi";
import { PageContainer } from "../../../components/PageContainer/PageContainer";

type PreviewScreen = Pick<ScreenListItem, "id" | "name" | "canRead">;
const PreviewContext = createContext<((screen: PreviewScreen) => void) | null>(null);

export function ScreenPreviewName({ screen }: { screen: PreviewScreen }) {
	const selectScreen = useContext(PreviewContext);
	return (
		<button
			type="button"
			className="max-w-full truncate text-left font-medium text-brand hover:underline disabled:cursor-not-allowed disabled:opacity-50"
			data-testid={`analytics-screen-name-link-${screen.id}`}
			title={screen.name || "未命名大屏"}
			disabled={screen.canRead === false || !selectScreen}
			onClick={() => selectScreen?.(screen)}
		>
			{screen.name || "未命名大屏"}
		</button>
	);
}

export function ScreenListPreview({
	children,
	onPreview,
}: PropsWithChildren<{ onPreview: (id: string | number) => void }>) {
	return (
		<PreviewContext.Provider value={(screen) => onPreview(screen.id)}>
			<PageContainer>{children}</PageContainer>
		</PreviewContext.Provider>
	);
}
