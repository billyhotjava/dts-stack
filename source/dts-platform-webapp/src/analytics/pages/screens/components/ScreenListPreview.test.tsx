// @vitest-environment jsdom
import { act } from "react";
import { createRoot } from "react-dom/client";
import { expect, it, vi } from "vitest";
import { ScreenListPreview, ScreenPreviewName } from "./ScreenListPreview";

it("previews names through the shared action handler without an embedded drawer and preserves read permissions", async () => {
	globalThis.IS_REACT_ACT_ENVIRONMENT = true;
	const container = document.createElement("div");
	document.body.appendChild(container);
	const root = createRoot(container);
	const onPreview = vi.fn();
	try {
		await act(async () =>
			root.render(
				<ScreenListPreview onPreview={onPreview}>
					<ScreenPreviewName screen={{ id: 1, name: "生产总览", canRead: true }} />
					<ScreenPreviewName screen={{ id: 2, name: "质量总览", canRead: true }} />
					<ScreenPreviewName screen={{ id: 3, name: "无权查看", canRead: false }} />
				</ScreenListPreview>,
			),
		);
		const names = container.querySelectorAll<HTMLButtonElement>("button[data-testid]");
		expect(names[2].disabled).toBe(true);
		await act(async () => names[2].click());
		expect(onPreview).not.toHaveBeenCalled();
		await act(async () => names[0].click());
		await act(async () => names[1].click());
		expect(onPreview.mock.calls).toEqual([[1], [2]]);
		expect(document.querySelector("iframe")).toBeNull();
		expect(document.querySelector(".ant-drawer")).toBeNull();
	} finally {
		await act(async () => root.unmount());
		container.remove();
	}
});
