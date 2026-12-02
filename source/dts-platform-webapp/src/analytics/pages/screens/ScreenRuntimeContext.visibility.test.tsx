// @vitest-environment jsdom
import { readFileSync } from "node:fs";
import { resolve } from "node:path";
import { act } from "react";
import { createRoot, type Root } from "react-dom/client";
import { afterEach, beforeEach, describe, expect, it } from "vitest";
import { buildComponentMap } from "./componentHierarchy";
import { ACTION_COMPONENT_TYPES } from "./components/propertyPanel/helpers";
import { RuntimeVisibilityGate } from "./renderers/RuntimeVisibilityGate";
import {
	buildInitialVisibilityMap,
	ScreenRuntimeProvider,
	useScreenRuntime,
} from "./ScreenRuntimeContext";
import type { ScreenComponent, VisibilityActionMode } from "./types";

let container: HTMLDivElement;
let root: Root;

const makeComp = (overrides: Partial<ScreenComponent> & { id: string }): ScreenComponent => ({
	id: overrides.id,
	type: overrides.type ?? "shape",
	name: overrides.name ?? overrides.id,
	x: 0,
	y: 0,
	width: 300,
	height: 200,
	zIndex: 1,
	locked: false,
	visible: overrides.visible ?? true,
	parentContainerId: overrides.parentContainerId,
	config: overrides.config ?? {},
});

beforeEach(() => {
	Object.assign(globalThis, { IS_REACT_ACT_ENVIRONMENT: true });
	container = document.createElement("div");
	document.body.appendChild(container);
	root = createRoot(container);
});

afterEach(async () => {
	await act(async () => root.unmount());
	container.remove();
});

describe("ScreenRuntimeContext visibility overrides for initially hidden components (GAP-20)", () => {
	it("allows show and first-click toggle to reveal components starting with visible: false", async () => {
		const hiddenPopup = makeComp({ id: "hidden-popup", visible: false });
		const visibleCard = makeComp({ id: "visible-card", visible: true });
		const components = [hiddenPopup, visibleCard];
		const componentMap = buildComponentMap(components);
		const initialVisibilityById = buildInitialVisibilityMap({ components });

		let setVis!: (ids: string[], mode: VisibilityActionMode) => void;
		function Controls() {
			const runtime = useScreenRuntime();
			setVis = runtime.setComponentVisibility;
			return null;
		}

		await act(async () => {
			root.render(
				<ScreenRuntimeProvider definitions={[]} initialVisibilityById={initialVisibilityById}>
					<Controls />
					<RuntimeVisibilityGate component={hiddenPopup} componentMap={componentMap}>
						<div data-testid="hidden-popup" />
					</RuntimeVisibilityGate>
					<RuntimeVisibilityGate component={visibleCard} componentMap={componentMap}>
						<div data-testid="visible-card" />
					</RuntimeVisibilityGate>
				</ScreenRuntimeProvider>,
			);
		});

		// Initially: hiddenPopup is NOT mounted; visibleCard IS mounted
		expect(container.querySelector('[data-testid="hidden-popup"]')).toBeNull();
		expect(container.querySelector('[data-testid="visible-card"]')).not.toBeNull();

		// First toggle on initially hidden component MUST reveal it immediately
		await act(async () => {
			setVis(["hidden-popup"], "toggle");
		});
		expect(container.querySelector('[data-testid="hidden-popup"]')).not.toBeNull();

		// Second toggle hides it again
		await act(async () => {
			setVis(["hidden-popup"], "toggle");
		});
		expect(container.querySelector('[data-testid="hidden-popup"]')).toBeNull();

		// Explicit show reveals it; explicit hide conceals visibleCard
		await act(async () => {
			setVis(["hidden-popup"], "show");
			setVis(["visible-card"], "hide");
		});
		expect(container.querySelector('[data-testid="hidden-popup"]')).not.toBeNull();
		expect(container.querySelector('[data-testid="visible-card"]')).toBeNull();
	});

	it("reveals and hides children when an initially hidden parent container is toggled", async () => {
		const hiddenGroup = makeComp({ id: "group-1", type: "container", visible: false });
		const childChart = makeComp({ id: "child-1", parentContainerId: "group-1", visible: true });
		const components = [hiddenGroup, childChart];
		const componentMap = buildComponentMap(components);
		const initialVisibilityById = buildInitialVisibilityMap({ components });

		let setVis!: (ids: string[], mode: VisibilityActionMode) => void;
		function Controls() {
			const runtime = useScreenRuntime();
			setVis = runtime.setComponentVisibility;
			return null;
		}

		await act(async () => {
			root.render(
				<ScreenRuntimeProvider definitions={[]} initialVisibilityById={initialVisibilityById}>
					<Controls />
					<RuntimeVisibilityGate component={hiddenGroup} componentMap={componentMap}>
						<div data-testid="group-1" />
					</RuntimeVisibilityGate>
					<RuntimeVisibilityGate component={childChart} componentMap={componentMap}>
						<div data-testid="child-1" />
					</RuntimeVisibilityGate>
				</ScreenRuntimeProvider>,
			);
		});

		expect(container.querySelector('[data-testid="group-1"]')).toBeNull();
		expect(container.querySelector('[data-testid="child-1"]')).toBeNull();

		await act(async () => {
			setVis(["group-1"], "show");
		});
		expect(container.querySelector('[data-testid="group-1"]')).not.toBeNull();
		expect(container.querySelector('[data-testid="child-1"]')).not.toBeNull();

		await act(async () => {
			setVis(["group-1"], "hide");
		});
		expect(container.querySelector('[data-testid="group-1"]')).toBeNull();
		expect(container.querySelector('[data-testid="child-1"]')).toBeNull();
	});

	it("includes stat-card in ACTION_COMPONENT_TYPES and passes all device-visible components to RuntimeVisibilityGate", () => {
		expect(ACTION_COMPONENT_TYPES.has("stat-card")).toBe(true);

		for (const page of ["ScreenPreviewPage.tsx", "PublicScreenPage.tsx"]) {
			const src = readFileSync(resolve(process.cwd(), "src/analytics/pages/screens", page), "utf8");
			expect(src, page).toContain("deviceSortedComponents");
			expect(src, page).toContain("initialVisibilityById={initialVisibilityById}");
			expect(src, page).toContain("componentMap={componentMap}");
		}
	});
});
