import { createContext, useContext, useEffect, useRef, useState, type ReactNode } from "react";
import { Button } from "./PrototypePrimitives";
import {
	availableFieldColumns,
	defaultFieldColumns,
	FIELD_COLUMN_LABELS,
	moveFieldColumn,
	normalizeFieldColumnPreferences,
	type FieldColumnPreferences,
} from "./fieldColumnPreferences";

function read(scope: string, dimension: boolean): FieldColumnPreferences {
	try {
		return normalizeFieldColumnPreferences(
			scope
				? JSON.parse(
						localStorage.getItem("dts.modeling.field-columns.v1:" + scope + ":" + (dimension ? "dim" : "model")) ||
							"null",
					)
				: null,
			dimension,
		);
	} catch {
		return defaultFieldColumns(dimension);
	}
}
function usePreferenceState(scope: string, dimension: boolean) {
	const [preferences, setPreferences] = useState(() => read(scope, dimension)),
		[open, setOpen] = useState(false);
	useEffect(() => setPreferences(read(scope, dimension)), [scope, dimension]);
	useEffect(() => {
		if (scope)
			try {
				localStorage.setItem(
					"dts.modeling.field-columns.v1:" + scope + ":" + (dimension ? "dim" : "model"),
					JSON.stringify(preferences),
				);
			} catch {}
	}, [scope, dimension, preferences]);
	return { preferences, setPreferences, open, setOpen, dimension };
}
type PreferenceState = ReturnType<typeof usePreferenceState>;
const FieldDisplayContext = createContext<PreferenceState | null>(null);
export function ModelFieldDisplayProvider({
	scope,
	dimension,
	children,
}: {
	scope: string;
	dimension: boolean;
	children: ReactNode;
}) {
	const state = usePreferenceState(scope, dimension);
	return <FieldDisplayContext.Provider value={state}>{children}</FieldDisplayContext.Provider>;
}
export function useModelFieldDisplay(dimension: boolean) {
	const context = useContext(FieldDisplayContext),
		fallback = usePreferenceState("", dimension);
	return { state: context || fallback, provided: Boolean(context) };
}
export function ModelFieldDisplaySettings({ state: passed }: { state?: PreferenceState }) {
	const context = useContext(FieldDisplayContext),
		state = passed || context;
	const rootRef = useRef<HTMLDivElement>(null);
	useEffect(() => {
		if (!state?.open) return;
		const onPointerDown = (event: MouseEvent | PointerEvent) => {
			if (event.target instanceof Node && !rootRef.current?.contains(event.target)) {
				state.setOpen(false);
			}
		};
		const onKeyDown = (event: KeyboardEvent) => {
			if (event.key === "Escape") state.setOpen(false);
		};
		document.addEventListener("pointerdown", onPointerDown);
		document.addEventListener("keydown", onKeyDown);
		return () => {
			document.removeEventListener("pointerdown", onPointerDown);
			document.removeEventListener("keydown", onKeyDown);
		};
	}, [state?.open, state?.setOpen]);
	if (!state) return null;
	const { preferences, setPreferences, open, setOpen, dimension } = state;
	const available = availableFieldColumns(dimension),
		order = preferences.order.filter((key) => available.includes(key));
	return (
		<div ref={rootRef} className="dmx-field-display-preferences">
			<Button className="right" onClick={() => setOpen((v) => !v)} aria-expanded={open}>
				字段显示设置
			</Button>
			{open ? (
				<section aria-label="字段显示设置面板">
					<div className="dmx-field-display-preferences__header">
						<strong>显示列与排序</strong>
						<span>勾选控制显示，调整列顺序</span>
					</div>
					<ul>
						{order.map((key, index) => (
							<li key={key}>
								<label>
									<input
										type="checkbox"
										aria-label={"显示" + FIELD_COLUMN_LABELS[key]}
										checked={preferences.visible.includes(key)}
										disabled={key === "name"}
										onChange={(e) =>
											setPreferences((p) => ({
												...p,
												visible: e.target.checked ? [...p.visible, key] : p.visible.filter((v) => v !== key),
											}))
										}
									/>
									<span>{FIELD_COLUMN_LABELS[key]}</span>
								</label>
								<span className="dmx-field-display-preferences__actions">
									<Button
										disabled={!index}
										aria-label={"上移" + FIELD_COLUMN_LABELS[key]}
										onClick={() => setPreferences((p) => moveFieldColumn(p, key, -1))}
									>
										上移
									</Button>
									<Button
										disabled={index === order.length - 1}
										aria-label={"下移" + FIELD_COLUMN_LABELS[key]}
										onClick={() => setPreferences((p) => moveFieldColumn(p, key, 1))}
									>
										下移
									</Button>
								</span>
							</li>
						))}
					</ul>
					<div className="dmx-field-display-preferences__footer">
						<Button onClick={() => setPreferences(defaultFieldColumns(dimension))}>恢复默认列</Button>
					</div>
				</section>
			) : null}
		</div>
	);
}
