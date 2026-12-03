// @vitest-environment jsdom
import { act } from "react";
import { createRoot, type Root } from "react-dom/client";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";

const mocks = vi.hoisted(() => ({
	selections: vi.fn(),
	detail: vi.fn(),
	getTasks: vi.fn(),
	getDefaultDestinationStatus: vi.fn(),
	createIngestionTask: vi.fn(),
}));

vi.mock("@/api/services/dataSourcesService", () => ({
	default: {
		selections: mocks.selections,
		detail: mocks.detail,
	},
}));

vi.mock("@/api/ingestion", () => ({
	ingestionTaskAPI: {
		getTasks: mocks.getTasks,
		getDefaultDestinationStatus: mocks.getDefaultDestinationStatus,
	},
}));

vi.mock("@/api/platformApi", () => ({
	createIngestionTask: mocks.createIngestionTask,
}));

vi.mock("./multiSourceIngestionApi", () => ({
	testKafkaConnection: vi.fn(),
	previewKafkaMessages: vi.fn(),
	pullKafkaBatch: vi.fn(),
}));

import { KafkaMqAccessModal } from "./KafkaMqAccessModal";

let container: HTMLDivElement;
let root: Root;

const flush = async () => {
	await act(async () => {
		await Promise.resolve();
		await new Promise((resolve) => setTimeout(resolve, 20));
	});
};

beforeEach(() => {
	(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;
	window.matchMedia = vi.fn().mockImplementation((query: string) => ({
		matches: false,
		media: query,
		onchange: null,
		addListener: vi.fn(),
		removeListener: vi.fn(),
		addEventListener: vi.fn(),
		removeEventListener: vi.fn(),
		dispatchEvent: vi.fn(),
	}));
	if (typeof ResizeObserver === "undefined") {
		(globalThis as any).ResizeObserver = class {
			observe() {}
			unobserve() {}
			disconnect() {}
		};
	}
	mocks.selections.mockResolvedValue({
		capability: "INGESTION_SOURCE",
		items: [
			{
				id: "kafka-ds-1",
				name: "生产 Kafka 集群",
				type: "kafka",
				connectorKey: "kafka",
				capabilities: ["INGESTION_SOURCE"],
			},
		],
	});
	mocks.detail.mockResolvedValue({
		id: "kafka-ds-1",
		name: "生产 Kafka 集群",
		type: "kafka",
		props: {
			bootstrapServers: "kafka-broker-1:9092,kafka-broker-2:9092",
			topic: "ods-events",
			consumerGroup: "dts-prod-cg",
			securityProtocol: "PLAINTEXT",
		},
	});
	mocks.getTasks.mockResolvedValue({ content: [] });
	mocks.getDefaultDestinationStatus.mockResolvedValue(null);

	container = document.createElement("div");
	document.body.appendChild(container);
	root = createRoot(container);
});

afterEach(async () => {
	await act(async () => root.unmount());
	container.remove();
	vi.clearAllMocks();
	document.body.innerHTML = "";
});

describe("KafkaMqAccessModal", () => {
	it("fetches datasource detail to auto-fill bootstrapServers when selection item omits props", async () => {
		await act(async () => {
			root.render(<KafkaMqAccessModal open onClose={vi.fn()} />);
		});
		await flush();

		const selectEl = document.body.querySelector("#sourceDataSourceId")?.closest(".ant-select") as HTMLElement | null;
		expect(selectEl).not.toBeNull();
		const selector = selectEl!.querySelector(".ant-select-selector") as HTMLElement;
		await act(async () => {
			selector.dispatchEvent(new MouseEvent("mousedown", { bubbles: true }));
		});
		await flush();

		const option = [...document.body.querySelectorAll(".ant-select-item-option")].find((el) =>
			el.textContent?.includes("生产 Kafka 集群"),
		) as HTMLElement | undefined;
		expect(option).toBeDefined();

		await act(async () => {
			option!.click();
		});
		await flush();

		expect(mocks.detail).toHaveBeenCalledWith("kafka-ds-1");
		expect(document.body.querySelector<HTMLInputElement>("#bootstrapServers")?.value).toBe(
			"kafka-broker-1:9092,kafka-broker-2:9092",
		);
		expect(document.body.querySelector<HTMLInputElement>("#topic")?.value).toBe("ods-events");
		expect(document.body.querySelector<HTMLInputElement>("#consumerGroup")?.value).toBe("dts-prod-cg");
	});
});
