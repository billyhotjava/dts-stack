// @vitest-environment jsdom
import { act } from "react";
import { createRoot, type Root } from "react-dom/client";
import { MemoryRouter } from "react-router";
import { afterEach, beforeAll, beforeEach, describe, expect, it, vi } from "vitest";
import type { DataMartView } from "@/features/modeling/contracts/dataMartContract";

const mocks = vi.hoisted(() => {
	const apiGet = vi.fn();
	class StrictApiClient {
		request(config: Record<string, unknown>) {
			return apiGet(config);
		}
		get(config: Record<string, unknown>) {
			if (!this || typeof this.request !== "function") {
				throw new TypeError("Cannot read properties of undefined (reading 'request')");
			}
			return this.request(config);
		}
	}
	return {
		apiClient: new StrictApiClient(),
		StrictApiClient,
		apiGet,
		createDataMart: vi.fn(),
		updateDataMart: vi.fn(),
		confirmDataMart: vi.fn(),
		retireDataMart: vi.fn(),
		listDataMarts: vi.fn(),
		createSubjectDomain: vi.fn(),
		updateSubjectDomain: vi.fn(),
		confirmSubjectDomain: vi.fn(),
		retireSubjectDomain: vi.fn(),
		listSubjectDomains: vi.fn(),
		listPlanningCatalogDomains: vi.fn(),
	};
});

vi.mock("@/api/apiClient", () => ({ default: mocks.apiClient }));
vi.mock("@/utils/confirmDialog", () => ({ confirmDialog: vi.fn().mockResolvedValue(true) }));
vi.mock("@/store/userStore", () => ({ useUserInfo: () => ({ id: "owner-1" }) }));
vi.mock("@/pages/data-architecture/useArchitectureDictionaryWriteAccess", () => ({
	useArchitectureDictionaryWriteAccess: () => true,
}));
vi.mock("@/api/dataMartApi", () => ({
	createDataMart: mocks.createDataMart,
	updateDataMart: mocks.updateDataMart,
	confirmDataMart: mocks.confirmDataMart,
	retireDataMart: mocks.retireDataMart,
	listDataMarts: mocks.listDataMarts,
}));
vi.mock("@/api/subjectDomainApi", () => ({
	createSubjectDomain: mocks.createSubjectDomain,
	updateSubjectDomain: mocks.updateSubjectDomain,
	confirmSubjectDomain: mocks.confirmSubjectDomain,
	retireSubjectDomain: mocks.retireSubjectDomain,
	listSubjectDomains: mocks.listSubjectDomains,
}));
vi.mock("./services/planningCatalogDomainService", () => ({
	listPlanningCatalogDomains: mocks.listPlanningCatalogDomains,
	createPlanningCatalogDomain: vi.fn(),
	updatePlanningCatalogDomain: vi.fn(),
	deletePlanningCatalogDomain: vi.fn(),
}));
vi.mock("./useDataModelingMenuGrant", () => ({ useDataModelingMenuGrant: () => true }));

import { MartSubjectList } from "./MartSubjectList";
import { DataMartForm, SubjectDomainForm } from "./PlanningEditors";
import { PlanningPage } from "./PlanningPage";
import {
	filterValidParentCandidates,
	flattenSubjectDomainTree,
	type HierarchicalSubjectDomainView,
	listSubjectDomainParentCandidates,
	listSubjectDomainTree,
	orderSubjectDomainsHierarchically,
} from "./services/subjectDomainHierarchyService";

let container: HTMLDivElement;
let root: Root;

const flush = async () => {
	await act(async () => {
		await Promise.resolve();
		await Promise.resolve();
	});
};

const makeSubject = (
	overrides: Partial<HierarchicalSubjectDomainView> & Pick<HierarchicalSubjectDomainView, "id" | "code" | "name">,
): HierarchicalSubjectDomainView => ({
	purpose: null,
	martId: "mart-1",
	parentId: null,
	nodeType: "ANALYSIS_SUBJECT",
	status: "CURRENT",
	revision: 1,
	checksum: "a".repeat(64),
	createdAt: "2026-12-02T00:00:00Z",
	updatedAt: "2026-12-02T00:00:00Z",
	...overrides,
});

beforeAll(() => {
	if (!window.matchMedia) {
		Object.defineProperty(window, "matchMedia", {
			writable: true,
			value: (query: string) => ({
				matches: false,
				media: query,
				onchange: null,
				addListener: () => {},
				removeListener: () => {},
				addEventListener: () => {},
				removeEventListener: () => {},
				dispatchEvent: () => false,
			}),
		});
	}
});

beforeEach(() => {
	(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;
	vi.clearAllMocks();
	container = document.createElement("div");
	document.body.appendChild(container);
	root = createRoot(container);
});

afterEach(async () => {
	await act(async () => root.unmount());
	container.remove();
});

describe("SubjectDomain hierarchy helpers", () => {
	it("filters out other marts, retired items, self, and all descendants", () => {
		const rootNode = makeSubject({ id: "n1", code: "ROOT", name: "根主题域", nodeType: "SUBJECT_DOMAIN" });
		const midNode = makeSubject({ id: "n2", code: "MID", name: "业务对象", parentId: "n1", nodeType: "BUSINESS_OBJECT" });
		const leafNode = makeSubject({ id: "n3", code: "LEAF", name: "分析主题", parentId: "n2", nodeType: "ANALYSIS_SUBJECT" });
		const sibling = makeSubject({ id: "n4", code: "SIB", name: "同级主题", nodeType: "SUBJECT_DOMAIN" });
		const otherMart = makeSubject({ id: "n5", code: "OTHER", name: "他集市", martId: "mart-2", nodeType: "SUBJECT_DOMAIN" });
		const retired = makeSubject({ id: "n6", code: "RET", name: "已退役", status: "RETIRED" });

		const candidatesForRoot = filterValidParentCandidates(
			[rootNode, midNode, leafNode, sibling, otherMart, retired],
			"mart-1",
			"n1",
		);
		expect(candidatesForRoot.map((item) => item.id)).toEqual(["n4"]);

		const ordered = orderSubjectDomainsHierarchically([leafNode, rootNode, midNode]);
		expect(ordered.map((entry) => [entry.item.id, entry.depth, entry.parentName, entry.nodeType])).toEqual([
			["n1", 0, null, "SUBJECT_DOMAIN"],
			["n2", 1, "根主题域", "BUSINESS_OBJECT"],
			["n3", 2, "业务对象", "ANALYSIS_SUBJECT"],
		]);
	});

	it("preserves APIClient `this` binding in listSubjectDomainTree and flattens nested >100 node trees in listSubjectDomainParentCandidates (T020)", async () => {
		// Verify our StrictApiClient test double would fail immediately if `get` were detached
		const detachedGet = mocks.apiClient.get;
		expect(() => detachedGet({ url: "/modeling/subject-domains/tree" })).toThrow(TypeError);

		const treeNode = {
			...makeSubject({ id: "t1", code: "FIN", name: "财务域", nodeType: "SUBJECT_DOMAIN" }),
			depth: 0,
			children: [],
		};
		const leafNode = {
			...makeSubject({ id: "c3", code: "LEAF", name: "分析主题", parentId: "c2", nodeType: "ANALYSIS_SUBJECT" }),
			depth: 2,
			children: [],
		};
		const midNode = {
			...makeSubject({ id: "c2", code: "ORD", name: "订单对象", parentId: "c1", nodeType: "BUSINESS_OBJECT" }),
			depth: 1,
			children: [leafNode],
		};
		const extraLeaves = Array.from({ length: 105 }, (_, idx) => ({
			...makeSubject({
				id: `extra-${idx + 1}`,
				code: `EXTRA_${idx + 1}`,
				name: `扩展主题${idx + 1}`,
				parentId: "c1",
				nodeType: "ANALYSIS_SUBJECT",
			}),
			depth: 1,
			children: [],
		}));
		const rootTree = {
			...makeSubject({ id: "c1", code: "ROOT", name: "根主题域", nodeType: "SUBJECT_DOMAIN" }),
			depth: 0,
			children: [midNode, ...extraLeaves],
		};
		mocks.apiGet.mockResolvedValueOnce([treeNode]).mockResolvedValueOnce([rootTree]);

		const tree = await listSubjectDomainTree({ martId: "mart-1", status: "CURRENT" });
		expect(tree).toEqual([treeNode]);
		expect(mocks.apiGet).toHaveBeenNthCalledWith(1, {
			url: "/modeling/subject-domains/tree",
			params: { martId: "mart-1", status: "CURRENT" },
			_skipErrorToast: true,
		});

		const candidates = await listSubjectDomainParentCandidates("mart-1");
		expect(candidates).toHaveLength(108);
		expect(candidates.slice(0, 3).map((item) => item.id)).toEqual(["c1", "c2", "c3"]);
		expect(candidates.at(-1)?.id).toBe("extra-105");
		expect(mocks.apiGet).toHaveBeenNthCalledWith(2, {
			url: "/modeling/subject-domains/tree",
			params: { martId: "mart-1" },
			_skipErrorToast: true,
		});

		// Cycle-safe flattening
		const cyclicA: any = { ...makeSubject({ id: "cyc-a", code: "CA", name: "CA" }), depth: 0, children: [] };
		const cyclicB: any = { ...makeSubject({ id: "cyc-b", code: "CB", name: "CB", parentId: "cyc-a" }), depth: 1, children: [cyclicA] };
		cyclicA.children.push(cyclicB);
		expect(flattenSubjectDomainTree([cyclicA]).map((item) => item.id)).toEqual(["cyc-a", "cyc-b"]);
	});
});

describe("SubjectDomainForm hierarchy selection", () => {
	it("lets users pick nodeType and parentId filtered to the mart without self/descendants", async () => {
		const rootNode = makeSubject({ id: "n1", code: "FIN_DOMAIN", name: "财务主题域", nodeType: "SUBJECT_DOMAIN" });
		const midNode = makeSubject({ id: "n2", code: "FIN_OBJ", name: "订单对象", parentId: "n1", nodeType: "BUSINESS_OBJECT" });
		mocks.listDataMarts.mockResolvedValue([{ id: "mart-1", code: "FIN_MART", name: "财务集市", status: "CURRENT" }]);
		mocks.apiGet.mockResolvedValue([
			{
				...rootNode,
				depth: 0,
				children: [{ ...midNode, depth: 1, children: [] }],
			},
		]);
		mocks.createSubjectDomain.mockResolvedValue(makeSubject({ id: "n3", code: "FIN_KPI", name: "收入分析" }));
		const onDone = vi.fn().mockResolvedValue(undefined);

		await act(async () => root.render(<SubjectDomainForm canMaintain initial={null} onDone={onDone} />));
		await flush();

		const findControl = (label: string) => {
			const wrapper = [...container.querySelectorAll("label")].find(
				(el) => el.querySelector("span")?.textContent === label,
			)!;
			return wrapper.querySelector("input,select,textarea") as HTMLInputElement | HTMLSelectElement;
		};

		const setInput = async (label: string, value: string) => {
			const el = findControl(label);
			const proto = el.tagName === "SELECT" ? HTMLSelectElement.prototype : HTMLInputElement.prototype;
			await act(async () => {
				Object.getOwnPropertyDescriptor(proto, "value")!.set!.call(el, value);
				el.dispatchEvent(new Event(el.tagName === "SELECT" ? "change" : "input", { bubbles: true }));
			});
		};

		await setInput("主题域编码", "fin_kpi");
		await setInput("主题域名称", "收入分析");
		await setInput("节点层级类型", "BUSINESS_OBJECT");
		await setInput("上级主题", "n1");

		const saveButton = [...container.querySelectorAll("button")].find((btn) => btn.textContent?.includes("新建主题域"))!;
		await act(async () => saveButton.click());
		await flush();

		expect(mocks.createSubjectDomain).toHaveBeenCalledWith(
			expect.objectContaining({
				code: "FIN_KPI",
				name: "收入分析",
				martId: "mart-1",
				parentId: "n1",
				nodeType: "BUSINESS_OBJECT",
			}),
		);
		expect(onDone).toHaveBeenCalledWith("主题域已创建");
	});
});

describe("DataMartForm multi-category selection", () => {
	it("submits multiple selected businessCategoryIds and preserves existing multi-category selections", async () => {
		mocks.listPlanningCatalogDomains.mockResolvedValue([
			{ id: "cat-1", code: "FIN", name: "财务域", parentId: null },
			{ id: "cat-2", code: "SCM", name: "供应链域", parentId: null },
			{ id: "cat-3", code: "HR", name: "人力域", parentId: null },
		]);
		mocks.updateDataMart.mockResolvedValue({});
		const editing: DataMartView = {
			id: "mart-multi",
			code: "EXEC_MART",
			name: "经营分析集市",
			purpose: "跨领域经营分析",
			ownerId: "owner-1",
			businessCategoryIds: ["cat-1", "cat-2"],
			status: "CURRENT",
			revision: 1,
			checksum: "b".repeat(64),
			usageCount: 0,
			createdAt: "2026-12-02T00:00:00Z",
			updatedAt: "2026-12-02T00:00:00Z",
		};
		const onDone = vi.fn().mockResolvedValue(undefined);

		await act(async () =>
			root.render(<DataMartForm canMaintain initial={editing} onDone={onDone} ownerId="owner-1" />),
		);
		await flush();

		const select = container.querySelector('select[aria-label="关联数据域"]') as HTMLSelectElement;
		expect(select.multiple).toBe(true);
		expect(Array.from(select.selectedOptions, (option) => option.value)).toEqual(["cat-1", "cat-2"]);

		// Add cat-3 to multi-selection
		await act(async () => {
			for (const option of Array.from(select.options)) {
				option.selected = ["cat-1", "cat-2", "cat-3"].includes(option.value);
			}
			select.dispatchEvent(new Event("change", { bubbles: true }));
		});

		const saveButton = [...container.querySelectorAll("button")].find((btn) => btn.textContent?.includes("保存数据集市"))!;
		await act(async () => saveButton.click());
		await flush();

		expect(mocks.updateDataMart).toHaveBeenCalledWith(editing, {
			name: editing.name,
			purpose: editing.purpose,
			ownerId: editing.ownerId,
			businessCategoryIds: ["cat-1", "cat-2", "cat-3"],
		});
		expect(onDone).toHaveBeenCalledWith("数据集市已更新");
	});
});

describe("MartSubjectList and PlanningPage hierarchy rendering", () => {
	it("displays hierarchy indentation, node type badges, and parent names in MartSubjectList and PlanningPage", async () => {
		const rootNode = makeSubject({ id: "s1", code: "FIN_DOMAIN", name: "财务主题域", nodeType: "SUBJECT_DOMAIN" });
		const childNode = makeSubject({
			id: "s2",
			code: "ORDER_OBJ",
			name: "订单业务对象",
			parentId: "s1",
			nodeType: "BUSINESS_OBJECT",
		});
		mocks.listSubjectDomains.mockResolvedValue([childNode, rootNode]);
		mocks.apiGet.mockResolvedValue([
			{
				...rootNode,
				depth: 0,
				children: [{ ...childNode, depth: 1, children: [] }],
			},
		]);
		mocks.listDataMarts.mockResolvedValue([
			{
				id: "mart-1",
				code: "FIN_MART",
				name: "财务集市",
				purpose: "财务",
				ownerId: "owner-1",
				businessCategoryIds: ["cat-1"],
				status: "CURRENT",
				revision: 1,
				checksum: "c".repeat(64),
				usageCount: 0,
				createdAt: "2026-12-02T00:00:00Z",
				updatedAt: "2026-12-02T00:00:00Z",
			},
		]);

		await act(async () => root.render(<MartSubjectList canMaintain martId="mart-1" />));
		await flush();

		const listItems = [...container.querySelectorAll(".dmx-mart-subjects__item")];
		expect(listItems).toHaveLength(2);
		expect(listItems[0]?.getAttribute("data-depth")).toBe("0");
		expect(listItems[0]?.textContent).toContain("财务主题域");
		expect(listItems[0]?.textContent).toContain("主题域");
		expect(listItems[1]?.getAttribute("data-depth")).toBe("1");
		expect(listItems[1]?.textContent).toContain("订单业务对象");
		expect(listItems[1]?.textContent).toContain("业务对象");
		expect(listItems[1]?.textContent).toContain("上级：财务主题域");

		await act(async () =>
			root.render(
				<MemoryRouter>
					<PlanningPage
						route={{
							workspace: "planning",
							view: "subjects",
							title: "主题域",
							description: "维护多级主题域。",
						}}
					/>
				</MemoryRouter>,
			),
		);
		await flush();

		expect(container.textContent).toContain("主题域编码");
		expect(container.textContent).toContain("主题域名称");
		expect(container.textContent).toContain("数据集市");
		expect(container.textContent).toContain("财务主题域");
		expect(container.textContent).toContain("订单业务对象");
		expect(container.textContent).toContain("业务对象");
		expect(container.textContent).toContain("上级：财务主题域");
	});
});
