// @vitest-environment jsdom
import { Form } from "antd";
import type { FormInstance } from "antd/es/form";
import { act } from "react";
import { createRoot, type Root } from "react-dom/client";
import { afterEach, beforeAll, beforeEach, expect, it, vi } from "vitest";
import type { OdsTemplate, OdsTemplateRef } from "@/api/odsTemplateApi";
import type { AccessPlanFormValues } from "./accessPlan.types";
import { ModelTargetBindingPicker, OdsTemplateBindingPicker } from "./ModelTargetBindingPicker";

const api = vi.hoisted(() => ({ list: vi.fn(), get: vi.fn() }));
vi.mock("@/api/odsTemplateApi", async (importOriginal) => {
	const actual = await importOriginal<typeof import("@/api/odsTemplateApi")>();
	return {
		...actual,
		listOdsTemplates: api.list,
		getOdsTemplate: api.get,
	};
});

const template = (id: string, patch: Partial<OdsTemplate> = {}): OdsTemplate => ({
	id,
	code: `ods_${id}`,
	packageKey: "finance",
	schemaName: "public",
	tableName: `ods_${id}`,
	displayName: `贴源模板_${id}`,
	description: "测试模板",
	domainId: "domain-1",
	revision: 2,
	columns: [
		{ name: "patent_name", label: "专利名称", dataType: "varchar(500)", nullable: true, primaryKey: false },
		{ name: "_dts_task_id", label: "任务号", dataType: "bigint", nullable: true, primaryKey: false },
	],
	updatedAt: "2026-11-22T01:00:00Z",
	...patch,
});

let container: HTMLDivElement;
let root: Root;
let form: FormInstance<AccessPlanFormValues>;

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
	api.list.mockReset().mockResolvedValue([]);
	api.get.mockReset();
	container = document.createElement("div");
	document.body.appendChild(container);
	root = createRoot(container);
});

afterEach(async () => {
	await act(async () => root.unmount());
	container.remove();
	document.body.innerHTML = "";
});

async function renderPicker(
	initialRef?: OdsTemplateRef,
	props: Pick<Parameters<typeof OdsTemplateBindingPicker>[0], "onTemplateSelected" | "initialTemplateId"> = {},
) {
	function Harness() {
		const [instance] = Form.useForm<AccessPlanFormValues>();
		form = instance;
		return (
			<Form form={instance} initialValues={{ odsTemplateRef: initialRef }}>
				<ModelTargetBindingPicker form={instance} {...props} />
			</Form>
		);
	}
	await act(async () => root.render(<Harness />));
}

async function openOptions() {
	const selector = container.querySelector(".ant-select-selector");
	expect(selector).not.toBeNull();
	await act(async () => selector?.dispatchEvent(new MouseEvent("mousedown", { bubbles: true })));
	return Array.from(document.querySelectorAll<HTMLElement>(".ant-select-item-option"));
}

async function chooseOption(text: string) {
	const options = await openOptions();
	const option = options.find((item) => item.textContent?.includes(text));
	expect(option, "Expected an option containing " + text).toBeDefined();
	await act(async () => option?.click());
}

it("loads ODS templates and populates odsTemplateRef and fileTargetTable without writing modelTarget", async () => {
	const tpl = template("budget", { displayName: "项目预算", revision: 3 });
	api.list.mockResolvedValue([tpl]);
	const onTemplateSelected = vi.fn();

	await renderPicker(undefined, { onTemplateSelected });
	await chooseOption("项目预算");

	expect(form.getFieldValue("odsTemplateRef")).toEqual({
		templateId: "budget",
		templateCode: "ods_budget",
		tableName: "public.ods_budget",
		revision: 3,
	});
	expect(form.getFieldValue("fileTargetTable")).toBe("public.ods_budget");
	expect(form.getFieldValue("modelTarget")).toBeUndefined();
	expect(onTemplateSelected).toHaveBeenCalledExactlyOnceWith(tpl);
});

it("fetches template detail when list entry omits columns", async () => {
	const summary = template("patent", { displayName: "专利登记", columns: [] });
	const detail = template("patent", { displayName: "专利登记", revision: 4 });
	api.list.mockResolvedValue([summary]);
	api.get.mockResolvedValue(detail);
	const onTemplateSelected = vi.fn();

	await renderPicker(undefined, { onTemplateSelected });
	await chooseOption("专利登记");

	expect(api.get).toHaveBeenCalledWith("patent");
	expect(form.getFieldValue("odsTemplateRef")?.revision).toBe(4);
	expect(onTemplateSelected).toHaveBeenCalledWith(detail);
});

it("shows non-blocking retry warning when template list fails", async () => {
	api.list.mockRejectedValueOnce(new Error("offline")).mockResolvedValueOnce([template("budget")]);
	await renderPicker();
	expect(container.textContent).toContain("ODS 模板列表暂不可用，不影响直接填写目标表名并保存");
	const retry = Array.from(container.querySelectorAll("button")).find((button) => button.textContent === "重试列表");
	expect(retry).toBeDefined();
	await act(async () => retry?.click());
	expect(api.list).toHaveBeenCalledTimes(2);
	expect(container.textContent).not.toContain("ODS 模板列表暂不可用");
});

it("highlights when a newer template revision is available for a saved reference", async () => {
	api.list.mockResolvedValue([template("budget", { revision: 5 })]);
	await renderPicker({
		templateId: "budget",
		templateCode: "ods_budget",
		tableName: "public.ods_budget",
		revision: 2,
	});
	expect(container.textContent).toContain("最新模板 V5");
	expect(container.textContent).toContain("V2");
});

it("auto-selects a deep-linked initialTemplateId from Data Modeling", async () => {
	const tpl = template("contract", { displayName: "科研合同" });
	api.list.mockResolvedValue([tpl]);
	const onTemplateSelected = vi.fn();
	await renderPicker(undefined, { initialTemplateId: "contract", onTemplateSelected });
	expect(form.getFieldValue("odsTemplateRef")?.templateId).toBe("contract");
	expect(form.getFieldValue("fileTargetTable")).toBe("public.ods_contract");
	expect(onTemplateSelected).toHaveBeenCalledWith(tpl);
});
