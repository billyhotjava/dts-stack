// @vitest-environment jsdom
import { act } from "react";
import { createRoot, type Root } from "react-dom/client";
import { MemoryRouter, Route, Routes, useLocation } from "react-router";
import { afterEach, beforeEach, describe, expect, it } from "vitest";
import LegacyDataSecurityRedirect from "./data-security";
import { legacySecurityTarget } from "./securityRoutes";

function EchoLocation() {
	const location = useLocation();
	return <div data-testid="echo-location">{`${location.pathname}${location.search}${location.hash}`}</div>;
}

describe("security submenu split & legacy redirects", () => {
	let container: HTMLDivElement;
	let root: Root;

	beforeEach(() => {
		(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;
		container = document.createElement("div");
		document.body.appendChild(container);
		root = createRoot(container);
	});

	afterEach(async () => {
		await act(async () => root.unmount());
		container.remove();
	});

	it("maps all legacy data-security tabs to their dedicated submenu routes", () => {
		expect(legacySecurityTarget("")).toBe("/security/classification");
		expect(legacySecurityTarget("?tab=classification")).toBe("/security/classification");
		expect(legacySecurityTarget("?tab=datasetSecurity&datasetId=ds-7")).toBe(
			"/security/classification?tab=datasetSecurity&datasetId=ds-7",
		);
		expect(legacySecurityTarget("?tab=sensitive")).toBe("/security/sensitive-detection");
		expect(legacySecurityTarget("?tab=masking&datasetId=ds-9")).toBe("/security/masking?datasetId=ds-9");
		expect(legacySecurityTarget("?tab=actionMatrix&datasetId=ds-9")).toBe(
			"/security/permission-matrix?datasetId=ds-9",
		);
		expect(legacySecurityTarget("?tab=baseline", "#bmb17")).toBe("/security/baseline#bmb17");
		expect(legacySecurityTarget("?tab=backup&datasetId=42")).toBe("/ops/backup-recovery?datasetId=42");
	});

	it.each([
		["/security/data-security?tab=masking&datasetId=d-1", "/security/masking?datasetId=d-1"],
		["/security/data-security?tab=sensitive", "/security/sensitive-detection"],
		["/security/data-security?tab=baseline", "/security/baseline"],
		["/security/data-security", "/security/classification"],
	])("redirects %s to %s in router", async (from, expected) => {
		await act(async () =>
			root.render(
				<MemoryRouter key={from} initialEntries={[from]}>
					<Routes>
						<Route path="/security/data-security" element={<LegacyDataSecurityRedirect />} />
						<Route path="*" element={<EchoLocation />} />
					</Routes>
				</MemoryRouter>,
			),
		);
		expect(container.querySelector('[data-testid="echo-location"]')?.textContent).toBe(expected);
	});
});
