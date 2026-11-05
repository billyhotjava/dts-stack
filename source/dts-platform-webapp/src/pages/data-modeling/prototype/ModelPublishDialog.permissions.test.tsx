// @vitest-environment jsdom
import { act } from "react";
import { createRoot } from "react-dom/client";
import { expect, it, vi } from "vitest";
const authorization = vi.hoisted(() => ({ canReleaseModels: false }));
vi.mock("./useModelingAccess", () => ({ useModelingAuthorization: () => ({ data: authorization }) }));
vi.mock("./ModelReleaseProgressDialog", () => ({ ModelReleaseProgressDialog: () => <output>release-progress</output> }));
import { ModelPublishDialog } from "./ModelPublishDialog";
it.each([false, true])("mounts release requests only when server capability is %s", async (canReleaseModels) => {
	Object.assign(globalThis, { IS_REACT_ACT_ENVIRONMENT: true });
	authorization.canReleaseModels = canReleaseModels;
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
