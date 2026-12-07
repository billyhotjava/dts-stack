// Shared fixtures for the master data page tests. Each test file declares the module mocks itself.
import { notifyManager, QueryClient, QueryClientProvider } from "@tanstack/react-query";
import { act } from "react";
import { createRoot, type Root } from "react-dom/client";
import { MemoryRouter, Route, Routes, useLocation } from "react-router";
import { afterEach, beforeEach, expect, vi } from "vitest";
import apiClient from "@/api/apiClient";
import type { ApprovalTicket, BusinessRecordDetail } from "@/api/services/masterDataBusinessService";
import type {
	DefinitionStatus,
	DefinitionVersion,
	ObjectDefinition,
	ObjectDefinitionCatalog,
} from "@/api/services/masterDataDefinitionService";
import { useMenuRouteAccess } from "@/hooks/useMenuRouteAccess";
import MasterDataApprovalsPage from "./MasterDataApprovalsPage";
import MasterDataDirectoryPage from "./MasterDataDirectoryPage";
import MasterDataObjectCreatePage from "./MasterDataObjectCreatePage";
import MasterDataObjectDetailPage from "./MasterDataObjectDetailPage";
import MasterDataObjectEditPage from "./MasterDataObjectEditPage";
import MasterDataObjectsPage from "./MasterDataObjectsPage";
import MasterDataPage from "./MasterDataPage";
import MasterDataRecordsPage from "./MasterDataRecordsPage";
import MasterDataSourcesPage from "./MasterDataSourcesPage";

export const organizations = [
	{ id: "1", parentId: null, code: "INSTITUTE", name: "机构总部", enabled: true },
	{ id: "2", parentId: "1", code: null, name: "第一研究部门", enabled: true },
];
export const people = [
	{
		id: "person-1",
		name: "目录用户",
		personCode: "P001",
		deptCode: null,
		organizationName: "第一研究部门",
		enabled: true,
	},
];
export const domainTree = [
	{
		id: "10000000-0000-0000-0000-000000000001",
		name: "研究所业务",
		code: "INSTITUTE",
		children: [
			{ id: "10000000-0000-0000-0000-000000000002", name: "财务管理域", code: "FINANCE", children: [] },
			{ id: "10000000-0000-0000-0000-000000000003", name: "项目管理域", code: "PROJECT", children: [] },
		],
	},
	{ id: "10000000-0000-0000-0000-000000000004", name: "财务域", code: null, children: [] },
];
export const domainPath = "/master-data/business-domains";
export const projectDomainId = domainTree[0].children[1].id;
export const financeDomainId = domainTree[0].children[0].id;
export const projectObjectsPath = `${domainPath}/${projectDomainId}/objects`;
export const financeObjectsPath = `${domainPath}/${financeDomainId}/objects`;
export const archivePath = `${projectObjectsPath}/PROJECT_ARCHIVE`;
export const projectRecordId = "20000000-0000-0000-0000-000000000001";
export const archiveDefinition: ObjectDefinition = {
	name: "项目档案",
	businessKey: "project_no",
	minimumClassification: "SECRET",
	fields: [
		{ code: "project_no", label: "项目编号", required: true, dataType: "STRING", maxLength: 64, reference: null },
		{ code: "project_model", label: "项目名称", required: true, dataType: "STRING", maxLength: 256, reference: null },
	],
};
export const financeDefinition: ObjectDefinition = {
	name: "成本中心",
	businessKey: "cost_center_code",
	ownerDepartmentField: "cost_owner",
	classificationField: "access_tier",
	minimumClassification: "INTERNAL",
	fields: [
		{
			code: "cost_center_code",
			label: "成本中心编码",
			required: true,
			dataType: "STRING",
			maxLength: 64,
			reference: null,
		},
		{
			code: "accounting_rate",
			label: "核算费率",
			required: true,
			dataType: "DECIMAL",
			maxLength: null,
			reference: null,
		},
		{
			code: "cost_owner",
			label: "核算归口",
			dataType: "STRING",
			required: true,
			maxLength: 64,
			reference: "ORGANIZATION",
		},
		{
			code: "access_tier",
			label: "访问密级",
			dataType: "STRING",
			required: false,
			maxLength: 32,
			reference: null,
			allowedValues: ["INTERNAL", "SECRET"],
		},
	],
};
export const actorId = "signed-in-account";
export const timestamp = "2026-12-07T01:00:00Z";

export function archiveVersion(
	version: number,
	status: DefinitionStatus,
	authorId = "another-account",
): DefinitionVersion {
	return {
		version,
		revision: 1,
		status,
		definition: archiveDefinition,
		authorId,
		reviewerId: null,
		publisherId: null,
		reviewComment: null,
		createdAt: timestamp,
		updatedAt: timestamp,
		submittedAt: null,
		reviewedAt: null,
		publishedAt: null,
	};
}

export const get = vi.mocked(apiClient.get);
export const post = vi.mocked(apiClient.post);
export const put = vi.mocked(apiClient.put);

export const state: {
	archiveCatalog: ObjectDefinitionCatalog;
	archiveRecord: BusinessRecordDetail;
	approvals: ApprovalTicket[];
	location: string;
	host: HTMLDivElement;
} = {} as never;

let root: Root;
let client: QueryClient;

/** Registers the request fixtures and DOM host for every test in the calling file. */
export function setupMasterDataPages() {
	beforeEach(() => {
		(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;
		notifyManager.setNotifyFunction((notify) => {
			act(notify);
		});
		const getComputedStyle = window.getComputedStyle.bind(window);
		vi.spyOn(window, "getComputedStyle").mockImplementation((element) => getComputedStyle(element));
		window.matchMedia = vi.fn((query) => ({
			matches: false,
			media: query,
			onchange: null,
			addListener: vi.fn(),
			removeListener: vi.fn(),
			addEventListener: vi.fn(),
			removeEventListener: vi.fn(),
			dispatchEvent: vi.fn(() => false),
		}));
		get.mockReset();
		post.mockReset();
		put.mockReset();
		state.archiveCatalog = {
			objectCode: "PROJECT_ARCHIVE",
			domainCode: "Domain_Prj",
			currentVersion: null,
			versions: [],
			actorId,
			permissions: { edit: false, review: false, publish: false },
		};
		state.archiveRecord = {
			id: projectRecordId,
			businessKey: "PROJ-001",
			currentVersion: null,
			recordStatus: null,
			actorId,
			versions: [],
		};
		state.approvals = [];
		vi.mocked(useMenuRouteAccess).mockReturnValue((route) => route === "/catalog/search");
		get.mockImplementation(async ({ url }) => {
			switch (url) {
				case domainPath:
					return [
						{
							id: projectDomainId,
							code: "Domain_Prj",
							name: "项目管理域",
							actorId,
							maxDataLevel: "CONFIDENTIAL",
							permissions: state.archiveCatalog.permissions,
							recordPermissions: state.archiveCatalog.permissions,
						},
						{
							id: financeDomainId,
							code: null,
							name: "财务管理域",
							actorId,
							maxDataLevel: "SECRET",
							permissions: { edit: true, review: false, publish: true },
							recordPermissions: { edit: true, review: false, publish: true },
						},
					];
				case projectObjectsPath:
					return [
						{
							objectCode: "PROJECT_ARCHIVE",
							domainCode: "Domain_Prj",
							name: "项目档案",
							currentVersion: state.archiveCatalog.currentVersion,
							definition: state.archiveCatalog.currentVersion == null ? null : archiveDefinition,
						},
					];
				case financeObjectsPath:
					return [
						{
							objectCode: "COST_CENTER",
							domainCode: null,
							name: "成本中心",
							currentVersion: 1,
							definition: financeDefinition,
						},
					];
				case `${financeObjectsPath}/COST_CENTER/records`:
					return { items: [], total: 0, page: 0, size: 10 };
				case `${financeObjectsPath}/COST_CENTER/definition`:
					return { ...state.archiveCatalog, objectCode: "COST_CENTER", domainCode: null, permissions: { edit: true } };
				case `${archivePath}/records`:
					return {
						items: state.archiveRecord.versions.length
							? [
									{
										id: projectRecordId,
										businessKey: state.archiveRecord.businessKey,
										classification: "SECRET",
										currentVersion: state.archiveRecord.currentVersion,
										recordStatus: state.archiveRecord.recordStatus,
										workflowVersion: state.archiveRecord.versions[0].version,
										workflowStatus: state.archiveRecord.versions[0].status,
									},
								]
							: [],
						total: state.archiveRecord.versions.length ? 1 : 0,
						page: 0,
						size: 10,
					};
				case `${archivePath}/records/${projectRecordId}`:
					return state.archiveRecord;
				case `${archivePath}/definition`:
					return state.archiveCatalog;
				case "/master-data/organizations":
					return organizations;
				case "/master-data/people":
					return { items: people, total: 26 };
				case "/catalog/domains/tree":
					return domainTree;
				case "/infra/data-source-selections":
					return { items: [] };
				case `${domainPath}/approvals`:
					return state.approvals;
				default:
					throw new Error(`Unexpected request: ${url}`);
			}
		});
		state.host = document.createElement("div");
		document.body.appendChild(state.host);
		root = createRoot(state.host);
		client = new QueryClient();
	});

	afterEach(async () => {
		await act(async () => root.unmount());
		client.clear();
		state.host.remove();
		notifyManager.setNotifyFunction((notify) => notify());
		vi.restoreAllMocks();
	});
}

function LocationProbe() {
	const location = useLocation();
	state.location = `${location.pathname}${location.search}`;
	return null;
}

const base = "/governance/master-data";

export async function render(path = base) {
	await act(async () => {
		root.render(
			<MemoryRouter initialEntries={[path]}>
				<QueryClientProvider client={client}>
					<LocationProbe />
					<Routes>
						<Route path={base} element={<MasterDataPage />} />
						<Route path={`${base}/records`} element={<MasterDataRecordsPage />} />
						<Route path={`${base}/objects`} element={<MasterDataObjectsPage />} />
						<Route path={`${base}/objects/new`} element={<MasterDataObjectCreatePage />} />
						<Route path={`${base}/objects/:domainId/:objectCode`} element={<MasterDataObjectDetailPage />} />
						<Route path={`${base}/objects/:domainId/:objectCode/edit`} element={<MasterDataObjectEditPage />} />
						<Route path={`${base}/approvals`} element={<MasterDataApprovalsPage />} />
						<Route path={`${base}/directory`} element={<MasterDataDirectoryPage />} />
						<Route path={`${base}/sources`} element={<MasterDataSourcesPage />} />
					</Routes>
				</QueryClientProvider>
			</MemoryRouter>,
		);
	});
}

export async function waitForText(text: string) {
	await vi.waitFor(
		async () => {
			await act(async () => {});
			expect(state.host.textContent).toContain(text);
		},
		{ timeout: 5000 },
	);
}

export async function click(selector: string) {
	const element = state.host.querySelector<HTMLElement>(selector);
	expect(element).not.toBeNull();
	await act(async () => element?.click());
}

export function buttonNamed(name: string, container: ParentNode = document.body) {
	return Array.from(container.querySelectorAll("button")).find(
		(button) => button.textContent?.replace(/\s+/g, "") === name,
	);
}

/** Waits until the named button is enabled and clicks it. */
export async function press(name: string, container: ParentNode = document.body) {
	const button = await vi.waitFor(
		() => {
			const candidate = buttonNamed(name, container);
			expect(candidate).toBeDefined();
			expect(candidate?.disabled).toBe(false);
			return candidate;
		},
		{ timeout: 5000 },
	);
	await act(async () => button?.click());
}

export async function waitForLocation(location: string) {
	await vi.waitFor(() => expect(state.location).toBe(location), { timeout: 5000 });
}

export const typeInto = async (input: HTMLInputElement | HTMLTextAreaElement, value: string) => {
	await act(async () => {
		const prototype = input instanceof HTMLTextAreaElement ? HTMLTextAreaElement.prototype : HTMLInputElement.prototype;
		Object.getOwnPropertyDescriptor(prototype, "value")?.set?.call(input, value);
		input.dispatchEvent(new Event("input", { bubbles: true }));
	});
};

export type { DefinitionStatus, DefinitionVersion, ObjectDefinition };
