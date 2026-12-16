// @vitest-environment jsdom
import { Form } from "antd";
import { act } from "react";
import { createRoot, type Root } from "react-dom/client";
import { renderToStaticMarkup } from "react-dom/server";
import { MemoryRouter } from "react-router";
import { afterEach, beforeAll, beforeEach, describe, expect, it, vi } from "vitest";
import { AccessPlanReviewStep } from "./AccessPlanReviewStep";
import type { AccessPlanFormValues } from "./accessPlan.types";
import { ApiAccessStep } from "./ApiAccessStep";
import { DatabaseAccessStep } from "./DatabaseAccessStep";
import { FileAccessStep, validateOfflineFile } from "./FileAccessStep";
import { LandingScheduleStep } from "./LandingScheduleStep";

const source = {
	id: "source-1",
	name: "CRM 生产库",
	type: "mysql",
	jdbcUrl: "jdbc:mysql://secret-host:3306/crm",
	username: "root",
	status: "ACTIVE",
};

const target = {
	id: "target-1",
	name: "平台默认湖",
	type: "postgresql",
	jdbcUrl: "jdbc:postgresql://private-host:5432/lake",
	username: "lake_admin",
	recommended: true,
};

function renderInForm(
	node: (form: ReturnType<typeof Form.useForm>[0]) => React.ReactNode,
	initialValues?: Partial<AccessPlanFormValues>,
) {
	function Harness() {
		const [form] = Form.useForm();
		return (
			<Form form={form} initialValues={initialValues}>
				{node(form)}
			</Form>
		);
	}
	return renderToStaticMarkup(
		<MemoryRouter>
			<Harness />
		</MemoryRouter>,
	);
}

describe("access plan steps", () => {
	it("accepts an xlsx file reported with the local WPS MIME type", () => {
		const file = new File(["xlsx"], "orders.xlsx", { type: "application/wps-office.xlsx" });

		expect(validateOfflineFile(file)).toBeNull();
	});

	it("still rejects an xlsx file reported as an unrelated MIME type", () => {
		const file = new File(["not-an-image"], "orders.xlsx", { type: "image/png" });

		expect(validateOfflineFile(file)).toBe("文件 MIME 类型与允许格式不匹配");
	});

	it("keeps database credentials out of the resource step", () => {
		const html = renderInForm((form) => (
			<DatabaseAccessStep
				form={form}
				dataSources={[source]}
				discoveredTables={[{ schema: "crm", name: "customer", type: "TABLE" }]}
				discovering={false}
				discoverError=""
				onDiscover={vi.fn()}
				onDiscoveryInputChange={vi.fn()}
			/>
		));

		expect(html).toContain("发现源表");
		expect(html).toContain("crm.customer");
		expect(html).toContain("目标表名预览");
		expect(html).not.toContain("secret-host");
		expect(html).not.toContain("root");
	});

	it("renders previously saved tables immediately in edit mode even before source discovery completes", () => {
		const html = renderInForm(
			(form) => (
				<DatabaseAccessStep
					form={form}
					dataSources={[source]}
					discoveredTables={[]}
					discovering={false}
					discoverError=""
					onDiscover={vi.fn()}
					onDiscoveryInputChange={vi.fn()}
				/>
			),
			{
				tableSelectionMode: "manual",
				selectedTables: ["rs_cloud_flower.a_afforest_account", "rs_cloud_flower.a_back_green"],
				syncPrefix: "ods_prs_",
			},
		);

		expect(html).toContain("已选 2 张源表");
		expect(html).toContain("rs_cloud_flower.a_afforest_account");
		expect(html).toContain("rs_cloud_flower.a_back_green");
		expect(html).toContain("ods_prs_a_afforest_account");
		expect(html).not.toContain("尚未发现源表");
	});

	it("renders typed API paging controls and editable target table without a raw JSON editor", () => {
		const html = renderInForm((form) => (
			<ApiAccessStep
				form={form}
				dataSources={[{ ...source, type: "api", connectorCategory: "API" }]}
				preview={null}
				previewing={false}
				onPreview={vi.fn()}
				onPreviewInputChange={vi.fn()}
			/>
		));

		expect(html).toContain("目标表名");
		expect(html).toContain("资源路径");
		expect(html).toContain("分页参数");
		expect(html).toContain("增量游标");
		expect(html).toContain("游标类型");
		expect(html).toContain("初始游标值");
		expect(html).not.toContain("回看秒数");
		expect(html).not.toContain("JSON");
		expect(html).toContain("测试并预览小样本");

		const datetimeHtml = renderInForm(
			(form) => (
				<ApiAccessStep
					form={form}
					dataSources={[{ ...source, type: "api", connectorCategory: "API" }]}
					preview={null}
					previewing={false}
					onPreview={vi.fn()}
					onPreviewInputChange={vi.fn()}
				/>
			),
			{ apiCursorType: "datetime", apiCursorInitialValue: "2026-01-01T00:00:00Z", apiCursorLookbackSeconds: 120 },
		);
		expect(datetimeHtml).toContain("回看秒数");
		expect(datetimeHtml).toContain("2026-01-01T00:00:00Z");
		expect(datetimeHtml).not.toContain("JSON");
	});

	it("renders the signed POST body, supports read-only POST sample preview table, and hides preview for PUT", () => {
		const html = renderInForm(
			(form) => (
				<ApiAccessStep
					form={form}
					dataSources={[{ ...source, type: "api", connectorCategory: "API" }]}
					preview={{
						connected: true,
						httpStatus: 200,
						sampleCount: 115,
						recordPathResolved: true,
						elapsedMs: 42,
						sampleRecords: [{ budget_code: "BG-001", budget_mny: 120000 }],
					}}
					previewing={false}
					onPreview={vi.fn()}
					onPreviewInputChange={vi.fn()}
				/>
			),
			{ apiMethod: "POST", apiResourcePath: "/nccloud/api/pim/bi/queryData", apiBodyTemplateJson: "{}" },
		);
		expect(html).toContain("请求体（JSON）");
		expect(html).toContain("用友 OPM 默认签名对应 {}");
		expect(html).toContain("记录总数路径");
		expect(html).toContain("测试并预览小样本");
		expect(html).toContain("套用用友 OPM 首期模板");
		expect(html).toContain("样本数据预览（展示前 1 条）");
		expect(html).toContain("BG-001");
		expect(html).toContain("budget_code");

		const putHtml = renderInForm(
			(form) => (
				<ApiAccessStep
					form={form}
					dataSources={[{ ...source, type: "api", connectorCategory: "API" }]}
					preview={null}
					previewing={false}
					onPreview={vi.fn()}
					onPreviewInputChange={vi.fn()}
				/>
			),
			{ apiMethod: "PUT", apiBodyTemplateJson: "{}" },
		);
		expect(putHtml).not.toContain("测试并预览小样本");
	});

	it("presents an exceeded preview budget independently of connection failure", () => {
		const html = renderInForm((form) => (
			<ApiAccessStep form={form} dataSources={[]} preview={{ previewStatus: "response_limit", message: "接口已返回响应" }}
				previewing={false} onPreview={vi.fn()} onPreviewInputChange={vi.fn()} />
		));
		expect(html).toContain("响应超过预览容量");
		expect(html).toContain("接口已返回响应");
		expect(html).not.toContain("连接未通过");
	});

	it("shows the managed upload action without asking for a classification", () => {
		const html = renderInForm((form) => (
			<FileAccessStep
				form={form}
				fileUploadResult={null}
				onFileUploadResultChange={vi.fn()}
				uploading={false}
				userClassificationRank={2}
				onUpload={vi.fn()}
			/>
		));

		expect(html).not.toContain("密级");
		expect(html).toContain("选择并上传文件");
		expect(html).not.toContain("文件密级");
		expect(html).toContain("支持 CSV / JSON / JSONL / NDJSON / LOG / TXT（最大 50MB）、XLS / XLSX（最大 20MB）");
		expect(html).not.toContain("当前用户密级未下发");
	});

	it("fails closed when the current user classification rank is unavailable", () => {
		const html = renderInForm((form) => (
			<FileAccessStep
				form={form}
				fileUploadResult={null}
				onFileUploadResultChange={vi.fn()}
				uploading={false}
				onUpload={vi.fn()}
			/>
		));

		expect(html).toContain("当前账号缺少文件上传权限");
	});

	it("extends the existing file resource step with reusable target schema mapping", () => {
		const preview = Array.from({ length: 12 }, (_, index) => [`row-${index + 1}`]);
		const html = renderInForm((form) => (
			<FileAccessStep
				form={form}
				phase="resource"
				fileUploadResult={{
					fileId: "file-1",
					fileType: "csv",
					originalName: "orders.csv",
					columns: [{ name: "order_id", label: "订单编号", type: "string" }],
					preview,
				}}
				onFileUploadResultChange={vi.fn()}
				uploading={false}
				userClassificationRank={2}
				onUpload={vi.fn()}
				targetDataSources={[target]}
				defaultDestination={{
					available: true,
					writerTypeReady: true,
					writerConfigReady: true,
					destinationName: "平台默认湖",
					writerType: "postgresqlwriter",
				}}
			/>
		));

		expect(html).toContain("字段结构定义");
		expect(html).toContain("选用已有湖表并对齐字段");
		expect(html).toContain("按 ODS 模板建表 / 对齐字段");
		expect(html).toContain("按顺序填充未匹配字段");
		expect(html).toContain("标准落库（自动建表 / 已有表兼容写入）");
		expect(html).toContain("全量重建原表");
		expect(html).not.toContain("写入已有模型表");
		expect(html).toContain("平台默认湖");
		expect(html).toContain("字段映射与数据预览");
		expect(html).toContain("第 1 列");
		expect(html).toContain("显示行数");
		expect(html).toContain("row-10");
		expect(html).not.toContain("row-11");
		expect(html).not.toContain("上传数据预览");
	});

	it("shows only the platform destination summary and scheduling policy", () => {
		const html = renderInForm((form) => (
			<LandingScheduleStep
				form={form}
				kind="database"
				targetDataSources={[target]}
				defaultDestination={{
					available: true,
					writerTypeReady: true,
					writerConfigReady: true,
					destinationName: "平台默认湖",
					writerType: "postgresqlwriter",
				}}
			/>
		));

		expect(html).toContain("平台默认湖");
		expect(html).toContain("postgresqlwriter");
		expect(html).not.toContain("保存后立即运行");
		expect(html).not.toContain("private-host");
		expect(html).not.toContain("lake_admin");
	});

	it("does not repeat the target datasource editor in the file scheduling step", () => {
		const html = renderInForm((form) => (
			<LandingScheduleStep
				form={form}
				kind="file"
				targetDataSources={[target]}
				defaultDestination={{
					available: true,
					writerTypeReady: true,
					writerConfigReady: true,
					destinationName: "平台默认湖",
					writerType: "postgresqlwriter",
				}}
			/>
		));

		expect(html).toContain("平台默认湖");
		expect(html).not.toContain("目标数据源</label>");
	});

	it("reviews real task settings without fabricated approval or revision state", () => {
		const html = renderToStaticMarkup(
			<AccessPlanReviewStep
				kind="api"
				values={{
					name: "订单 API",
					sourceDataSourceId: "source-1",
					targetDataSourceId: "target-1",
					tableSelectionMode: "manual",
					selectedTables: [],
					syncMode: "full_refresh",
					scheduleType: "manual",
					airflowEnabled: true,
					runNow: false,
					apiMethod: "GET",
					apiResourcePath: "/orders",
					fileClassification: "INTERNAL",
					fileAutoId: true,
				}}
				sourceName="CRM API"
				targetName="平台默认湖"
				fileUploadResult={null}
				apiPreview={{ connected: true, previewStatus: "snapshot_incomplete", message: "实际记录数与总数不一致" }}
			/>,
		);

		expect(html).toContain("API 小样本验证未通过");
		expect(html).toContain("实际记录数与总数不一致");
		expect(html).toContain("订单 API");
		expect(html).toContain("/orders");
		expect(html).toContain("保存并立即生效");
		expect(html).not.toContain("密级准入");
		expect(html).not.toContain("立即运行");
		expect(html).not.toContain("审批");
		expect(html).not.toContain("Revision");
		expect(html).not.toContain("质量通过");
	});

	it("presents file quality detection as optional and activates the saved plan immediately", () => {
		const html = renderToStaticMarkup(
			<AccessPlanReviewStep
				kind="file"
				values={{
					name: "预算文件入湖",
					targetDataSourceId: "target-1",
					tableSelectionMode: "manual",
					selectedTables: [],
					syncMode: "full_refresh",
					scheduleType: "manual",
					airflowEnabled: true,
					runNow: false,
					apiMethod: "GET",
					fileClassification: "INTERNAL",
					fileAutoId: true,
					fileTargetTable: "ods.project_1014",
				}}
				targetName="平台默认湖"
				fileUploadResult={{
					fileId: "file-1",
					fileType: "csv",
					originalName: "budget.csv",
					columns: [{ name: "amount", type: "string" }],
					classification: "INTERNAL",
				}}
				apiPreview={null}
			/>,
		);

		expect(html).toContain("保存并立即生效");
		expect(html).not.toContain("预检通过即自动生效");
		// S10DC-173: the confirmation summary names the target table
		expect(html).toContain("目标表");
		expect(html).toContain("ods.project_1014");
	});
});

describe("source-specific incremental controls", () => {
	it("does not ask an API incremental task for a database column", () => {
		const watch = vi
			.spyOn(Form, "useWatch")
			.mockImplementation((name) => (name === "syncMode" ? "incremental" : undefined));
		try {
			const html = renderInForm((form) => (
				<LandingScheduleStep
					form={form}
					kind="api"
					editing={false}
					targetDataSources={[target]}
					defaultDestination={{ available: true, writerTypeReady: true, writerConfigReady: true }}
				/>
			));
			expect(html).not.toContain('id="incrementalColumn"');
			expect(html).toContain("接口变更游标");
		} finally {
			watch.mockRestore();
		}
	});

	it("keeps database incremental columns in the database branch", () => {
		const watch = vi
			.spyOn(Form, "useWatch")
			.mockImplementation((name) => (name === "syncMode" ? "incremental" : undefined));
		try {
			const html = renderInForm((form) => (
				<LandingScheduleStep
					form={form}
					kind="database"
					editing={false}
					targetDataSources={[target]}
					defaultDestination={{ available: true, writerTypeReady: true, writerConfigReady: true }}
				/>
			));
			expect(html).toContain('id="incrementalColumn"');
			expect(html).not.toContain("接口变更游标");
		} finally {
			watch.mockRestore();
		}
	});
});

describe("DatabaseAccessStep interactive edit selection preservation", () => {
	let container: HTMLDivElement;
	let root: Root;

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
		container = document.createElement("div");
		document.body.appendChild(container);
		root = createRoot(container);
	});

	afterEach(async () => {
		await act(async () => root.unmount());
		container.remove();
		document.body.innerHTML = "";
	});

	it("preserves previously selected tables outside a filtered discovery list when toggling a visible row", async () => {
		let formRef!: ReturnType<typeof Form.useForm<AccessPlanFormValues>>[0];
		const onDiscoveryInputChange = vi.fn();

		function Harness() {
			const [form] = Form.useForm<AccessPlanFormValues>();
			formRef = form;
			return (
				<MemoryRouter>
					<Form
						form={form}
						initialValues={{
							tableSelectionMode: "manual",
							readerTablePattern: "a_back%",
							selectedTables: [
								"rs_cloud_flower.a_afforest_account",
								"rs_cloud_flower.a_back_green",
								"rs_cloud_flower.a_budget",
							],
						}}
					>
						<DatabaseAccessStep
							form={form}
							dataSources={[source]}
							discoveredTables={[{ schema: "rs_cloud_flower", name: "a_back_green", type: "TABLE" }]}
							discovering={false}
							discoverError=""
							onDiscover={vi.fn()}
							onDiscoveryInputChange={onDiscoveryInputChange}
						/>
					</Form>
				</MemoryRouter>
			);
		}

		await act(async () => {
			root.render(<Harness />);
		});

		expect(container.textContent).toContain("已选 3 张源表");
		expect(container.textContent).toContain("当前筛选结果外另有 2 张已选表已保留");

		const rowCheckbox = container.querySelector('tbody input[type="checkbox"]') as HTMLInputElement | null;
		expect(rowCheckbox).not.toBeNull();
		expect(rowCheckbox?.checked).toBe(true);

		await act(async () => {
			rowCheckbox?.click();
		});

		expect(formRef.getFieldValue("selectedTables")).toEqual([
			"rs_cloud_flower.a_afforest_account",
			"rs_cloud_flower.a_budget",
		]);
		expect(container.textContent).toContain("已选 2 张源表");
	});
});
