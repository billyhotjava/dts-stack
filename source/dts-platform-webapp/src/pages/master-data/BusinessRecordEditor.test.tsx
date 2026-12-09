// @vitest-environment jsdom
import { notifyManager, QueryClient, QueryClientProvider } from "@tanstack/react-query";
import { act } from "react";
import { createRoot } from "react-dom/client";
import { expect, it, vi } from "vitest";
import apiClient from "@/api/apiClient";
import type { ObjectDefinition } from "@/api/services/masterDataDefinitionService";
import { BusinessRecordEditor } from "./BusinessRecordEditor";

vi.mock("@/api/apiClient", () => ({ default: { get: vi.fn() } }));

it("loads only reference candidates and can reach a later page after the field filters the first page", async () => {
	const get = vi.mocked(apiClient.get);
	get.mockImplementation(async ({ url, params }) => {
		if (url === "/master-data/organizations") {
			return [{ code: "ORG-REF", name: "可引用部门", enabled: true }];
		}
		return params?.page === 0
			? { items: [{ personCode: "P-OTHER", name: "其他人员", enabled: true }], total: 51 }
			: { items: [{ personCode: "P-REF", name: "可引用人员", enabled: true }], total: 51 };
	});
	vi.stubGlobal("IS_REACT_ACT_ENVIRONMENT", true);
	vi.stubGlobal(
		"matchMedia",
		vi.fn(() => ({ matches: false, addListener: vi.fn(), removeListener: vi.fn() })),
	);
	notifyManager.setNotifyFunction((notify) => act(notify));
	const client = new QueryClient();
	const host = document.body.appendChild(document.createElement("div"));
	const root = createRoot(host);
	try {
		await act(async () =>
			root.render(
				<QueryClientProvider client={client}>
					<BusinessRecordEditor
						definition={{
							name: "引用测试",
							businessKey: "item_code",
							minimumClassification: "INTERNAL",
							fields: [
								{
									code: "owner",
									label: "归口部门",
									required: true,
									dataType: "STRING",
									maxLength: 64,
									reference: "ORGANIZATION",
								},
								{
									code: "staff",
									label: "责任人员",
									required: true,
									dataType: "STRING",
									maxLength: 64,
									reference: "PERSON",
									allowedValues: ["P-REF"],
								},
							],
						}}
						classificationOptions={[]}
						lockedKey={false}
						busy={false}
						queryKey={["test-record"]}
						onSave={vi.fn()}
						onCancel={vi.fn()}
					/>
				</QueryClientProvider>,
			),
		);
		for (const id of ["values_owner", "values_staff"]) {
			const input = host.querySelector(`#${id}`);
			expect(input).not.toBeNull();
			await act(async () => {
				input?.dispatchEvent(new MouseEvent("mousedown", { bubbles: true }));
			});
		}
		await vi.waitFor(() => {
			expect(get).toHaveBeenCalledWith(
				expect.objectContaining({ url: "/master-data/organizations", params: { referenceOnly: true } }),
			);
			expect(get).toHaveBeenCalledWith(
				expect.objectContaining({
					url: "/master-data/people",
					params: expect.objectContaining({ referenceOnly: true, page: 0 }),
				}),
			);
		});
		const loadMore = await vi.waitFor(() => {
			const button = Array.from(document.body.querySelectorAll("button")).find(
				(item) => item.textContent === "加载更多人员",
			);
			expect(button).toBeDefined();
			return button;
		});
		await act(async () => loadMore?.click());
		await vi.waitFor(() => {
			expect(get).toHaveBeenCalledWith(
				expect.objectContaining({
					url: "/master-data/people",
					params: expect.objectContaining({ referenceOnly: true, page: 1 }),
				}),
			);
			expect(document.body.textContent).toContain("可引用人员（P-REF）");
			expect(document.body.textContent).not.toContain("其他人员（P-OTHER）");
		});
	} finally {
		await act(async () => root.unmount());
		client.clear();
		host.remove();
		notifyManager.setNotifyFunction((notify) => notify());
		vi.unstubAllGlobals();
	}
});

const numberedDefinition: ObjectDefinition = {
	name: "业务台账",
	businessKey: "item_code",
	codeRule: { prefix: "WL-", serialWidth: 6 },
	fields: [
		{ code: "item_code", label: "台账编码", required: true, dataType: "STRING", maxLength: 24, reference: null },
	],
};

it.each([
	{ label: "automatic create", codeRule: numberedDefinition.codeRule, lockedKey: false, omit: true },
	{ label: "automatic revision", codeRule: numberedDefinition.codeRule, lockedKey: true, omit: false },
	{ label: "manual create", codeRule: null, lockedKey: false, omit: false },
])("submits the expected business key for $label", async ({ codeRule, lockedKey, omit }) => {
	vi.stubGlobal("IS_REACT_ACT_ENVIRONMENT", true);
	vi.stubGlobal(
		"matchMedia",
		vi.fn(() => ({ matches: false, addListener: vi.fn(), removeListener: vi.fn() })),
	);
	const host = document.body.appendChild(document.createElement("div"));
	const root = createRoot(host);
	const save = vi.fn();
	try {
		await act(async () =>
			root.render(
				<BusinessRecordEditor
					definition={{ ...numberedDefinition, codeRule }}
					initialValues={{ classification: "INTERNAL", values: { item_code: "WL-000007" } }}
					classificationOptions={[{ value: "INTERNAL", label: "内部" }]}
					lockedKey={lockedKey}
					busy={false}
					queryKey={["numbered-record"]}
					onSave={save}
					onCancel={vi.fn()}
				/>,
			),
		);
		const input = host.querySelector<HTMLInputElement>("#values_item_code");
		if (omit) {
			expect(input).toBeNull();
			expect(host.textContent).toContain("保存草稿后自动生成");
		} else {
			expect(input?.readOnly).toBe(lockedKey);
			expect(input?.value).toBe("WL-000007");
		}
		await act(async () => host.querySelector<HTMLButtonElement>('button[type="submit"]')?.click());
		await vi.waitFor(() =>
			expect(save).toHaveBeenCalledExactlyOnceWith({
				classification: "INTERNAL",
				values: omit ? {} : { item_code: "WL-000007" },
			}),
		);
	} finally {
		await act(async () => root.unmount());
		host.remove();
		vi.unstubAllGlobals();
	}
});
