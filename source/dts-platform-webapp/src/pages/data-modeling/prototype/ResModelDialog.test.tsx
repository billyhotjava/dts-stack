// @vitest-environment jsdom
import { QueryClient, QueryClientProvider } from "@tanstack/react-query";
import { act } from "react";
import { createRoot, type Root } from "react-dom/client";
import { afterEach, beforeAll, beforeEach, expect, it, vi } from "vitest";
import type { CatalogDomain } from "@/api/services/catalogDomainService";
import { ResModelDialog } from "./ResModelDialog";

const mocks = vi.hoisted(() => ({ post: vi.fn(), selections: vi.fn(), onCreated: vi.fn() }));
vi.mock("@/api/apiClient", () => ({ default: { post: mocks.post } }));
vi.mock("@/api/services/dataSourcesService", () => ({ default: { selections: mocks.selections } }));
vi.mock("@/store/userStore", () => ({ useUserInfo: () => ({ id: "user" }) }));

let root: Root;
const authorization = {
	canModel: true,
	canReleaseModels: false,
	canSelectDepartment: true,
	departmentCode: "",
	departments: [{ name: "新能源所", code: "NEW" }],
};

beforeAll(() => {
	(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;
	window.matchMedia = vi.fn().mockReturnValue({ matches: false, addListener() {}, removeListener() {} });
});
beforeEach(() => {
	vi.clearAllMocks();
	root = createRoot(document.body.appendChild(document.createElement("div")));
	mocks.selections.mockResolvedValue({
		defaultDataSourceId: "disabled",
		items: [
			{ id: "disabled", name: "禁用数仓", type: "POSTGRES", selectable: false },
			{ id: "mysql", name: "MySQL", type: "MYSQL" },
			{ id: "pg", name: "目标数仓", type: "POSTGRESQL" },
		],
	});
});

afterEach(async () => {
	await act(async () => root.unmount());
	document.body.innerHTML = "";
});

async function openDialog(domains: CatalogDomain[] = []) {
	await act(async () =>
		root.render(
			<QueryClientProvider client={new QueryClient()}>
				<ResModelDialog
					authorization={authorization}
					domains={domains}
					onCancel={vi.fn()}
					onCreated={mocks.onCreated}
				/>
			</QueryClientProvider>,
		),
	);
	await act(async () => new Promise<void>((resolve) => setTimeout(resolve, 0)));
}

function fill(id: string, value: string) {
	const input = document.getElementById(id);
	Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, "value")?.set?.call(input, value);
	input?.dispatchEvent(new Event("input", { bubbles: true }));
}

async function submit() {
	const button = document.querySelector<HTMLButtonElement>(".ant-modal-footer .ant-btn-primary");
	await act(async () => button?.click());
}

it("associates an existing table in an empty catalog using the selected department and an eligible PostgreSQL target", async () => {
	await openDialog();
	expect(mocks.selections).toHaveBeenCalledWith({ capability: "DBT_TARGET" });
	expect(document.body.textContent).toContain("首次保存时自动创建");
	await act(async () => fill("name", " 海上风机 "));
	await submit();
	expect(mocks.post).toHaveBeenCalledWith(
		expect.objectContaining({
			url: "/modeling/res-models",
			data: {
				departmentCode: "NEW",
				name: "海上风机",
				targetDataSourceId: "pg",
				targetTable: "public.ods_wind_res_series",
				createTable: false,
			},
		}),
	);
	expect(mocks.onCreated).toHaveBeenCalledOnce();
});

it("validates a new table name, retains the form on conflict, and allows a corrected submission", async () => {
	await openDialog([{ code: "D1", id: "domain", name: "风电" }]);
	await act(async () => {
		fill("name", "机组仿真");
		document.querySelectorAll<HTMLInputElement>('input[type="radio"]')[1].click();
		fill("targetTable", "PUBLIC.invalid");
	});
	await submit();
	expect(mocks.post).not.toHaveBeenCalled();
	expect(document.body.textContent).toContain("模式名.表名");
	mocks.post.mockRejectedValueOnce({ response: { status: 409 } });
	await act(async () => fill("targetTable", "public.already_used"));
	await submit();
	expect(mocks.onCreated).not.toHaveBeenCalled();
	expect(document.body.textContent).toContain("未被占用");
	await act(async () => fill("targetTable", "public.ods_second"));
	await submit();
	expect(mocks.post).toHaveBeenLastCalledWith(
		expect.objectContaining({
			data: expect.objectContaining({
				name: "机组仿真",
				domainId: "domain",
				createTable: true,
				targetTable: "public.ods_second",
			}),
		}),
	);
	expect(mocks.onCreated).toHaveBeenCalledOnce();
});

it("distinguishes a failed target lookup from an empty target list and blocks submission", async () => {
	mocks.selections.mockRejectedValueOnce(new Error("timeout"));
	await openDialog();
	expect(document.body.textContent).toContain("目标数据源加载失败");
	expect(document.body.textContent).not.toContain("没有可用的 PostgreSQL");
	await submit();
	expect(mocks.post).not.toHaveBeenCalled();
});
