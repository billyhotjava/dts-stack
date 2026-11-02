import type { ReactNode } from "react";
import { Modal } from "./PrototypePrimitives";

export function DeliveryContainer({
	embedded,
	children,
	onClose,
	title,
}: {
	embedded: boolean;
	children: ReactNode;
	onClose: () => void;
	title: string;
}) {
	return embedded ? (
		<section aria-label={title}>{children}</section>
	) : (
		<Modal onClose={onClose} title={title} wide>
			{children}
		</Modal>
	);
}
