// @vitest-environment jsdom
import { act } from "react";
import { createRoot, type Root } from "react-dom/client";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import type { InfraDataSource } from "@/api/services/dataSourcesService";

const mocks = vi.hoisted(() => ({
	listConnectors: vi.fn(),
	listDrivers: vi.fn(),
	listDepts: vi.fn(),
	getApiConnectorContract: vi.fn(),
	getApiAuthProviders: vi.fn(),
	createDataSource: vi.fn(),
	updateWithImpact: vi.fn(),
	generateYonbipOpmCredentials: vi.fn(),
	push: vi.fn(),
}));

vi.mock("@/api/services/connectorsService", () => ({
	default: { list: mocks.listConnectors },
}));

vi.mock("@/api/services/jdbcDriversService", () => ({
	default: { list: mocks.listDrivers },
}));

vi.mock("@/api/services/deptService", () => ({
	listDepartments: mocks.listDepts,
}));

vi.mock("@/api/ingestion", () => ({
	ingestionTaskAPI: {
		getApiConnectorContract: mocks.getApiConnectorContract,
		getApiAuthProviders: mocks.getApiAuthProviders,
		testManagedApiConnection: vi.fn(),
	},
}));

vi.mock("@/api/services/dataSourcesService", () => ({
	default: {
		create: mocks.createDataSource,
		updateWithImpact: mocks.updateWithImpact,
		generateYonbipOpmCredentials: mocks.generateYonbipOpmCredentials,
		testDraft: vi.fn(),
		excelPrepare: vi.fn(),
		excelParse: vi.fn(),
	},
}));

vi.mock("@/routes/hooks", () => ({
	useRouter: () => ({ push: mocks.push }),
}));

import ConnectionProfileFormModal from "./ConnectionProfileFormModal";

let container: HTMLDivElement;
let root: Root;

const POSTGRES_CONNECTOR = {
	connectorKey: "postgresql",
	name: "PostgreSQL",
	sourceType: "postgres",
	defaultEngine: "ADDAX",
	description: "PostgreSQL 数据库批量接入连接器",
	configSchema: { defaults: { driverClass: "org.postgresql.Driver" } },
};

const HTTP_CONNECTOR = {
	connectorKey: "http-api",
	name: "HTTP API",
	sourceType: "httpreader",
	defaultEngine: "API_RUNTIME",
	description: "HTTP/REST API 数据接入连接器",
};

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
	mocks.listConnectors.mockResolvedValue([HTTP_CONNECTOR]);
	mocks.listDrivers.mockResolvedValue([]);
	mocks.listDepts.mockResolvedValue([]);
	mocks.getApiConnectorContract.mockResolvedValue({
		contractVersion: "1.0.0",
		defaultReaderType: "httpreader",
		authProviders: [{ id: "none", label: "无鉴权", enabled: true }],
	});
	mocks.getApiAuthProviders.mockResolvedValue([]);
	mocks.createDataSource.mockResolvedValue({ id: "ds-new" });
	mocks.updateWithImpact.mockResolvedValue({ connectionChanged: false });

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

describe("ConnectionProfileFormModal compact layout", () => {
	it("bounds modal height, collapses advanced JSON by default, and places API test in the footer", async () => {
		await act(async () => {
			root.render(
				<ConnectionProfileFormModal
					open
					editing={null}
					initialConnectorKey="http-api"
					onClose={vi.fn()}
					onSaved={vi.fn()}
				/>,
			);
		});
		await flush();

		const modalBody = document.body.querySelector(".ant-modal-body") as HTMLElement | null;
		expect(modalBody).not.toBeNull();
		expect(modalBody?.style.overflowY).toBe("auto");
		expect(modalBody?.style.maxHeight).toContain("100vh");

		const footer = document.body.querySelector(".ant-modal-footer") as HTMLElement | null;
		const apiTestButton = [...(footer?.querySelectorAll("button") || [])].find((btn) =>
			btn.textContent?.includes("请先保存为托管连接"),
		) as HTMLButtonElement | undefined;
		expect(apiTestButton).toBeDefined();
		expect(apiTestButton?.disabled).toBe(true);

		const collapseItem = document.body.querySelector(".ant-collapse-item") as HTMLElement | null;
		expect(collapseItem).not.toBeNull();
		expect(collapseItem?.classList.contains("ant-collapse-item-active")).toBe(false);
		expect(document.body.textContent).toContain("高级配置");
	});

	it("preserves collapsed advanced JSON values when saving an edited API source", async () => {
		const editing: InfraDataSource = {
			id: "ds-api-1",
			name: "erptest1",
			connectorKey: "http-api",
			type: "httpreader",
			props: {
				readerType: "httpreader",
				baseUrl: "http://39.106.43.56:8080",
				authProvider: "none",
				defaultHeaders: { Accept: "application/json" },
				requestPolicy: { allowHttp: true, connectTimeoutMillis: 5000 },
				rateLimit: { requestsPerSecond: 5 },
				tls: { verifyTls: false },
				customTag: "keep-me",
			},
		};
		const onSaved = vi.fn();
		const onClose = vi.fn();

		await act(async () => {
			root.render(<ConnectionProfileFormModal open editing={editing} onClose={onClose} onSaved={onSaved} />);
		});
		await flush();

		// 高级配置默认收起，但展示已填数量提示，且 forceRender 保留全部字段值
		const collapseItem = document.body.querySelector(".ant-collapse-item") as HTMLElement | null;
		expect(collapseItem?.classList.contains("ant-collapse-item-active")).toBe(false);
		expect(collapseItem?.textContent).toContain("已填 5 项");

		const saveButton = [...document.body.querySelectorAll(".ant-modal-footer button")].find(
			(btn) => btn.textContent?.replace(/\s/g, "") === "保存",
		) as HTMLButtonElement;
		expect(saveButton).toBeDefined();

		await act(async () => {
			saveButton.click();
		});
		await flush();

		expect(mocks.updateWithImpact).toHaveBeenCalledTimes(1);
		const [, payload] = mocks.updateWithImpact.mock.calls[0];
		expect(payload.props?.defaultHeaders).toEqual({ Accept: "application/json" });
		expect(payload.props?.requestPolicy).toEqual({ allowHttp: true, connectTimeoutMillis: 5000 });
		expect(payload.props?.rateLimit).toEqual({ requestsPerSecond: 5 });
		expect(payload.props?.tls).toEqual({ verifyTls: false });
		expect(payload.props?.customTag).toBe("keep-me");
		expect(onSaved).toHaveBeenCalledTimes(1);
		expect(onClose).toHaveBeenCalledTimes(1);
	});

	it("auto-expands advanced config when a collapsed JSON field fails validation", async () => {
		const editing: InfraDataSource = {
			id: "ds-api-2",
			name: "erptest2",
			connectorKey: "http-api",
			type: "httpreader",
			props: {
				readerType: "httpreader",
				baseUrl: "https://api.example.com",
				authProvider: "none",
				requestPolicy: { allowHttp: false },
			},
		};

		await act(async () => {
			root.render(<ConnectionProfileFormModal open editing={editing} onClose={vi.fn()} onSaved={vi.fn()} />);
		});
		await flush();

		const textarea = document.body.querySelector('textarea[id="apiDefaultHeadersJson"]') as HTMLTextAreaElement;
		expect(textarea).not.toBeNull();
		const setter = Object.getOwnPropertyDescriptor(HTMLTextAreaElement.prototype, "value")?.set;
		await act(async () => {
			setter?.call(textarea, "{invalid-json");
			textarea.dispatchEvent(new Event("input", { bubbles: true }));
		});
		await flush();

		const saveButton = [...document.body.querySelectorAll(".ant-modal-footer button")].find(
			(btn) => btn.textContent?.replace(/\s/g, "") === "保存",
		) as HTMLButtonElement;
		await act(async () => {
			saveButton.click();
		});
		await flush();

		expect(mocks.updateWithImpact).not.toHaveBeenCalled();
		const collapseItem = document.body.querySelector(".ant-collapse-item") as HTMLElement | null;
		expect(collapseItem?.classList.contains("ant-collapse-item-active")).toBe(true);
	});

	it("preserves apiKey secretRefs on edit and keeps internal metadata out of propsJson", async () => {
		mocks.getApiConnectorContract.mockResolvedValue({
			contractVersion: "1.2.0",
			defaultReaderType: "httpreader",
			authProviders: [
				{ id: "none", label: "无鉴权", enabled: true },
				{ id: "apiKey", label: "API Key", enabled: true },
			],
		});
		const editing: InfraDataSource = {
			id: "ds-api-key-1",
			name: "httpapitest1",
			connectorKey: "http-api",
			type: "httpreader",
			props: {
				readerType: "httpreader",
				connectorKey: "http-api",
				baseUrl: "http://10.20.0.150/api",
				authProvider: "apiKey",
				auth: { provider: "apiKey", name: "X-Api-Key", valueRef: "value", secretRefs: { value: "value" } },
				requestPolicy: { allowHttp: false },
				__apiSecretMeta: { providerId: "apiKey", fields: [{ fieldName: "value", maskedDisplay: "MI***n2En" }] },
			},
		};
		const onSaved = vi.fn();

		await act(async () => {
			root.render(<ConnectionProfileFormModal open editing={editing} onClose={vi.fn()} onSaved={onSaved} />);
		});
		await flush();

		const collapseItem = document.body.querySelector(".ant-collapse-item") as HTMLElement | null;
		expect(collapseItem?.textContent).not.toContain("已填");
		expect(document.body.textContent).toContain("当前为明文 HTTP 地址");

		const saveButton = [...document.body.querySelectorAll(".ant-modal-footer button")].find(
			(btn) => btn.textContent?.replace(/\s/g, "") === "保存",
		) as HTMLButtonElement;
		await act(async () => {
			saveButton.click();
		});
		await flush();

		expect(mocks.updateWithImpact).toHaveBeenCalledTimes(1);
		const [, payload] = mocks.updateWithImpact.mock.calls[0];
		expect(payload.props?.auth?.valueRef).toBe("value");
		expect(payload.props?.auth?.secretRefs).toEqual({ value: "value" });
		expect(payload.props?.__apiSecretMeta).toBeUndefined();
		expect(payload.secrets).toBeUndefined();
	});

	it.each(["", "service-user"])("preserves JWT login URL and expiry when saving username %j", async (username) => {
		const loginUrl = username ? "/login" : "/token?client_secret={{secrets.password}}";
		const editing: InfraDataSource = {
			id: "ds-jwt-1",
			name: "ERP 连接",
			connectorKey: "http-api",
			type: "httpreader",
			props: {
				readerType: "httpreader",
				baseUrl: "https://erp.example.test",
				authProvider: "jwtLogin",
				auth: {
					provider: "jwtLogin",
					loginUrl,
					username,
					tokenPath: "data.access_token",
					loginContentType: username ? undefined : "application/x-www-form-urlencoded",
					expiresInPath: "data.expires_in",
					secretRefs: { password: "password" },
				},
			},
		};

		await act(async () => {
			root.render(<ConnectionProfileFormModal open editing={editing} onClose={vi.fn()} onSaved={vi.fn()} />);
		});
		await flush();

		expect(document.body.querySelector<HTMLInputElement>("#apiAuthConfig_expiresInPath")?.value).toBe(
			"data.expires_in",
		);
		expect(document.body.querySelector<HTMLInputElement>("#apiAuthSecrets_password")?.value).toBe("");
		const bottomNotes = document.body.querySelector<HTMLElement>('[data-testid="connection-form-bottom-notes"]');
		expect(bottomNotes).not.toBeNull();
		expect(bottomNotes?.textContent).toContain("留空时不发送登录请求体");
		expect(bottomNotes?.textContent).toContain("opm-connection-config-guide.html");
		expect(bottomNotes?.textContent).toContain("默认请求头请在下方「高级配置」中填写");
		expect(bottomNotes?.textContent).toContain("application/x-www-form-urlencoded");
		const loginUrlItem = document.body.querySelector("#apiAuthConfig_loginUrl")?.closest(".ant-form-item");
		expect(loginUrlItem?.querySelector(".ant-form-item-extra")).toBeNull();

		const saveButton = [...document.body.querySelectorAll<HTMLButtonElement>(".ant-modal-footer button")].find(
			(btn) => btn.textContent?.replace(/\s/g, "") === "保存",
		);
		await act(async () => saveButton?.click());
		await flush();

		expect(mocks.updateWithImpact).toHaveBeenCalledTimes(1);
		const [, payload] = mocks.updateWithImpact.mock.calls[0];
		expect(payload.props.auth).toMatchObject({ loginUrl, expiresInPath: "data.expires_in", passwordRef: "password" });
		expect(payload.props.auth.loginBodyTemplate).toBe(
			username ? JSON.stringify({ username, password: "{{secrets.password}}" }) : undefined,
		);
		expect(payload.props.auth.loginContentType).toBe(username ? undefined : "application/x-www-form-urlencoded");
		expect(payload.secrets).toBeUndefined();
	});

	it("generates YonBIP OPM credentials via built-in wizard, switches to jwtLogin, and populates form & defaultHeaders", async () => {
		const generatedResult = {
			loginUrl:
				"/nccloud/opm/accesstoken?grant_type=client_credentials&client_id=SIM_DTS_APP&biz_center=SIM_BC01&client_secret={{secrets.password}}&signature=loginsig123",
			encryptedClientSecret: "ENC%2BSECRET%3D%3D",
			tokenPath: "data.access_token",
			expiresInPath: "data.expires_in",
			loginMethod: "POST",
			loginContentType: "application/x-www-form-urlencoded",
			tokenPlacement: "header",
			tokenHeaderName: "access_token",
			defaultHeaders: {
				client_id: "SIM_DTS_APP",
				signature: "bizsig456",
				repeat_check: "Y",
				ucg_flag: "y",
				"Content-Type": "application/json;charset=utf-8",
			},
			requestBodyUsed: "{}",
		};
		mocks.generateYonbipOpmCredentials.mockResolvedValue(generatedResult);

		const onSaved = vi.fn();
		const onClose = vi.fn();
		await act(async () => {
			root.render(
				<ConnectionProfileFormModal
					open
					editing={null}
					initialConnectorKey="http-api"
					onClose={onClose}
					onSaved={onSaved}
				/>,
			);
		});
		await flush();

		const setInput = async (selector: string, value: string) => {
			const el = document.body.querySelector<HTMLInputElement | HTMLTextAreaElement>(selector);
			expect(el, `missing element ${selector}`).not.toBeNull();
			const proto = el instanceof HTMLTextAreaElement ? HTMLTextAreaElement.prototype : HTMLInputElement.prototype;
			const setter = Object.getOwnPropertyDescriptor(proto, "value")?.set;
			await act(async () => {
				setter?.call(el, value);
				el?.dispatchEvent(new Event("input", { bubbles: true }));
			});
		};

		await setInput("#name", "yonyou_sim");
		await setInput("#apiBaseUrl", "http://10.20.0.150:28081");

		const wizardButton = [...document.body.querySelectorAll<HTMLButtonElement>("button")].find((btn) =>
			btn.textContent?.includes("打开用友 OPM 凭据向导"),
		);
		expect(wizardButton).toBeDefined();
		await act(async () => wizardButton?.click());
		await flush();

		await setInput("#bizCenter", "SIM_BC01");
		await setInput("#clientId", "SIM_DTS_APP");
		await setInput("#clientSecret", "sim-dts-opm-secret-2026");
		await setInput("#publicKey", "MIIBIjANBgkqhkiG9w0BAQEFAAOCAQ8A");

		const generateButton = [...document.body.querySelectorAll<HTMLButtonElement>(".ant-modal-footer button")].find(
			(btn) => btn.textContent?.replace(/\s/g, "") === "生成并回填配置",
		);
		expect(generateButton).toBeDefined();
		await act(async () => generateButton?.click());
		await flush();

		expect(mocks.generateYonbipOpmCredentials).toHaveBeenCalledWith({
			bizCenter: "SIM_BC01",
			clientId: "SIM_DTS_APP",
			clientSecret: "sim-dts-opm-secret-2026",
			publicKey: "MIIBIjANBgkqhkiG9w0BAQEFAAOCAQ8A",
			requestBody: "{}",
		});

		expect(document.body.querySelector<HTMLInputElement>("#apiAuthConfig_loginUrl")?.value).toBe(
			generatedResult.loginUrl,
		);
		expect(document.body.querySelector<HTMLInputElement>("#apiAuthSecrets_password")?.value).toBe(
			generatedResult.encryptedClientSecret,
		);
		const collapseItem = document.body.querySelector(".ant-collapse-item") as HTMLElement | null;
		expect(collapseItem?.classList.contains("ant-collapse-item-active")).toBe(true);

		const saveButton = [...document.body.querySelectorAll<HTMLButtonElement>(".ant-modal-footer button")].find(
			(btn) => btn.textContent?.replace(/\s/g, "") === "保存",
		);
		await act(async () => saveButton?.click());
		await flush();

		expect(mocks.createDataSource).toHaveBeenCalledTimes(1);
		const [payload] = mocks.createDataSource.mock.calls[0];
		expect(payload.props?.authProvider).toBe("jwtLogin");
		expect(payload.props?.auth).toMatchObject({
			provider: "jwtLogin",
			loginUrl: generatedResult.loginUrl,
			tokenPath: "data.access_token",
			expiresInPath: "data.expires_in",
			loginMethod: "POST",
			loginContentType: "application/x-www-form-urlencoded",
			tokenPlacement: "header",
			tokenHeaderName: "access_token",
			passwordRef: "password",
			secretRefs: { password: "password" },
		});
		expect(payload.props?.auth?.loginBodyTemplate).toBeUndefined();
		expect(payload.props?.defaultHeaders).toEqual(generatedResult.defaultHeaders);
		expect(payload.secrets).toEqual({ password: "ENC%2BSECRET%3D%3D" });
		expect(onSaved).toHaveBeenCalledTimes(1);
		expect(onClose).toHaveBeenCalledTimes(1);
	});

	const selectConnectorOption = async (labelKeyword: string) => {
		const selector = document.body.querySelector("#connectorKey")?.closest(".ant-select-selector");
		expect(selector, "missing connector Select").not.toBeNull();
		await act(async () => {
			selector?.dispatchEvent(new MouseEvent("mousedown", { bubbles: true }));
		});
		await flush();
		const option = [...document.body.querySelectorAll<HTMLElement>(".ant-select-item-option")].find((el) =>
			el.textContent?.includes(labelKeyword),
		);
		expect(option, `missing connector option containing ${labelKeyword}`).toBeDefined();
		await act(async () => {
			option?.click();
		});
		await flush();
	};

	const readConnectorSelectionText = () =>
		document.body.querySelector("#connectorKey")?.closest(".ant-select")?.querySelector(".ant-select-selection-item")
			?.textContent || "";

	it("selects HTTP API connector on the first pick without resetting typed fields", async () => {
		mocks.listConnectors.mockResolvedValue([POSTGRES_CONNECTOR, HTTP_CONNECTOR]);
		await act(async () => {
			root.render(<ConnectionProfileFormModal open editing={null} onClose={vi.fn()} onSaved={vi.fn()} />);
		});
		await flush();

		const nameInput = document.body.querySelector<HTMLInputElement>("#name");
		expect(nameInput).not.toBeNull();
		const setter = Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, "value")?.set;
		await act(async () => {
			setter?.call(nameInput, "ERP 接口源");
			nameInput?.dispatchEvent(new Event("input", { bubbles: true }));
		});
		await flush();

		await selectConnectorOption("HTTP API");

		expect(readConnectorSelectionText()).toContain("HTTP API");
		expect(document.body.querySelector<HTMLInputElement>("#type")?.value).toBe("httpreader");
		expect(document.body.querySelector<HTMLInputElement>("#name")?.value).toBe("ERP 接口源");
		expect(document.body.querySelector<HTMLInputElement>("#apiBaseUrl")).not.toBeNull();

		// 切换到数据库再切回 HTTP API，每次均一次选中生效
		await selectConnectorOption("PostgreSQL");
		expect(readConnectorSelectionText()).toContain("PostgreSQL");
		expect(document.body.querySelector<HTMLInputElement>("#type")?.value).toBe("postgres");
		expect(document.body.querySelector<HTMLInputElement>("#jdbcUrl")).not.toBeNull();

		await selectConnectorOption("HTTP API");
		expect(readConnectorSelectionText()).toContain("HTTP API");
		expect(document.body.querySelector<HTMLInputElement>("#type")?.value).toBe("httpreader");
	});

	it("keeps user-selected connector when opened with initialConnectorKey", async () => {
		mocks.listConnectors.mockResolvedValue([POSTGRES_CONNECTOR, HTTP_CONNECTOR]);
		await act(async () => {
			root.render(
				<ConnectionProfileFormModal
					open
					editing={null}
					initialConnectorKey="postgresql"
					onClose={vi.fn()}
					onSaved={vi.fn()}
				/>,
			);
		});
		await flush();

		expect(readConnectorSelectionText()).toContain("PostgreSQL");
		expect(document.body.querySelector<HTMLInputElement>("#type")?.value).toBe("postgres");

		await selectConnectorOption("HTTP API");

		expect(readConnectorSelectionText()).toContain("HTTP API");
		expect(document.body.querySelector<HTMLInputElement>("#type")?.value).toBe("httpreader");
	});

	it("keeps HTTP API selected and avoids retry loops when contract loading fails", async () => {
		mocks.listConnectors.mockResolvedValue([POSTGRES_CONNECTOR, HTTP_CONNECTOR]);
		mocks.getApiConnectorContract.mockRejectedValue(new Error("contract unavailable"));
		await act(async () => {
			root.render(<ConnectionProfileFormModal open editing={null} onClose={vi.fn()} onSaved={vi.fn()} />);
		});
		await flush();

		await selectConnectorOption("HTTP API");
		await flush();

		expect(readConnectorSelectionText()).toContain("HTTP API");
		expect(document.body.querySelector<HTMLInputElement>("#type")?.value).toBe("httpreader");
		expect(mocks.getApiConnectorContract).toHaveBeenCalledTimes(1);
	});

	it("keeps HTTP API selected on the first pick when switching connector in edit mode", async () => {
		mocks.listConnectors.mockResolvedValue([POSTGRES_CONNECTOR, HTTP_CONNECTOR]);
		const editing: InfraDataSource = {
			id: "ds-pg-1",
			name: "核心业务库",
			connectorKey: "postgresql",
			type: "postgres",
			jdbcUrl: "jdbc:postgresql://127.0.0.1:5432/erp",
			username: "erp_ro",
		};
		await act(async () => {
			root.render(<ConnectionProfileFormModal open editing={editing} onClose={vi.fn()} onSaved={vi.fn()} />);
		});
		await flush();

		expect(readConnectorSelectionText()).toContain("PostgreSQL");

		await selectConnectorOption("HTTP API");

		expect(readConnectorSelectionText()).toContain("HTTP API");
		expect(document.body.querySelector<HTMLInputElement>("#type")?.value).toBe("httpreader");
		expect(document.body.querySelector<HTMLInputElement>("#name")?.value).toBe("核心业务库");
	});

	it("disables browser credential autofill on JWT login and JDBC credential inputs", async () => {
		const jwtEditing: InfraDataSource = {
			id: "ds-jwt-autofill",
			name: "erp连接器",
			connectorKey: "http-api",
			type: "httpreader",
			props: {
				readerType: "httpreader",
				baseUrl: "http://100.79.242.75:8081",
				authProvider: "jwtLogin",
				auth: {
					provider: "jwtLogin",
					loginUrl: "/nccloud/opm/accesstoken?client_secret={{secrets.password}}",
					tokenPath: "data.access_token",
					expiresInPath: "data.expires_in",
					secretRefs: { password: "password" },
				},
			},
		};
		await act(async () => {
			root.render(<ConnectionProfileFormModal open editing={jwtEditing} onClose={vi.fn()} onSaved={vi.fn()} />);
		});
		await flush();

		expect(document.body.querySelector<HTMLFormElement>("form")?.getAttribute("autocomplete")).toBe("off");
		expect(document.body.querySelector<HTMLInputElement>("#apiAuthConfig_username")?.getAttribute("autocomplete")).toBe(
			"off",
		);
		expect(document.body.querySelector<HTMLInputElement>("#apiAuthSecrets_password")?.getAttribute("autocomplete")).toBe(
			"new-password",
		);
		expect(document.body.querySelector<HTMLInputElement>("#apiAuthConfig_loginUrl")?.getAttribute("autocomplete")).toBe(
			"off",
		);

		const jdbcEditing: InfraDataSource = {
			id: "ds-pg-autofill",
			name: "核心业务库",
			connectorKey: "postgresql",
			type: "postgres",
			jdbcUrl: "jdbc:postgresql://127.0.0.1:5432/erp",
			username: "erp_ro",
		};
		await act(async () => {
			root.render(<ConnectionProfileFormModal open editing={jdbcEditing} onClose={vi.fn()} onSaved={vi.fn()} />);
		});
		await flush();

		expect(document.body.querySelector<HTMLInputElement>("#username")?.getAttribute("autocomplete")).toBe("off");
		expect(document.body.querySelector<HTMLInputElement>("#password")?.getAttribute("autocomplete")).toBe("new-password");
	});

	it("preserves exact underscore connectorKey and prefills non-secret defaults for erp_yonbip_opm", async () => {
		const YONBIP_CONNECTOR = {
			connectorKey: "erp_yonbip_opm",
			name: "用友 ERP (YonBIP OPM)",
			sourceType: "httpreader",
			defaultEngine: "API_HTTP",
			description: "用友 ERP / NCC YonBIP OPM 标准 HTTP 集成连接器",
			configSchema: {
				defaults: {
					readerType: "httpreader",
					method: "POST",
					authType: "jwtLogin",
					loginMethod: "POST",
					loginContentType: "application/x-www-form-urlencoded",
					tokenPath: "data.access_token",
					expiresInPath: "data.expires_in",
					tokenPlacement: "header",
					tokenHeaderName: "access_token",
				},
			},
		};
		mocks.listConnectors.mockResolvedValue([HTTP_CONNECTOR, YONBIP_CONNECTOR]);
		mocks.getApiConnectorContract.mockResolvedValue({
			contractVersion: "1.2.0",
			defaultReaderType: "httpreader",
			authProviders: [
				{ id: "none", label: "无鉴权", enabled: true },
				{ id: "jwtLogin", label: "JWT 登录", enabled: true },
			],
		});

		await act(async () => {
			root.render(
				<ConnectionProfileFormModal
					open
					editing={null}
					initialConnectorKey="erp_yonbip_opm"
					onClose={vi.fn()}
					onSaved={vi.fn()}
				/>,
			);
		});
		await flush();
		await flush();

		expect(document.body.querySelector<HTMLInputElement>("#apiAuthConfig_tokenPath")?.value).toBe("data.access_token");
		expect(document.body.querySelector<HTMLInputElement>("#apiAuthConfig_expiresInPath")?.value).toBe("data.expires_in");
		expect(document.body.querySelector<HTMLInputElement>("#apiAuthConfig_tokenHeaderName")?.value).toBe("access_token");

		const setInputValue = (selector: string, value: string) => {
			const input = document.body.querySelector<HTMLInputElement>(selector);
			expect(input, `expected input ${selector}`).not.toBeNull();
			const setter = Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, "value")?.set;
			setter?.call(input, value);
			input!.dispatchEvent(new Event("input", { bubbles: true }));
		};

		await act(async () => {
			setInputValue("#name", "用友测试连接");
			setInputValue("#apiBaseUrl", "https://erp.example.com");
			setInputValue("#apiAuthConfig_loginUrl", "/nccloud/opm/accesstoken");
			setInputValue("#apiAuthSecrets_password", "enc-secret");
		});
		await flush();

		const saveButton = [...document.body.querySelectorAll(".ant-modal-footer button")].find(
			(btn) => btn.textContent?.replace(/\s/g, "") === "保存",
		) as HTMLButtonElement;
		await act(async () => {
			saveButton.click();
		});
		await flush();

		expect(mocks.createDataSource).toHaveBeenCalledTimes(1);
		const [payload] = mocks.createDataSource.mock.calls[0];
		expect(payload.connectorKey).toBe("erp_yonbip_opm");
		expect(payload.props?.authProvider).toBe("jwtLogin");
		expect(payload.props?.auth?.tokenPath).toBe("data.access_token");
		expect(payload.props?.auth?.tokenHeaderName).toBe("access_token");
		expect(payload.props?.auth?.loginMethod).toBe("POST");
	});

	it("accepts .xls alongside .xlsx and .csv in the Excel/CSV parsing modal", async () => {
		const excelEditing: InfraDataSource = {
			id: "ds-excel-1",
			name: "Excel 文件",
			connectorKey: "excel",
			type: "excel",
			props: { readerType: "excelreader" },
		};
		await act(async () => {
			root.render(
				<ConnectionProfileFormModal
					open
					editing={excelEditing}
					onClose={vi.fn()}
					onSaved={vi.fn()}
				/>,
			);
		});
		await flush();
		await flush();

		const parseBtn = [...document.body.querySelectorAll("button")].find((btn) =>
			btn.textContent?.includes("上传 Excel/CSV 并解析"),
		) as HTMLButtonElement | undefined;
		expect(parseBtn, "expected excel parse trigger button").toBeDefined();

		await act(async () => {
			parseBtn?.click();
		});
		await flush();

		const fileInput = document.body.querySelector<HTMLInputElement>('input[type="file"]');
		expect(fileInput).not.toBeNull();
		expect(fileInput?.getAttribute("accept")).toBe(".xlsx,.xls,.csv");
		expect(document.body.textContent).toContain("支持 .xlsx / .xls / .csv");
	});
});
