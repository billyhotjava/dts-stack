// @vitest-environment jsdom
import { beforeEach, describe, expect, it, vi } from "vitest";
import type { IngestionTaskDTO } from "@/api/ingestion";
import type { AccessPlanFormValues } from "./accessPlan.types";

const mocks = vi.hoisted(() => ({
	selections: vi.fn(),
	getDefaultDestinationStatus: vi.fn(),
	getTask: vi.fn(),
	updateTask: vi.fn(),
	admitTask: vi.fn(),
	createTask: vi.fn(),
	discoverTables: vi.fn(),
}));

vi.mock("@/api/services/dataSourcesService", () => ({
	default: { selections: mocks.selections },
}));

vi.mock("@/api/ingestion", async (importOriginal) => {
	const actual = await importOriginal<typeof import("@/api/ingestion")>();
	return {
		...actual,
		ingestionTaskAPI: {
			...actual.ingestionTaskAPI,
			getDefaultDestinationStatus: mocks.getDefaultDestinationStatus,
			getTask: mocks.getTask,
			updateTask: mocks.updateTask,
			admitTask: mocks.admitTask,
			discoverTables: mocks.discoverTables,
		},
	};
});

vi.mock("@/api/platformApi", async (importOriginal) => {
	const actual = await importOriginal<typeof import("@/api/platformApi")>();
	return { ...actual, createIngestionTask: mocks.createTask };
});

import { ModelTargetColumnsError } from "./shared/modelTargetFileColumns";
import {
	loadAccessPlanBootstrap,
	loadAccessPlanEdit,
	loadAccessPlanInitialization,
	MODEL_TARGET_UNAVAILABLE_MESSAGE,
	resolveUserClassificationRank,
	safeAccessPlanErrorMessage,
	saveAccessPlan,
} from "./useAccessPlanWizard";

const values: AccessPlanFormValues = {
	name: "客户表入湖",
	sourceDataSourceId: "source-1",
	targetDataSourceId: "target-1",
	readerType: "mysqlreader",
	tableSelectionMode: "manual",
	selectedTables: ["crm.customer"],
	syncMode: "full_refresh",
	scheduleType: "manual",
	airflowEnabled: true,
	runNow: false,
	apiMethod: "GET",
	fileClassification: "INTERNAL",
	fileAutoId: true,
};

const destination = {
	available: true,
	writerTypeReady: true,
	writerConfigReady: true,
	writerType: "postgresqlwriter",
	destinationName: "默认湖",
};

describe("resolveUserClassificationRank", () => {
	it("accepts person_level from direct and identity-provider attribute payloads", () => {
		expect(resolveUserClassificationRank({ person_level: "GENERAL" })).toBe(2);
		expect(resolveUserClassificationRank({ person_level: "IMPORTANT" })).toBe(3);
		expect(resolveUserClassificationRank({ attributes: { person_level: "IMPORTANT" } })).toBe(3);
		expect(resolveUserClassificationRank({ attributes: { person_level: ["CORE"] } })).toBe(3);
	});

	it("uses the highest valid classification across conflicting and multi-value claims", () => {
		expect(resolveUserClassificationRank({ dataLevel: "INTERNAL", person_level: "CORE" })).toBe(3);
		expect(resolveUserClassificationRank({ attributes: { person_level: ["INTERNAL", "CORE"] } })).toBe(3);
		expect(resolveUserClassificationRank({ maxDataLevel: "SECRET" })).toBe(2);
		expect(resolveUserClassificationRank({ person_level: "INTERNAL" })).toBeUndefined();
		expect(resolveUserClassificationRank({ person_level: "UNKNOWN" })).toBeUndefined();
	});
});

describe("safeAccessPlanErrorMessage", () => {
	it("shows why a model binding must stay, as the ingestion service words it (S10DC-237)", () => {
		const error = Object.assign(new Error("Request failed with status code 409"), {
			response: {
				data: {
					detail:
						"MODEL_INGESTION_TARGET_BINDING_REQUIRED：该任务关联的模型仍在使用，不能改为新建目标表；模型归档后才可以解除关联，或改选其他模型表",
				},
			},
		});
		expect(safeAccessPlanErrorMessage(error, "保存失败")).toBe(
			"该任务关联的模型仍在使用，不能改为新建目标表；模型归档后才可以解除关联，或改选其他模型表",
		);
		expect(safeAccessPlanErrorMessage(new Error(MODEL_TARGET_UNAVAILABLE_MESSAGE), "保存失败")).toBe(
			MODEL_TARGET_UNAVAILABLE_MESSAGE,
		);
	});

	it("shows the model table field mismatch as written", () => {
		const error = new ModelTargetColumnsError(["字段 seq_no 的类型 double 不能写入模型字段类型 varchar(500)"]);
		expect(safeAccessPlanErrorMessage(error, "保存失败")).toBe(
			"文件字段与绑定的模型表不一致：字段 seq_no 的类型 double 不能写入模型字段类型 varchar(500)。请在“资源定义”步骤核对字段对应关系。",
		);
	});

	it("uses data classification wording for safe current and legacy file validation errors", () => {
		for (const message of [
			"请选择有效的数据密级",
			"请选择有效的文件密级",
			"数据密级已变更，请按当前密级重新上传",
			"文件密级已变更，请按当前密级重新上传",
			"缺少文件密级封存，请重新上传文件",
		]) {
			expect(safeAccessPlanErrorMessage(new Error(message), "保存失败")).toBe(message.replace(/文件密级/g, "数据密级"));
		}
		expect(safeAccessPlanErrorMessage(new Error("文件密级 SECRET; token=sensitive-value"), "保存失败")).toBe(
			"保存失败",
		);
		expect(safeAccessPlanErrorMessage(new Error("CLASSIFICATION_SEAL_STALE"), "保存失败")).toContain(
			"数据密级记录已变化",
		);
	});

	it("shows the safe database authentication guidance and rejects raw JDBC details", () => {
		expect(
			safeAccessPlanErrorMessage(new Error("数据库认证失败，请检查用户名、密码及来源 IP 授权"), "源表发现失败"),
		).toBe("数据库认证失败，请检查用户名、密码及来源 IP 授权");
		expect(
			safeAccessPlanErrorMessage(
				new Error("Access denied for user 'sensitive-user' (using password: YES)"),
				"源表发现失败",
			),
		).toBe("源表发现失败");
	});
});

describe("database save recovery", () => {
	it("rejects a missing source before all-table discovery", async () => {
		await expect(
			saveAccessPlan({
				kind: "database",
				values: { ...values, sourceDataSourceId: undefined, tableSelectionMode: "all" },
				defaultDestination: destination,
				existingTask: null,
			}),
		).rejects.toThrow("请选择数据库连接");
		expect(mocks.discoverTables).not.toHaveBeenCalled();
		expect(mocks.createTask).not.toHaveBeenCalled();
	});

	it("reuses the persisted draft after admission fails", async () => {
		mocks.createTask.mockResolvedValue({ taskId: 31 });
		mocks.admitTask.mockRejectedValueOnce(new Error("TARGET_ASSET_UNRESOLVED")).mockResolvedValueOnce({ id: 31 });
		const onTaskSaved = vi.fn();
		const input = {
			kind: "database" as const,
			values,
			defaultDestination: destination,
			existingTask: null,
			onTaskSaved,
		};
		await expect(saveAccessPlan(input)).rejects.toThrow("任务草稿 31 已保存，但尚未生效");
		expect(onTaskSaved).toHaveBeenCalledWith(31);
		mocks.getTask.mockResolvedValue({
			id: 31,
			name: "客户表入湖",
			sourceType: "mysqlreader",
			sourceDataSourceId: "source-1",
			sourceConfig: {},
		});
		mocks.updateTask.mockResolvedValue({ id: 31 });
		await expect(saveAccessPlan({ ...input, resumeTaskId: 31 })).resolves.toEqual({ taskId: 31, updated: true });
		expect(mocks.createTask).toHaveBeenCalledTimes(1);
		expect(mocks.updateTask).toHaveBeenCalledTimes(1);
	});

	it("freezes all-table discovery on both create and edit", async () => {
		mocks.discoverTables.mockResolvedValue([
			{ schema: "prs", name: "customer" },
			{ schema: "prs", name: "contract" },
		]);
		mocks.createTask.mockResolvedValue({ taskId: 32 });
		mocks.admitTask.mockResolvedValue({ id: 32 });
		const input = {
			kind: "database" as const,
			values: {
				...values,
				tableSelectionMode: "all" as const,
				selectedTables: [],
				readerSchema: "prs",
				readerTablePattern: "c%",
			},
			defaultDestination: destination,
			existingTask: null,
		};
		await saveAccessPlan(input);
		expect(mocks.createTask).toHaveBeenCalledWith(
			expect.objectContaining({
				streams: expect.objectContaining({ selection: "manual", include: ["prs.customer", "prs.contract"] }),
			}),
		);
		mocks.updateTask.mockResolvedValue({ id: 32 });
		await saveAccessPlan({ ...input, editId: 32, existingTask: { id: 32 } as IngestionTaskDTO });
		expect(mocks.updateTask).toHaveBeenCalledWith(
			32,
			expect.objectContaining({
				tableMapping: [
					{ source: "prs.customer", target: "customer" },
					{ source: "prs.contract", target: "contract" },
				],
				syncSchedule: "manual",
			}),
		);
	});

	it("does not save an empty or colliding source selection", async () => {
		mocks.discoverTables.mockResolvedValue([]);
		await expect(
			saveAccessPlan({
				kind: "database",
				values: { ...values, tableSelectionMode: "all" },
				defaultDestination: destination,
				existingTask: null,
			}),
		).rejects.toThrow("未发现可用表");
		await expect(
			saveAccessPlan({
				kind: "database",
				values: { ...values, selectedTables: ["a.customer", "b.customer"] },
				defaultDestination: destination,
				existingTask: null,
			}),
		).rejects.toThrow("目标表名称重复");
		expect(mocks.createTask).not.toHaveBeenCalled();
	});
});

beforeEach(() => {
	vi.clearAllMocks();
	mocks.selections.mockImplementation(async (params?: { capability?: string }) => {
		if (params?.capability === "DBT_TARGET") {
			return {
				capability: "DBT_TARGET",
				defaultDataSourceId: "target-1",
				items: [{ id: "target-1", name: "默认湖", type: "postgresql", recommended: true }],
			};
		}
		return {
			capability: "INGESTION_SOURCE",
			items: [
				{ id: "source-1", name: "CRM", type: "mysql" },
				{ id: "api-1", name: "CRM API", type: "api", connectorCategory: "API" },
			],
		};
	});
	mocks.getDefaultDestinationStatus.mockResolvedValue(destination);
	mocks.admitTask.mockImplementation(async (id: number) => ({ id, status: "active" }));
});

describe("loadAccessPlanBootstrap", () => {
	it("loads managed sources, target selections and the read-only default summary", async () => {
		const result = await loadAccessPlanBootstrap();

		expect(result.dataSources).toHaveLength(2);
		expect(result.targetDataSources[0].id).toBe("target-1");
		expect(result.defaultTargetDataSourceId).toBe("target-1");
		expect(result.defaultDestination?.destinationName).toBe("默认湖");
		expect(mocks.selections.mock.calls).toEqual([[{ capability: "INGESTION_SOURCE" }], [{ capability: "DBT_TARGET" }]]);
	});
});

describe("loadAccessPlanEdit", () => {
	it("restores an existing same-kind API task for editing", async () => {
		const oldTask: IngestionTaskDTO = {
			id: 12,
			name: "订单 API",
			sourceType: "httpreader",
			sourceDataSourceId: "api-1",
			sourceConfig: { resource: { resourceId: "orders", path: "/orders", method: "GET" } },
			destinationType: "postgresqlwriter",
			destinationConfig: { targetDataSourceId: "target-1" },
			syncMode: "full_refresh",
		};
		mocks.getTask.mockResolvedValue(oldTask);

		const result = await loadAccessPlanEdit(12, "api");

		expect(result.task).toBe(oldTask);
		expect(result.values.name).toBe("订单 API");
		expect(result.values.apiResourcePath).toBe("/orders");
	});

	it("rejects a cross-kind edit instead of silently converting the task", async () => {
		mocks.getTask.mockResolvedValue({
			id: 13,
			name: "客户库",
			sourceType: "mysqlreader",
			sourceConfig: {},
			syncMode: "full_refresh",
		});

		await expect(loadAccessPlanEdit(13, "file")).rejects.toThrow("任务类型为数据库接入");
	});
});

describe("loadAccessPlanInitialization", () => {
	it("does not finish edit initialization until both bootstrap and the existing task are loaded", async () => {
		let resolveTask!: (task: IngestionTaskDTO) => void;
		mocks.getTask.mockReturnValue(
			new Promise<IngestionTaskDTO>((resolve) => {
				resolveTask = resolve;
			}),
		);
		let settled = false;
		const initialization = loadAccessPlanInitialization(12, "api").then((result) => {
			settled = true;
			return result;
		});
		await Promise.resolve();
		await Promise.resolve();
		expect(settled).toBe(false);

		resolveTask({
			id: 12,
			name: "订单 API",
			sourceType: "httpreader",
			sourceConfig: { resource: { resourceId: "orders", path: "/orders", method: "GET" } },
			syncMode: "full_refresh",
		});
		const result = await initialization;

		expect(result.bootstrap.defaultTargetDataSourceId).toBe("target-1");
		expect(result.edit?.task.id).toBe(12);
	});
});

describe("saveAccessPlan", () => {
	it("updates a database plan and activates it within the same save flow", async () => {
		const oldTask: IngestionTaskDTO = {
			id: 14,
			name: "旧名称",
			sourceType: "mysqlreader",
			sourceDataSourceId: "source-1",
			sourceConfig: {},
			syncMode: "full_refresh",
			createdBy: "operator",
		};
		mocks.updateTask.mockImplementation(async (_id, dto) => dto);

		const result = await saveAccessPlan({
			kind: "database",
			values,
			defaultDestination: destination,
			existingTask: oldTask,
			editId: 14,
		});

		expect(result.taskId).toBe(14);
		expect(result.updated).toBe(true);
		expect(mocks.updateTask).toHaveBeenCalledWith(
			14,
			expect.objectContaining({ name: "客户表入湖", createdBy: "operator" }),
		);
		expect(mocks.admitTask).toHaveBeenCalledWith(14);
	});

	it("creates and activates a database plan within the same save flow", async () => {
		mocks.createTask.mockResolvedValue({ taskId: 21 });

		const result = await saveAccessPlan({
			kind: "database",
			values,
			defaultDestination: destination,
			existingTask: null,
		});

		expect(result).toEqual({ taskId: 21, updated: false });
		expect(mocks.createTask).toHaveBeenCalledWith(expect.objectContaining({ name: "客户表入湖" }));
		expect(mocks.admitTask).toHaveBeenCalledWith(21);
	});

	it("creates and activates a file plan without requiring an optional quality check", async () => {
		mocks.createTask.mockResolvedValue({ taskId: 22 });

		const result = await saveAccessPlan({
			kind: "file",
			values,
			defaultDestination: destination,
			existingTask: null,
			fileUploadResult: {
				fileId: "file-1",
				fileType: "csv",
				originalName: "customers.csv",
				columns: [{ name: "id", type: "string" }],
				classification: "INTERNAL",
				classificationSeal: {
					sealId: "seal-1",
					subjectType: "FILE",
					subjectKey: "ingestion-upload:file-1",
					effectiveLevel: "INTERNAL",
					snapshotVersion: 1,
					checksum: "0123456789abcdef",
					sealedAt: "2026-08-04T00:00:00Z",
				},
				fieldClassifications: { id: "INTERNAL" },
			},
		});

		expect(result).toEqual({ taskId: 22, updated: false });
		expect(mocks.admitTask).toHaveBeenCalledWith(22);
	});

	it("never falls back to create while an edit task is still unavailable", async () => {
		await expect(
			saveAccessPlan({
				kind: "database",
				values,
				defaultDestination: destination,
				existingTask: null,
				editId: 99,
			}),
		).rejects.toThrow("编辑任务尚未加载完成");

		expect(mocks.createTask).not.toHaveBeenCalled();
		expect(mocks.updateTask).not.toHaveBeenCalled();
	});

	it("never updates a different task when the edit route changes", async () => {
		const oldTask: IngestionTaskDTO = {
			id: 14,
			name: "旧名称",
			sourceType: "mysqlreader",
			sourceDataSourceId: "source-1",
			sourceConfig: {},
			syncMode: "full_refresh",
		};

		await expect(
			saveAccessPlan({
				kind: "database",
				values,
				defaultDestination: destination,
				existingTask: oldTask,
				editId: 15,
			}),
		).rejects.toThrow("编辑任务尚未加载完成");

		expect(mocks.createTask).not.toHaveBeenCalled();
		expect(mocks.updateTask).not.toHaveBeenCalled();
	});

	it("never updates a stale edit task from a new-task route", async () => {
		const staleTask: IngestionTaskDTO = {
			id: 14,
			name: "旧名称",
			sourceType: "mysqlreader",
			sourceDataSourceId: "source-1",
			sourceConfig: {},
			syncMode: "full_refresh",
		};

		await expect(
			saveAccessPlan({
				kind: "database",
				values,
				defaultDestination: destination,
				existingTask: staleTask,
			}),
		).rejects.toThrow("新建任务上下文尚未初始化");

		expect(mocks.createTask).not.toHaveBeenCalled();
		expect(mocks.updateTask).not.toHaveBeenCalled();
	});
});

describe("access save diagnostics (S10DC-218/219)", () => {
	it.each([
		["plain proxy-envelope error", new Error("接入配置不能包含明文凭据，请使用托管连接或密钥引用")],
		[
			"HTTP safe message",
			Object.assign(new Error("Request failed with status code 400"), {
				response: {
					status: 400,
					data: {
						status: 400,
						code: "INGESTION_HTTP_ERROR",
						message: "接入配置不能包含明文凭据，请使用托管连接或密钥引用",
					},
				},
			}),
		],
		[
			"known code with unsafe detail",
			Object.assign(new Error("Request failed with status code 400"), {
				response: {
					status: 400,
					data: {
						code: "INGESTION_RAW_CREDENTIALS_FORBIDDEN",
						detail: "password=never-display; jdbc:postgresql://internal-host/private",
					},
				},
			}),
		],
	])("uses a static safe explanation for %s", (_label, error) => {
		expect(safeAccessPlanErrorMessage(error, "保存失败")).toBe("接入配置不能包含明文凭据，请使用托管连接或密钥引用");
	});

	it.each([
		["proxy message", new Error("目标表已存在，新建模式不会覆盖已有表。请选择已有模型表或更换新表名。")],
		[
			"HTTP safe message",
			Object.assign(new Error("Request failed with status code 409"), {
				response: {
					status: 409,
					data: {
						status: 409,
						code: "INGESTION_FILE_TARGET_EXISTS",
						message: "目标表已存在，新建模式不会覆盖已有表。请选择已有模型表或更换新表名。",
					},
				},
			}),
		],
	])("shows the fixed safe existing-table guidance (%s)", (_label, error) => {
		expect(safeAccessPlanErrorMessage(error, "保存失败")).toBe(
			"目标表已存在，新建模式不会覆盖已有表。请选择已有模型表或更换新表名。",
		);
	});

	it.each([
		[
			"proxy message",
			new Error(
				"目标表已被其他接入任务使用，一张落地表只能由一个任务写入。请更换新表名；如果这张表是模型贴源表，可把写入目标改为“追加写入已有模型表”。",
			),
		],
		[
			"HTTP safe message",
			Object.assign(new Error("Request failed with status code 409"), {
				response: {
					status: 409,
					data: {
						status: 409,
						code: "INGESTION_FILE_TARGET_IN_USE",
						message:
							"目标表已被其他接入任务使用，一张落地表只能由一个任务写入。请更换新表名；如果这张表是模型贴源表，可把写入目标改为“追加写入已有模型表”。",
					},
				},
			}),
		],
	])("explains a landing table already written by another task (%s)", (_label, error) => {
		expect(safeAccessPlanErrorMessage(error, "保存失败")).toBe(
			"目标表已被其他接入任务使用，一张落地表只能由一个任务写入。请更换新表名；如果这张表是模型贴源表，可把写入目标改为“追加写入已有模型表”。",
		);
	});

	it("keeps the raw in-use reason, which names another task, off the page", () => {
		expect(
			safeAccessPlanErrorMessage(
				new Error(
					"目标表 public.ods_budget_v2 已被入湖任务“项目预算1”（ID 33）使用；一张落地表只能由一个任务写入，请换一个表名，或先删除原任务",
				),
				"保存失败",
			),
		).toBe("保存失败");
	});

	it.each([
		{
			response: {
				status: 400,
				data: {
					code: "INGESTION_HTTP_ERROR",
					detail: "SQL exception: password=never-display; select * from private_table",
				},
			},
		},
		Object.assign(new Error("SQL exception: password=never-display; SELECT * FROM private_table"), {
			response: { status: 500, data: { detail: "SQLSTATE 42P07: relation already exists" } },
		}),
		new Error("接入配置不能包含明文凭据，请使用托管连接或密钥引用 password=never-display"),
		new Error(
			"目标表 public.ods_patent_register 已存在，且不是本任务建的；“新建目标表”不会覆盖已有表。请换一个表名，或改用“全量重建原表”并确认",
		),
		Object.assign(new Error("Request failed with status code 409"), {
			response: {
				status: 409,
				data: {
					detail:
						"目标表 public.ods_patent_register 已存在，且不是本任务建的；“新建目标表”不会覆盖已有表。请换一个表名，或改用“全量重建原表”并确认",
				},
			},
		}),
		new Error("目标表已存在，新建模式不会覆盖已有表。请选择已有模型表或更换新表名。 password=never-display"),
		Object.assign(new Error("请求状态冲突"), {
			response: { status: 409, data: { code: "HTTP_409", detail: "SQLSTATE 42P07 password=never-display" } },
		}),
		new Error(
			"目标表 public.ods_patent_register 已存在，且不是本任务建的；“新建目标表”不会覆盖已有表。请换一个表名，或改用“全量重建原表”并确认 password=never-display",
		),
	])("does not expose unknown or augmented backend details", (error) => {
		expect(safeAccessPlanErrorMessage(error, "保存失败；当前输入已保留")).toBe("保存失败；当前输入已保留");
	});

	it("keeps a create rejection distinct from an already-saved draft and preserves its input", async () => {
		const error = new Error("接入配置不能包含明文凭据，请使用托管连接或密钥引用");
		mocks.createTask.mockRejectedValueOnce(error);
		const onTaskSaved = vi.fn();
		const input = {
			kind: "database" as const,
			values: { ...values },
			defaultDestination: destination,
			existingTask: null,
			onTaskSaved,
		};
		const before = JSON.stringify(input.values);
		await expect(saveAccessPlan(input)).rejects.toBe(error);
		expect(safeAccessPlanErrorMessage(error, "保存失败")).toBe("接入配置不能包含明文凭据，请使用托管连接或密钥引用");
		expect(mocks.admitTask).not.toHaveBeenCalled();
		expect(onTaskSaved).not.toHaveBeenCalled();
		expect(JSON.stringify(input.values)).toBe(before);
	});

	it("keeps the saved draft number and safe reason when activation fails", async () => {
		mocks.createTask.mockResolvedValueOnce({ taskId: 31 });
		mocks.admitTask.mockRejectedValueOnce(
			new Error("目标表已存在，新建模式不会覆盖已有表。请选择已有模型表或更换新表名。"),
		);
		const onTaskSaved = vi.fn();
		let failure: unknown;
		try {
			await saveAccessPlan({
				kind: "database",
				values,
				defaultDestination: destination,
				existingTask: null,
				onTaskSaved,
			});
		} catch (error) {
			failure = error;
		}
		const message = safeAccessPlanErrorMessage(failure, "保存失败");
		expect(message).toContain("任务草稿 31 已保存，但尚未生效");
		expect(message).toContain("请选择已有模型表或更换新表名");
		expect(message).not.toContain("public.ods_patent_register");
		expect(message).not.toContain("全量重建");
		expect(onTaskSaved).toHaveBeenCalledWith(31);
	});
});
