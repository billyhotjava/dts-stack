// @vitest-environment jsdom
import { Form } from "antd";
import type { FormInstance } from "antd/es/form";
import { AxiosError, AxiosHeaders } from "axios";
import { act } from "react";
import { createRoot, type Root } from "react-dom/client";
import { afterEach, beforeAll, beforeEach, expect, it, vi } from "vitest";
import type { ModelIngestionTarget } from "@/api/modelIngestionTargetApi";
import type { ModelSpecView } from "@/features/modeling/contracts/modelSpecV2Contract";
import type { AccessPlanFormValues } from "./accessPlan.types";
import { ModelTargetBindingPicker } from "./ModelTargetBindingPicker";

const api = vi.hoisted(() => ({ list: vi.fn(), target: vi.fn() }));
vi.mock("@/api/modelIngestionTargetApi", () => ({
	getModelIngestionTarget: api.target,
	listModelIngestionCandidates: api.list,
}));

const model = (id: string, patch: Partial<ModelSpecView> = {}): ModelSpecView =>
	({
		id,
		name: "贴源表_" + id,
		modelType: "SOURCE",
		layer: "ODS",
		status: "DRAFT",
		revision: 1,
		createdAt: "2026-11-05T01:00:00Z",
		updatedAt: "2026-11-05T01:00:00Z",
		fields: [{ name: "patent_name", displayName: "专利名称" }],
		...patch,
	}) as unknown as ModelSpecView;

const oldTarget: ModelIngestionTarget = {
	schemaVersion: 1,
	modelSpecId: "old-model",
	modelRevision: 2,
	modelChecksum: "saved-model-checksum",
	implementationRevision: 3,
	implementationChecksum: "saved-implementation-checksum",
	environment: "test",
	candidateId: "saved-candidate",
	runGroupId: "saved-run",
	dataSourceId: "saved-data-source",
	databaseName: "biadmin",
	schemaName: "ods",
	tableName: "patent_register",
	columns: [{ name: "patent_name", dataType: "varchar(500)", nullable: true, primaryKey: false }],
};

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
	api.target.mockReset();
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
	initial?: ModelIngestionTarget,
	props: Pick<Parameters<typeof ModelTargetBindingPicker>[0], "onBound" | "onLabelsChange"> = {},
) {
	function Harness() {
		const [instance] = Form.useForm<AccessPlanFormValues>();
		form = instance;
		return (
			<Form form={instance} initialValues={{ modelTarget: initial, targetDataSourceId: initial?.dataSourceId }}>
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

async function chooseModel(name: string) {
	const options = await openOptions();
	const option = options.find((item) => item.textContent?.includes(name));
	expect(option, "Expected an option containing " + name).toBeDefined();
	await act(async () => option?.click());
}

it("omits archived and non-source models while labeling the status of available models", async () => {
	api.list.mockResolvedValue([
		model("draft", { name: "当前草稿" }),
		model("published", { name: "当前发布", status: "PUBLISHED" }),
		model("archived", { name: "已归档旧表", status: "ARCHIVED" }),
		model("fact", { name: "明细表", modelType: "FACT" }),
	]);
	await renderPicker();
	const options = await openOptions();
	expect(options.map((item) => item.textContent)).toEqual(["当前草稿 · r1 · 草稿", "当前发布 · r1 · 已发布"]);
	expect(api.list).toHaveBeenCalledOnce();
	expect(api.target).not.toHaveBeenCalled();
});

it("distinguishes same-name revisions by update time and uses identifiers only for identical labels", async () => {
	api.list.mockResolvedValue([
		model("first", { name: "专利登记", updatedAt: "2026-11-05T01:00:00Z" }),
		model("second", { name: "专利登记", updatedAt: "2026-11-05T01:00:00Z" }),
		model("third", { name: "专利登记", updatedAt: "2026-11-06T01:00:00Z" }),
	]);
	await renderPicker();
	const labels = (await openOptions()).map((item) => item.textContent || "");
	expect(new Set(labels).size).toBe(3);
	for (const label of labels) expect(label).toContain("更新于");
	expect(labels[0]).toContain("标识 first");
	expect(labels[1]).toContain("标识 second");
	expect(labels[2]).not.toContain("标识");
});

it("retains a disabled archived current option, field labels and the saved binding pins", async () => {
	const onLabelsChange = vi.fn();
	api.list.mockResolvedValue([
		model(oldTarget.modelSpecId, { name: "旧专利模型", status: "ARCHIVED", revision: 9 }),
		model("new"),
	]);
	await renderPicker(oldTarget, { onLabelsChange });
	expect(container.textContent).toContain("当前关联的模型已归档");
	expect(container.textContent).toContain("改好之前不能保存");
	expect(form.getFieldValue("modelTargetArchived")).toBe(true);
	expect(container.textContent).toContain("旧专利模型 · r2 · 已归档（当前绑定）");
	expect(onLabelsChange).toHaveBeenLastCalledWith({ patent_name: "专利名称" });
	const archived = (await openOptions()).find((item) => item.textContent?.includes("旧专利模型"));
	expect(archived).toBeDefined();
	expect(archived?.classList.contains("ant-select-item-option-disabled")).toBe(true);
	expect(container.querySelector<HTMLInputElement>("input[role=combobox]")?.disabled).toBe(false);
	await act(async () => archived?.click());
	expect(api.target).not.toHaveBeenCalled();
	expect(form.getFieldValue("modelTarget")).toEqual(oldTarget);
});

it("uses the saved physical table for a missing binding without claiming it was archived", async () => {
	await renderPicker(oldTarget);
	expect(container.textContent).toContain("ods.patent_register · r2 · 当前绑定（模型信息不可读取）");
	expect(container.textContent).toContain("当前绑定的模型不在可见列表中");
	expect(container.textContent).not.toContain("已归档");
	const options = await openOptions();
	expect(options).toHaveLength(1);
	expect(options[0].classList.contains("ant-select-item-option-disabled")).toBe(true);
	expect(form.getFieldValue("modelTarget")).toEqual(oldTarget);
	expect(api.target).not.toHaveBeenCalled();
});

it("keeps a failed list distinct from a missing model and retries without replacing the binding", async () => {
	api.list.mockRejectedValueOnce(new Error("offline")).mockResolvedValueOnce([model(oldTarget.modelSpecId)]);
	await renderPicker(oldTarget);
	expect(container.textContent).toContain("模型列表读取失败，当前绑定保持不变，请重试");
	expect(container.textContent).not.toContain("当前绑定的模型不在可见列表中");
	expect(container.textContent).not.toContain("已归档");
	const retry = Array.from(container.querySelectorAll("button")).find((button) => button.textContent === "重试列表");
	expect(retry).toBeDefined();
	await act(async () => retry?.click());
	expect(api.list).toHaveBeenCalledTimes(2);
	expect(container.textContent).not.toContain("模型列表读取失败");
	expect(form.getFieldValue("modelTarget")).toEqual(oldTarget);
	expect(api.target).not.toHaveBeenCalled();
});

it.each<[string, number, string]>([
	["MODEL_INGESTION_TARGET_NOT_MATERIALIZED", 409, "该模型还没有可用的贴源表构建记录"],
	["MODEL_INGESTION_TARGET_FORBIDDEN", 403, "只能关联本部门的模型表"],
])("explains %s from an Axios response and preserves the previous binding", async (code, status, message) => {
	const onBound = vi.fn();
	api.list.mockResolvedValue([model(oldTarget.modelSpecId), model("new", { name: "新专利模型" })]);
	api.target.mockRejectedValue(
		new AxiosError("Request failed", AxiosError.ERR_BAD_REQUEST, undefined, undefined, {
			data: { errorCode: code },
			status,
			statusText: "Request rejected",
			headers: {},
			config: { headers: new AxiosHeaders() },
		}),
	);
	await renderPicker(oldTarget, { onBound });
	await chooseModel("新专利模型");
	expect(container.textContent).toContain(message);
	expect(container.textContent).not.toContain("Request failed");
	expect(api.target).toHaveBeenCalledExactlyOnceWith("new", "test");
	expect(form.getFieldValue("modelTarget")).toEqual(oldTarget);
	expect(form.getFieldValue("targetDataSourceId")).toBe(oldTarget.dataSourceId);
	expect(onBound).not.toHaveBeenCalled();
});

it("updates the form and bound callback only after resolving the newly selected target", async () => {
	const next: ModelIngestionTarget = {
		...oldTarget,
		modelSpecId: "new",
		modelRevision: 1,
		modelChecksum: "new-checksum",
		dataSourceId: "new-data-source",
		tableName: "patent_current",
	};
	let resolveTarget!: (value: ModelIngestionTarget) => void;
	api.target.mockReturnValue(
		new Promise<ModelIngestionTarget>((resolve) => {
			resolveTarget = resolve;
		}),
	);
	api.list.mockResolvedValue([model(oldTarget.modelSpecId), model("new", { name: "新专利模型" })]);
	const onBound = vi.fn();
	await renderPicker(oldTarget, { onBound });
	await chooseModel("新专利模型");
	expect(form.getFieldValue("modelTarget")).toEqual(oldTarget);
	expect(onBound).not.toHaveBeenCalled();
	await act(async () => resolveTarget(next));
	expect(form.getFieldValue("modelTarget")).toEqual(next);
	expect(form.getFieldValue("targetDataSourceId")).toBe("new-data-source");
	expect(form.getFieldValue("fileTargetTable")).toBe("ods.patent_current");
	expect(form.getFieldValue("fileLandingMode")).toBe("create_new");
	expect(form.getFieldValue("fileRecreateConfirmed")).toBe(false);
	expect(form.getFieldValue("tableSelectionMode")).toBe("manual");
	expect(form.getFieldValue("syncMode")).toBe("full_refresh");
	expect(onBound).toHaveBeenCalledExactlyOnceWith(next, { patent_name: "专利名称" });
});

it("shows the current model revision without silently changing a saved older target revision", async () => {
	api.list.mockResolvedValue([model(oldTarget.modelSpecId, { name: "现有专利模型", revision: 5 })]);
	await renderPicker(oldTarget);
	expect(container.textContent).toContain("现有专利模型 · 写入 r2 · 当前定义 r5 · 草稿");
	expect(container.textContent).toContain("写入 biadmin.ods.patent_register（r2）");
	expect(form.getFieldValue("modelTarget")).toEqual(oldTarget);
	expect(api.target).not.toHaveBeenCalled();
});

it("lifts the save block once an archived binding is rebound to an available model", async () => {
	api.list.mockResolvedValue([
		model(oldTarget.modelSpecId, { name: "旧专利模型", status: "ARCHIVED" }),
		model("new", { name: "新专利模型" }),
	]);
	api.target.mockResolvedValue({ ...oldTarget, modelSpecId: "new", tableName: "patent_current" });
	await renderPicker(oldTarget);
	expect(form.getFieldValue("modelTargetArchived")).toBe(true);
	await chooseModel("新专利模型");
	expect(form.getFieldValue("modelTarget")?.modelSpecId).toBe("new");
	expect(form.getFieldValue("modelTargetArchived")).toBe(false);
	expect(container.textContent).not.toContain("已归档（当前绑定）");
});

it("lets a database or API task clear its binding, which also lifts the archived block", async () => {
	const onLabelsChange = vi.fn();
	api.list.mockResolvedValue([model(oldTarget.modelSpecId, { name: "旧专利模型", status: "ARCHIVED" })]);
	await renderPicker(oldTarget, { onLabelsChange });
	const clear = container.querySelector(".ant-select-clear");
	expect(clear).not.toBeNull();
	await act(async () => clear?.dispatchEvent(new MouseEvent("mousedown", { bubbles: true })));
	await act(async () => clear?.dispatchEvent(new MouseEvent("click", { bubbles: true })));
	expect(form.getFieldValue("modelTarget")).toBeUndefined();
	expect(form.getFieldValue("modelTargetArchived")).toBe(false);
	expect(onLabelsChange).toHaveBeenLastCalledWith({});
	expect(api.target).not.toHaveBeenCalled();
});

it("shows the deployed write version separately from a newer model draft and preserves the saved pins", async () => {
	api.list.mockResolvedValue([model(oldTarget.modelSpecId, { name: "专利登记", revision: 5 })]);
	await renderPicker(oldTarget);
	expect(container.textContent).toContain("专利登记 · 写入 r2 · 当前定义 r5 · 草稿");
	expect(container.textContent).toContain("当前模型定义为 r5，本任务继续写入已部署的 r2");
	expect(form.getFieldValue("modelTarget")).toEqual(oldTarget);
	expect(form.getFieldValue("modelTargetArchived")).toBeFalsy();
	expect(api.target).not.toHaveBeenCalled();
});

it("keeps the deployed version returned by the server when selecting a model with a newer draft", async () => {
	api.list.mockResolvedValue([model(oldTarget.modelSpecId, { name: "专利登记", revision: 5 })]);
	api.target.mockResolvedValue(oldTarget);
	await renderPicker();
	await chooseModel("专利登记");
	expect(form.getFieldValue("modelTarget")).toEqual(oldTarget);
	expect(container.textContent).toContain("当前模型定义为 r5，本任务继续写入已部署的 r2");
	expect(container.textContent).toContain("写入 biadmin.ods.patent_register（r2）");
});
