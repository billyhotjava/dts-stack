// @vitest-environment jsdom
import { act } from "react";
import { createRoot } from "react-dom/client";
import { afterEach, expect, it, vi } from "vitest";
import {
	REGISTRATION_REQUEST_SIZE,
	ReverseImportSourceCandidates,
	sourceCandidateQueries,
} from "./ReverseImportSourceCandidates";

const api = vi.hoisted(() => ({ resolve: vi.fn(), register: vi.fn() }));
vi.mock("@/api/modelSpecImportApi", () => ({ resolveImportSourceCandidates: api.resolve }));
vi.mock("@/api/warehousePlanApi", () => ({ batchRegisterWarehousePlanSources: api.register }));
(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;
if (!window.matchMedia) {
	Object.defineProperty(window, "matchMedia", {
		writable: true,
		value: () => ({
			matches: false,
			addListener: () => {},
			removeListener: () => {},
			addEventListener: () => {},
			removeEventListener: () => {},
		}),
	});
}

let cleanup: (() => void) | undefined;
afterEach(() => {
	cleanup?.();
	vi.clearAllMocks();
});

async function render(
	relations: Array<readonly [string, string, string?]>,
	onSourceMapping = vi.fn(),
	onSourcesChanged = vi.fn(),
) {
	const host = document.createElement("div");
	document.body.append(host);
	const root = createRoot(host);
	await act(async () =>
		root.render(
			<ReverseImportSourceCandidates
				onSourceMapping={onSourceMapping}
				onSourcesChanged={onSourcesChanged}
				planId="plan-1"
				relations={relations}
			/>,
		),
	);
	cleanup = () => {
		act(() => root.unmount());
		host.remove();
	};
	return host;
}

const candidate = (index: number) => ({
	dbtUniqueId: `source.pm.ods.t${index}`,
	status: "MATCHED",
	candidates: [{ tableId: `table-${index}` }],
});

it("queries only dbt sources and keeps the kit asset key", () => {
	expect(
		sourceCandidateQueries([
			["source.pm.ods.budget", "budget", "asset-1"],
			["model.pm.upstream", "upstream"],
		]),
	).toEqual([{ dbtUniqueId: "source.pm.ods.budget", sourceName: "ods", tableName: "budget", assetKey: "asset-1" }]);
});

it("registers unique matches in bounded requests and maps each dbt source to its new binding", async () => {
	const count = REGISTRATION_REQUEST_SIZE + 5;
	const relations = Array.from({ length: count }, (_, index) => [`source.pm.ods.t${index}`, `t${index}`] as const);
	api.resolve.mockResolvedValue({
		sources: Array.from({ length: count }, (_, index) => candidate(index)),
		notFound: [{ sourceName: "crm", sources: 42, tables: ["a", "b"] }],
		counts: { MATCHED: count, NOT_FOUND: 42 },
	});
	api.register.mockImplementation(async (_planId: string, tableIds: string[]) => ({
		requested: tableIds.length,
		registered: tableIds.length,
		alreadyConfirmed: 0,
		failed: 0,
		items: tableIds.map((tableId) => ({ tableId, status: "REGISTERED", bindingId: `binding-${tableId}` })),
		bindings: [
			{
				bindingId: "binding-table-0",
				confirmationStatus: "CONFIRMED",
				resolutionStatus: "AVAILABLE",
				freshness: "CURRENT",
			},
		],
	}));
	const onSourceMapping = vi.fn();
	const onSourcesChanged = vi.fn();
	const host = await render(relations, onSourceMapping, onSourcesChanged);

	expect(host.textContent).toContain(`唯一匹配待登记 ${count}`);
	expect(host.textContent).toContain("source crm：42 张表在平台目录中找不到或无权访问");
	const button = Array.from(host.querySelectorAll("button")).find((item) => item.textContent?.includes("登记并确认"));
	await act(async () => button?.click());

	expect(api.register).toHaveBeenCalledTimes(2);
	expect(api.register.mock.calls[0][1]).toHaveLength(REGISTRATION_REQUEST_SIZE);
	expect(api.register.mock.calls[1][1]).toHaveLength(5);
	expect(onSourceMapping).toHaveBeenCalledWith("source.pm.ods.t0", "binding-table-0");
	expect(onSourceMapping).toHaveBeenCalledTimes(count);
	expect(onSourcesChanged).toHaveBeenCalledWith([expect.objectContaining({ bindingId: "binding-table-0" })], "plan-1");
	expect(host.textContent).toContain(`已登记并确认 ${count} 个来源`);
	expect(api.resolve).toHaveBeenCalledTimes(2);
});
