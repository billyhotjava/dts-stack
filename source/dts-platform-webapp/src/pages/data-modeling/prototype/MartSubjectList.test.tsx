// @vitest-environment jsdom
import { act } from "react";
import { createRoot, type Root } from "react-dom/client";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import type { SubjectDomainView } from "@/features/modeling/contracts/subjectDomainContract";

const mocks = vi.hoisted(() => ({
	listSubjectDomains: vi.fn(),
}));

vi.mock("@/api/subjectDomainApi", () => ({
	listSubjectDomains: mocks.listSubjectDomains,
}));
vi.mock("./PlanningEditors", () => ({
	SubjectDomainForm: ({ initial, initialMartId }: { initial: SubjectDomainView | null; initialMartId?: string }) => (
		<div data-testid="subject-domain-form">{initial ? `edit:${initial.code}` : `new:${initialMartId}`}</div>
	),
}));
vi.mock("./services/planningProjectionService", () => ({
	normalizeModelingRequestFailure: (_error: unknown, fallback: string) => ({ message: fallback }),
}));
vi.mock("./PrototypePrimitives", () => ({
	Button: ({ children, disabled, onClick, className }: any) => (
		<button className={className} disabled={disabled} onClick={onClick} type="button">
			{children}
		</button>
	),
	RequestState: ({ title, description }: any) => (
		<div>
			<strong>{title}</strong>
			<p>{description}</p>
		</div>
	),
	Status: ({ children, tone = "neutral" }: any) => <span className={`dmx-status dmx-status--${tone}`}>{children}</span>,
}));

import { MartSubjectList } from "./MartSubjectList";

let container: HTMLDivElement;
let root: Root;

const flush = async () => {
	await act(async () => {
		await Promise.resolve();
	});
};

beforeEach(() => {
	(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;
	vi.clearAllMocks();
	container = document.createElement("div");
	document.body.appendChild(container);
	root = createRoot(container);
});

afterEach(() => {
	act(() => root.unmount());
	container.remove();
});

describe("MartSubjectList layout and interactions", () => {
	it("renders structured empty state and pagination when a mart has no subjects", async () => {
		mocks.listSubjectDomains.mockResolvedValueOnce([]);
		await act(async () => root.render(<MartSubjectList canMaintain martId="mart-qa" />));
		await flush();

		const section = container.querySelector('section[aria-label="集市分析主题"]');
		expect(section?.className).toContain("dmx-mart-subjects");
		expect(container.querySelector(".dmx-mart-subjects__header h3")?.textContent).toBe("分析主题（原主题域）");
		expect(container.querySelector(".dmx-mart-subjects__count")?.textContent).toBe("0 项");
		expect(container.querySelector(".dmx-mart-subjects__empty")?.textContent).toBe("当前集市暂无分析主题。");
		const nav = container.querySelector('nav[aria-label="分析主题分页"]');
		expect(nav?.className).toContain("dmx-mart-subjects__pagination");
		expect(nav?.textContent).toContain("第 1 页");
	});

	it("renders subjects with semantic status badges and switches cleanly into create/edit mode", async () => {
		const subject: SubjectDomainView = {
			id: "subj-1",
			code: "QA_DEFECT",
			name: "缺陷分析",
			purpose: "跟踪缺陷指标",
			martId: "mart-qa",
			status: "CURRENT",
			revision: 1,
			checksum: "b".repeat(64),
			createdAt: "2026-10-10T00:00:00Z",
			updatedAt: "2026-10-10T00:00:00Z",
		};
		mocks.listSubjectDomains.mockResolvedValueOnce([subject]);
		await act(async () => root.render(<MartSubjectList canMaintain martId="mart-qa" />));
		await flush();

		expect(container.querySelector(".dmx-mart-subjects__count")?.textContent).toBe("1 项");
		expect(container.querySelector(".dmx-status--success")?.textContent).toBe("已确认");

		const createButton = [...container.querySelectorAll("button")].find((btn) => btn.textContent === "新建分析主题");
		expect(createButton).toBeDefined();
		await act(async () => createButton?.click());
		expect(container.querySelector('[data-testid="subject-domain-form"]')?.textContent).toBe("new:mart-qa");

		const backButton = [...container.querySelectorAll("button")].find((btn) => btn.textContent === "返回主题列表");
		expect(backButton).toBeDefined();
		await act(async () => backButton?.click());
		expect(container.querySelector(".dmx-mart-subjects__list")).not.toBeNull();
	});
});
