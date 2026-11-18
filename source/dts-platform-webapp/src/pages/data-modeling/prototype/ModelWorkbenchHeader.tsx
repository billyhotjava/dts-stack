import { createContext, type ReactNode, type RefObject, useContext, useEffect, useMemo, useRef, useState } from "react";
import { createPortal } from "react-dom";

const HeaderTargets = createContext<{
	primary: HTMLElement | null;
	secondary: HTMLElement | null;
	danger: HTMLElement | null;
	status: HTMLElement | null;
	closeMenu: () => void;
} | null>(null);

export function ModelWorkbenchMoreActions({
	children,
	menuRef,
}: {
	children: ReactNode;
	menuRef?: RefObject<HTMLDetailsElement>;
}) {
	const internalMenu = useRef<HTMLDetailsElement>(null);
	const menu = menuRef || internalMenu;
	useEffect(() => {
		const onPointerDown = (event: MouseEvent | PointerEvent) => {
			const details = menu.current;
			if (!details?.open) return;
			if (event.target instanceof Node && !details.contains(event.target)) {
				details.removeAttribute("open");
			}
		};
		const onKeyDown = (event: KeyboardEvent) => {
			if (event.key === "Escape" && menu.current?.open) {
				menu.current.removeAttribute("open");
			}
		};
		document.addEventListener("pointerdown", onPointerDown);
		document.addEventListener("keydown", onKeyDown);
		return () => {
			document.removeEventListener("pointerdown", onPointerDown);
			document.removeEventListener("keydown", onKeyDown);
		};
	}, [menu]);
	return (
		<details
			className="dmx-workbench-more-actions"
			ref={menu}
			onToggle={(event) => {
				const details = event.currentTarget;
				if (!details.open) return;
				const rect = (details.firstElementChild as HTMLElement).getBoundingClientRect();
				const below = window.innerHeight - rect.bottom - 20,
					above = rect.top - 20;
				const up = below < 180 && above > below;
				details.dataset.placement = up ? "up" : "down";
				details.style.setProperty("--dmx-menu-height", `${Math.max(0, up ? above : below)}px`);
			}}
		>
			<summary>更多操作</summary>
			<div
				className="dmx-workbench-more-panel"
				onClickCapture={(event) => {
					if ((event.target as HTMLElement).closest("[data-model-menu-close]")) menu.current?.removeAttribute("open");
				}}
			>
				{children}
			</div>
		</details>
	);
}

/** Action portals preserve the editor's callbacks, permissions and model state. */
export function ModelWorkbenchHeader({
	enabled,
	heading,
	auxiliaryActions,
	children,
}: {
	enabled: boolean;
	heading: ReactNode;
	auxiliaryActions: ReactNode;
	children: ReactNode;
}) {
	const [primary, setPrimary] = useState<HTMLDivElement | null>(null);
	const [secondary, setSecondary] = useState<HTMLDivElement | null>(null);
	const [danger, setDanger] = useState<HTMLDivElement | null>(null);
	const [status, setStatus] = useState<HTMLDivElement | null>(null);
	const menu = useRef<HTMLDetailsElement>(null);
	const targets = useMemo(
		() => ({ primary, secondary, danger, status, closeMenu: () => menu.current?.removeAttribute("open") }),
		[primary, secondary, danger, status],
	);
	return (
		<section className="dmx-model-editor">
			{enabled ? (
				<HeaderTargets.Provider value={targets}>
					<section className="dmx-workbench-header" aria-label="模型统一操作栏">
						<div className="dmx-workbench-heading">
							{heading}
							<div className="dmx-workbench-status-slot" ref={setStatus} />
						</div>
						<div className="dmx-workbench-primary-slot" ref={setPrimary} />
						<ModelWorkbenchMoreActions menuRef={menu}>
							<div className="dmx-workbench-secondary-slot" ref={setSecondary} />
							{auxiliaryActions}
							<div className="dmx-workbench-danger-slot" ref={setDanger} />
						</ModelWorkbenchMoreActions>
					</section>
					{children}
				</HeaderTargets.Provider>
			) : (
				<>
					{heading}
					{children}
				</>
			)}
		</section>
	);
}

export function ModelWorkbenchPrimaryActions({ children }: { children: ReactNode }) {
	const targets = useContext(HeaderTargets);
	return targets ? targets.primary ? createPortal(children, targets.primary) : null : <>{children}</>;
}

export function ModelWorkbenchSecondaryActions({ children }: { children: ReactNode }) {
	const targets = useContext(HeaderTargets);
	return targets ? (
		targets.secondary ? (
			createPortal(children, targets.secondary)
		) : null
	) : (
		<ModelWorkbenchMoreActions>{children}</ModelWorkbenchMoreActions>
	);
}

export function ModelWorkbenchDangerActions({ children }: { children: ReactNode }) {
	const targets = useContext(HeaderTargets);
	return targets ? targets.danger ? createPortal(children, targets.danger) : null : <>{children}</>;
}

export function ModelWorkbenchStatus({ children }: { children: ReactNode }) {
	const targets = useContext(HeaderTargets);
	return targets ? targets.status ? createPortal(children, targets.status) : null : <>{children}</>;
}

export function useCloseWorkbenchMenu() {
	const targets = useContext(HeaderTargets);
	return targets?.closeMenu;
}
