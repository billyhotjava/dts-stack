// @vitest-environment jsdom
import { act } from "react";
import { createRoot } from "react-dom/client";
import { afterEach, beforeEach, expect, it, vi } from "vitest";
import type { ObjectDefinition } from "@/api/services/masterDataDefinitionService";
import { codeRuleValidationMessage } from "./objectCodeRule";
import { ObjectDefinitionEditor } from "./ObjectDefinitionEditor";

const definition: ObjectDefinition = {
	name: "编号对象",
	businessKey: "item_code",
	ownerDepartmentField: "owner",
	codeRule: { prefix: "wl-", serialWidth: 6 },
	fields: [
		{ code: "item_code", label: "编码", dataType: "STRING", required: true, maxLength: 24, reference: null },
		{ code: "owner", label: "归口部门", dataType: "STRING", required: true, maxLength: 64, reference: "ORGANIZATION" },
	],
};

beforeEach(() => {
	vi.stubGlobal("IS_REACT_ACT_ENVIRONMENT", true);
	vi.stubGlobal(
		"matchMedia",
		vi.fn(() => ({ matches: false, addListener: vi.fn(), removeListener: vi.fn() })),
	);
});

afterEach(() => vi.unstubAllGlobals());

it.each([
	{ name: "draft", locked: undefined, expected: { prefix: "WL-", serialWidth: 6 } },
	{
		name: "published automatic",
		locked: { prefix: "FIXED-", serialWidth: 4 },
		expected: { prefix: "FIXED-", serialWidth: 4 },
	},
	{ name: "published manual", locked: null, expected: null },
])(
	"shows the first-code example and preserves the numbering mode for a $name definition",
	async ({ locked, expected }) => {
		const host = document.body.appendChild(document.createElement("div"));
		const root = createRoot(host);
		const save = vi.fn();
		try {
			await act(async () =>
				root.render(
					<ObjectDefinitionEditor
						definition={definition}
						lockedCodeRule={locked}
						saving={false}
						onSave={save}
						onCancel={vi.fn()}
					/>,
				),
			);
			expect(host.querySelector<HTMLButtonElement>("#automaticCode")?.disabled).toBe(locked !== undefined);
			if (expected) {
				expect(host.textContent).toContain(expected.prefix + "1".padStart(expected.serialWidth, "0"));
				expect(host.querySelector<HTMLInputElement>("#codeRule_prefix")?.disabled).toBe(locked !== undefined);
			} else {
				expect(host.querySelector("#codeRule_prefix")).toBeNull();
			}
			await act(async () => host.querySelector<HTMLButtonElement>('button[type="submit"]')?.click());
			await vi.waitFor(() =>
				expect(save).toHaveBeenCalledExactlyOnceWith(expect.objectContaining({ codeRule: expected }), undefined),
			);
		} finally {
			await act(async () => root.unmount());
			host.remove();
		}
	},
);

it("accepts ASCII prefixes and rejects invalid width, length and incompatible business key patterns", () => {
	const key = { maxLength: 21 };
	const prefix = "wl-";
	expect(codeRuleValidationMessage({ prefix, serialWidth: 18 }, key)).toBeUndefined();
	expect(codeRuleValidationMessage({ prefix: "中-", serialWidth: 1 }, key)).toContain("英文字母");
	expect(codeRuleValidationMessage({ prefix, serialWidth: 1.5 }, key)).toContain("整数");
	expect(codeRuleValidationMessage({ prefix, serialWidth: 19 }, key)).toContain("整数");
	expect(codeRuleValidationMessage({ prefix, serialWidth: 6 }, { maxLength: 8 })).toContain("字符上限");
	expect(codeRuleValidationMessage({ prefix, serialWidth: 6 }, { ...key, pattern: "^WL-[0-9]+$" })).toContain("正则");
});
