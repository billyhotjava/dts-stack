// @vitest-environment jsdom
import { act } from "react";
import { createRoot } from "react-dom/client";
import { expect, it, vi } from "vitest";

const authorization = vi.hoisted(() => ({ canReleaseModels: false }));
const query = vi.hoisted(() => ({ loaded: true, isError: false, refetch: vi.fn() }));
vi.mock("./useModelingAccess", () => ({
	useModelingAuthorization: () => ({
		data: query.loaded ? authorization : undefined,
		isError: query.isError,
		refetch: query.refetch,
	}),
}));
vi.mock("./ModelReleaseProgressDialog", () => ({
	ModelReleaseProgressDialog: () => <output>release-progress</output>,
}));

import { ModelPublishDialog } from "./ModelPublishDialog";

it.each([false, true])("mounts release requests only when server capability is %s", async (canReleaseModels) => {
	Object.assign(globalThis, { IS_REACT_ACT_ENVIRONMENT: true });
	authorization.canReleaseModels = canReleaseModels;
	Object.assign(query, { loaded: true, isError: false });
	const container = document.createElement("div");
	document.body.append(container);
	const root = createRoot(container);
	try {
		await act(async () => root.render(<ModelPublishDialog models={[]} canMaintain onClose={() => {}} />));
		expect(container.textContent?.includes("release-progress")).toBe(canReleaseModels);
		if (!canReleaseModels) expect(container.textContent).toContain("构建发布权限");
	} finally {
		await act(async () => root.unmount());
		container.remove();
	}
});

it.each([
	[false, "正在读取构建发布权限"],
	[true, "构建发布权限读取失败"],
])("does not report a missing permission before the capability is known (error=%s)", async (isError, text) => {
	Object.assign(globalThis, { IS_REACT_ACT_ENVIRONMENT: true });
	Object.assign(query, { loaded: false, isError });
	const onClose = vi.fn();
	const container = document.createElement("div");
	document.body.append(container);
	const root = createRoot(container);
	try {
		await act(async () => root.render(<ModelPublishDialog models={[]} canMaintain onClose={onClose} />));
		expect(container.textContent).toContain(text);
		expect(container.textContent).not.toContain("没有模型构建发布权限");
		expect(container.textContent).not.toContain("release-progress");
		await act(async () => container.querySelector<HTMLButtonElement>('button[aria-label="关闭"]')?.click());
		expect(onClose).toHaveBeenCalledTimes(1);
	} finally {
		await act(async () => root.unmount());
		container.remove();
	}
});
