// @vitest-environment jsdom
import { Form } from "antd";
import { act } from "react";
import { createRoot, type Root } from "react-dom/client";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { ingestionTaskAPI, type ManagedFileUploadResult } from "@/api/ingestion";
import * as platformApi from "@/api/platformApi";
import { FileAccessStep } from "./FileAccessStep";
import { ResBatchProgress } from "./ResBatchProgress";
import { ResCaseHistory } from "./ResCaseHistory";
import { ResProjectPicker } from "./ResCaseSelector";
import { type ResBatchItem, resBatchApi } from "./resBatchApi";
import { resCases } from "./resCases";

const targetTable = "public.ods_wind_res_series_one";

const model = {
	projectId: "p1",
	modelId: "m1",
	planId: "plan1",
	planName: "风场一",
	name: "设计仿真",
	table: targetTable,
};
const legacy = { projectId: "legacy", name: "历史来源", table: "public.legacy" };

function preview(name: string): ManagedFileUploadResult {
	const channels = ["GenPwr", "Time"].map((code, index) => ({
		variable: {
			code,
			description: index ? "时间" : "发电功率",
			field: index ? "time_s" : "genpwr",
			unit: index ? "(s)" : "(kW)",
			group: index ? "时间" : "发电机",
			status: "DEFINED",
		},
		sourceColumn: index + 1,
		count: 2,
		zeros: 0,
		first: 1,
		last: 2,
		min: 1,
		max: 2,
		mean: 1.5,
	}));
	return {
		fileId: name,
		originalName: name,
		fileHash: "b".repeat(64),
		fileType: "res",
		encrypted: true,
		classification: "INTERNAL",
		classificationSeal: {
			subjectType: "FILE",
			fileId: name,
			fileChecksum: "b".repeat(64),
			subjectKey: name,
			sealId: "file-seal",
			sealedAt: "2026-12-15T00:00:00Z",
			snapshotVersion: 1,
			effectiveLevel: "INTERNAL",
			fileFloor: "INTERNAL",
			checksum: "a".repeat(64),
		},
		fieldClassifications: { genpwr: "INTERNAL", time_s: "INTERNAL" },
		columns: channels.map((c) => ({ name: c.variable.field, type: "double" })),
		preview: [
			["3306", "50.0"],
			["3307", "50.1"],
		],
		resProfile: {
			landingMode: "RES_APPEND",
			templateVersion: "RES-01",
			dictionaryVersion: "test",
			channels,
			firstDataLine: 4,
			firstStep: 0.1,
			stepMismatchCount: 0,
			rowCount: 2,
			startTime: 50,
			endTime: 50.1,
			notProvided: [],
		},
	};
}

function Harness({ rank = 2 }: { rank?: number }) {
	const [form] = Form.useForm();
	return (
		<Form form={form} initialValues={{ fileClassification: "INTERNAL" }}>
			<FileAccessStep
				form={form}
				targetDataSources={[{ id: "pg-1", type: "POSTGRESQL", name: "专项库" }]}
				resMode
				fileUploadResult={null}
				onFileUploadResultChange={vi.fn()}
				uploading={false}
				userClassificationRank={rank}
				onUpload={vi.fn()}
			/>
		</Form>
	);
}

describe("RES manual preview", () => {
	let root: Root;
	let host: HTMLDivElement;
	beforeEach(async () => {
		vi.stubGlobal("IS_REACT_ACT_ENVIRONMENT", true);
		vi.spyOn(resCases, "projects").mockResolvedValue([model]);
		vi.spyOn(resCases, "lookup").mockImplementation(async (_source, _table, _name, _hash, caseKey) => ({
			suggestion: { caseKey, segments: [], match: "NEW" },
			cases: [],
		}));
		vi.stubGlobal("matchMedia", () => ({
			matches: false,
			addListener() {},
			removeListener() {},
			addEventListener() {},
			removeEventListener() {},
		}));
		host = document.createElement("div");
		document.body.appendChild(host);
		root = createRoot(host);
		await act(async () => root.render(<Harness />));
	});
	afterEach(async () => {
		await act(async () => root.unmount());
		host.remove();
		vi.restoreAllMocks();
		vi.unstubAllGlobals();
	});
	const choose = async (...names: string[]) => {
		const input = host.querySelector("input[type=file]") as HTMLInputElement;
		Object.defineProperty(input, "files", {
			configurable: true,
			value: names.map((name) => new File([name === "empty.res" ? "" : "test"], name, { type: "text/plain" })),
		});
		await act(async () => {
			input.dispatchEvent(new Event("change", { bubbles: true }));
		});
	};
	const button = (text: string) => {
		const result = Array.from(host.querySelectorAll("button")).find((el) =>
			el.textContent?.replaceAll(" ", "").includes(text),
		);
		if (!result) throw new Error(`缺少按钮 ${text}`);
		return result;
	};
	const click = async (text: string) => act(async () => button(text).click());

	it("shows twenty defined channels before pending channels without changing source positions", async () => {
		const file = preview("channels.res");
		const profile = file.resProfile;
		if (!profile) throw new Error("缺少测试文件的 RES 预览");
		const [defined] = profile.channels;
		profile.notProvided = [
			{ code: "PRPSurge", description: "纵荡", unit: "(m)", field: "", group: "平台运动", status: "RESERVED" },
		];
		profile.channels = [
			{ ...defined, variable: { ...defined.variable, code: "RootFxc1", status: "PENDING", description: "待释义" } },
			...Array.from({ length: 20 }, (_, i) => ({
				...defined,
				sourceColumn: i + 2,
				variable: { ...defined.variable, code: `Defined${i + 1}` },
			})),
		];
		vi.spyOn(ingestionTaskAPI, "uploadAndParseFile").mockResolvedValue(file);
		await choose("channels.res");
		await click("上传并解析");
		expect(host.textContent).toContain("文件已解析 21 列，其中已释义 20 列，待释义 1 列");
		expect(host.textContent).toContain("字典另有 1 个预留变量，原文件中无对应列");
		expect(host.textContent).toContain("全文件统计（共 21 列）");
		expect(host.textContent).toContain("已选 0 / 21 列");
		const rows = () =>
			Array.from(host.querySelectorAll('button[aria-label^="核对 "]'), (button) =>
				Array.from(button.closest("tr")?.querySelectorAll("td") ?? [], (cell) => cell.textContent?.trim()).slice(0, 2),
			);
		expect(rows()).toEqual(Array.from({ length: 20 }, (_, i) => [String(i + 2), `Defined${i + 1}`]));
		const pageTwo = host.querySelector<HTMLElement>('li[title="2"]');
		expect(pageTwo).not.toBeNull();
		await act(async () => pageTwo?.click());
		expect(rows()).toEqual([["1", "RootFxc1"]]);
	});

	it(
		"submits only checked valid files, recovers a lost registration response and retries only the failed execution",
		{ timeout: 30000 },
		async () => {
			vi.spyOn(ingestionTaskAPI, "uploadAndParseFile").mockImplementation(async (file) => {
				if (file.name === "bad.res") throw new Error("第 5 行：第 2 列 GenPwr");
				const data = preview(file.name);
				if (data.resProfile) Object.assign(data.resProfile, { rowCount: 6001, endTime: 650 });
				return data;
			});
			const create = vi
				.spyOn(platformApi, "createIngestionTask")
				.mockResolvedValueOnce({ task: { id: 310 } })
				.mockResolvedValueOnce({ task: { id: 311 } })
				.mockRejectedValueOnce(new Error("timeout"));
			const admit = vi.spyOn(ingestionTaskAPI, "admitTask");
			const execute = vi
				.spyOn(ingestionTaskAPI, "executeTaskAsync")
				.mockImplementation(async (taskId) => ({ taskId, executionId: taskId + 500, status: "preparing" }));
			const retry = vi
				.spyOn(ingestionTaskAPI, "retryExecutionAsync")
				.mockResolvedValue({ taskId: 311, executionId: 912, status: "preparing" });
			const rows: ResBatchItem[] = ["A", "B", "C"].map((key, i) => ({
				taskId: 310 + i,
				fileId: `${key}.res`,
				fileName: `${key}.res`,
				caseKey: key,
				revisionId: key,
				state: i === 0 ? "VERIFIED" : i === 1 ? "FAILED" : "DRAFT",
				executionId: i === 2 ? undefined : 810 + i,
			}));
			const read = vi.spyOn(resBatchApi, "read").mockRejectedValueOnce(new Error("timeout")).mockResolvedValue(rows);
			await choose("A.res", "B.res", "C.res", "bad.res");
			await click("上传并解析");
			expect(host.textContent).toContain("专项库");
			expect(host.textContent).toContain(targetTable);
			expect(resCases.projects).toHaveBeenCalledWith("pg-1", "import");
			await click("选择全部合格项");
			expect(button("确认批量入库").disabled).toBe(true);
			const check = Array.from(host.querySelectorAll("label"))
				.find((l) => l.textContent?.includes("时间范围和目标模型"))
				?.querySelector("input") as HTMLInputElement;
			await act(async () => check.click());
			await click("确认批量入库");
			expect(create).toHaveBeenCalledTimes(3);
			expect(read).toHaveBeenCalledTimes(1);
			const batch = read.mock.calls[0][0];
			expect(batch).toMatch(/^[0-9a-f-]{36}$/);
			for (const [request] of create.mock.calls) {
				expect(request.source.config._resCase).toMatchObject({
					batchId: batch,
					modelId: "m1",
					planId: "plan1",
					projectId: "p1",
				});
				expect(request.destination.config.table).toEqual([targetTable]);
			}
			expect(execute.mock.calls.map(([id]) => id)).toEqual([310, 311]);
			expect(admit).not.toHaveBeenCalled();
			expect(execute.mock.invocationCallOrder[0]).toBeGreaterThan(create.mock.invocationCallOrder[2]);
			expect(host.textContent).toContain("请先刷新批次");
			expect(button("选择全部合格项").disabled).toBe(true);
			await click("刷新批次");
			expect(host.textContent).toContain("任务 #312");
			expect(host.textContent).toContain("解析未通过 1 份");
			expect(host.textContent).toContain("成功 1 份 · 失败 1 份");
			expect(button("选择全部合格项").disabled).toBe(true);
			await click("重试此项");
			const confirm = document.body.querySelector(".ant-popconfirm .ant-btn-primary") as HTMLButtonElement;
			await act(async () => confirm.click());
			expect(retry).toHaveBeenCalledExactlyOnceWith(311, 811, { mode: "FAILED_ONLY" }, "res-retry-311-811");
			expect(create).toHaveBeenCalledTimes(3);
			expect(execute).toHaveBeenCalledTimes(2);
			const replacement = Array.from(host.querySelectorAll("input[type=file]")).at(-1) as HTMLInputElement;
			Object.defineProperty(replacement, "files", {
				configurable: true,
				value: [new File(["corrected"], "fixed.res", { type: "text/plain" })],
			});
			await act(async () => {
				replacement.dispatchEvent(new Event("change", { bubbles: true }));
			});
			expect(host.textContent).toContain("fixed.res");
			await click("上传并解析");
			expect(button("选择全部合格项").disabled).toBe(false);
			expect(host.textContent).toContain("可选 1 份");
		},
	);
	it(
		"reopens a batch and retries only terminal failures while retaining the original task for execution",
		{ timeout: 15000 },
		async () => {
			const rows: ResBatchItem[] = (
				["VERIFIED", "RUNNING", "FAILED", "ISOLATED", "FAILED", "ACCEPTED", "VERIFYING"] as const
			).map((state, i) => ({
				taskId: 10 + i,
				fileId: `file-${i}`,
				fileName: `${i}.res`,
				caseKey: String(i),
				revisionId: String(i),
				state,
				executionId: state === "ACCEPTED" ? undefined : 20 + i,
			}));
			vi.spyOn(resBatchApi, "read").mockResolvedValue(rows);
			const retry = vi
				.spyOn(ingestionTaskAPI, "retryExecutionAsync")
				.mockRejectedValueOnce(new Error("timeout"))
				.mockResolvedValueOnce({ executionId: 40 });
			const resume = vi
				.spyOn(ingestionTaskAPI, "executeTaskAsync")
				.mockResolvedValue({ taskId: 15, executionId: 41, status: "preparing" });
			await act(async () => root.render(<ResBatchProgress batchId="batch" />));
			await click("重试全部失败项");
			const confirm = () =>
				Array.from(document.body.querySelectorAll<HTMLButtonElement>(".ant-popconfirm .ant-btn-primary")).at(
					-1,
				) as HTMLButtonElement;
			await act(async () => confirm().click());
			expect(retry.mock.calls.map(([task, execution]) => [task, execution])).toEqual([
				[12, 22],
				[14, 24],
			]);
			expect(host.textContent).toContain("#12 的操作未确认");
			await click("继续原任务");
			await act(async () => confirm().click());
			expect(resume).toHaveBeenCalledExactlyOnceWith(15, "res-15-file-5");
		},
	);
	it(
		"links to data modeling, only selects a bound source model and clears it on revocation",
		{ timeout: 20000 },
		async () => {
			vi.spyOn(ingestionTaskAPI, "uploadAndParseFile").mockResolvedValue(preview("first.res"));
			vi.mocked(resCases.projects).mockResolvedValue([legacy]);
			const submit = vi.spyOn(platformApi, "createIngestionTask");
			await choose("first.res");
			await click("上传并解析");
			expect(host.textContent).toContain("暂无可导入的 RES 模型");
			expect(host.querySelector('a[href="/data-modeling/dimensions/workbench"]')?.textContent).toBe("数据建模");
			expect(host.textContent).not.toMatch(/密级|定密|INTERNAL|新建项目|新建 RES 项目|历史来源/);
			expect(resCases.lookup).not.toHaveBeenCalled();
			vi.mocked(resCases.projects).mockResolvedValue([model]);
			await click("刷新模型");
			expect(host.textContent).toContain("风场一 · 设计仿真");
			expect(host.textContent).toContain(`专项库 · ${targetTable}`);
			expect(resCases.lookup).toHaveBeenCalledWith("pg-1", targetTable, "first.res", expect.any(String), "first");
			expect(submit).not.toHaveBeenCalled();
			vi.mocked(resCases.projects).mockResolvedValue([]);
			await click("刷新模型");
			expect(host.textContent).not.toContain("风场一");
			expect(host.textContent).toContain("暂无可导入的 RES 模型");
			expect(button("确认入库").disabled).toBe(true);
		},
	);

	it("does not auto-select a model when another source is unavailable", async () => {
		vi.mocked(resCases.projects).mockRejectedValueOnce(new Error("unavailable"));
		const change = vi.fn();
		await act(async () =>
			root.render(
				<ResProjectPicker
					targets={[
						{ id: "pg-1", type: "POSTGRESQL", name: "专项库" },
						{ id: "pg-2", type: "POSTGRESQL", name: "仿真库" },
					]}
					disabled={false}
					onChange={change}
				/>,
			),
		);
		expect(host.textContent).toContain("模型查询失败");
		expect(host.textContent).not.toContain("暂无可导入");
		expect(change).not.toHaveBeenCalled();
		vi.mocked(resCases.projects).mockResolvedValueOnce([]);
		await click("刷新模型");
		expect(change).toHaveBeenCalledWith({ ...model, sourceId: "pg-2" });
	});

	it("keeps historical sources readable for analysis", async () => {
		vi.mocked(resCases.projects).mockResolvedValue([legacy]);
		const change = vi.fn();
		await act(async () =>
			root.render(
				<ResProjectPicker
					targets={[{ id: "pg-1", type: "POSTGRESQL", name: "专项库" }]}
					disabled={false}
					purpose="read"
					onChange={change}
				/>,
			),
		);
		expect(resCases.projects).toHaveBeenCalledWith("pg-1", "read");
		expect(change).toHaveBeenCalledWith({ ...legacy, sourceId: "pg-1" });
	});

	it(
		"blocks a same-name file until the user links an exact current version or changes model",
		{ timeout: 25000 },
		async () => {
			const file = preview("case_A.res");
			if (file.resProfile) Object.assign(file.resProfile, { rowCount: 6001, endTime: 650 });
			vi.spyOn(ingestionTaskAPI, "uploadAndParseFile").mockResolvedValue(file);
			vi.mocked(resCases.projects).mockResolvedValue([
				{ ...model, table: "public.ods_wind_res_series" },
				{
					...model,
					projectId: "p2",
					modelId: "m2",
					planId: "plan2",
					planName: "风场二",
					table: "project2.ods_wind_res_series",
				},
			]);
			vi.mocked(resCases.lookup).mockResolvedValueOnce({
				suggestion: { caseKey: "case_A", segments: ["case", "A"], match: "SAME_NAME" },
				cases: [{ caseId: "c1", caseKey: "case_A", currentRevisionId: "r1", version: 1, pending: false, taskId: 81 }],
			});
			const create = vi.spyOn(platformApi, "createIngestionTask").mockRejectedValue(new Error("RES_REVISION_CONFLICT"));
			await choose("case_A.res");
			await click("上传并解析");
			const option = async (label: string, name: string) => {
				const select = host
					.querySelector(`[aria-label="${label}"]`)
					?.closest(".ant-select")
					?.querySelector(".ant-select-selector");
				await act(async () => {
					select?.dispatchEvent(new MouseEvent("mousedown", { bubbles: true }));
				});
				const item = document.body.querySelector(`[title="${name}"]`) as HTMLElement;
				await act(async () => item.click());
			};
			await option("目标数据模型", "风场一 · 设计仿真 · 专项库 · public.ods_wind_res_series");
			const check = () => Array.from(host.querySelectorAll('input[type="checkbox"]')).at(-1) as HTMLInputElement;
			expect(check().disabled).toBe(true);
			await click("作为新修订");
			expect(host.textContent).toContain("当前 V1");
			await act(async () => check().click());
			await click("确认入库");
			expect(create.mock.calls[0][0].source.config._resCase).toMatchObject({
				projectId: "p1",
				modelId: "m1",
				planId: "plan1",
				caseKey: "case_A",
				caseId: "c1",
				expectedCurrentRevisionId: "r1",
			});
			await option("目标数据模型", "风场二 · 设计仿真 · 专项库 · project2.ods_wind_res_series");
			expect(host.textContent).not.toContain("当前 V1");
			expect(host.textContent).toContain("新建独立算例");
			expect(check().checked).toBe(false);
			expect(resCases.lookup).toHaveBeenLastCalledWith(
				"pg-1",
				"project2.ods_wind_res_series",
				"case_A.res",
				file.fileHash,
				"case_A",
			);
		},
	);
	it("shows the current and superseded versions with their original tasks", async () => {
		const item = { fileName: "case_A.res", createdAt: "2026-12-15T00:00:00Z", createdBy: "tester", rows: 6001 };
		vi.spyOn(resCases, "history").mockResolvedValue([
			{ ...item, version: 2, previousRevisionId: "r1", status: "EFFECTIVE", taskId: 92, revisionId: "r2" },
			{ ...item, version: 1, status: "SUPERSEDED", taskId: 91, revisionId: "r1" },
		]);
		await act(async () =>
			root.render(<ResCaseHistory source="pg-1" table="public.ods_wind_res_series" caseId="case1" />),
		);
		expect(host.textContent).toContain("当前生效");
		expect(host.textContent).toContain("历史版本");
		expect(host.querySelector('a[href="/foundation/data-sources/access/91"]')).toBeTruthy();
		expect(host.querySelector("tbody tr[data-row-key=r2]")?.textContent).toContain("V2V1");
	});
	it("does not upload on selection, removal or invalid input", async () => {
		const api = vi.spyOn(ingestionTaskAPI, "uploadAndParseFile");
		await choose("test.RES", "empty.res");
		expect(host.textContent).toContain("不能上传空文件");
		await click("移除");
		expect(button("上传并解析").disabled).toBe(true);
		await click("清空队列");
		expect(api).not.toHaveBeenCalled();
	});
	it(
		"serializes requests, keeps the next file after a failure, and retries only that file",
		{ timeout: 15000 },
		async () => {
			let done!: (result: ManagedFileUploadResult) => void;
			const api = vi
				.spyOn(ingestionTaskAPI, "uploadAndParseFile")
				.mockImplementationOnce(
					() =>
						new Promise((resolve) => {
							done = resolve;
						}),
				)
				.mockRejectedValueOnce(new Error("/private/path 第 5 行：第 1 列 Time 非法"))
				.mockImplementation(async (file) => preview(file.name));
			await choose("one.res", "two.RES", "three.res");
			await click("上传并解析");
			expect(api).toHaveBeenCalledTimes(1);
			expect(api.mock.calls[0][1]).toEqual({ classification: "INTERNAL", previewLimit: 20 });
			await act(async () => done(preview("one.res")));
			expect(api.mock.calls.map(([file]) => file.name)).toEqual(["one.res", "two.RES", "three.res"]);
			expect(host.textContent).toContain("第 5 行");
			expect(host.textContent).not.toContain("/private");
			expect(host.textContent).toContain("已预览 2 份");
			expect(host.textContent).not.toMatch(/密级|定密|INTERNAL/);
			expect(host.querySelector('input[aria-label="原文件行号"]')?.getAttribute("value")).toBe("4");
			expect(
				Array.from(host.querySelectorAll("tr")).some(
					(row) =>
						Array.from(row.querySelectorAll("td"))
							.map((cell) => cell.textContent)
							.join("|") === "4|50.0|3306",
				),
			).toBe(true);
			await click("重试");
			expect(api.mock.calls.map(([file]) => file.name)).toEqual(["one.res", "two.RES", "three.res", "two.RES"]);
			expect(host.textContent).toContain("已预览 3 份");
		},
	);
	it("keeps work conditions local to each file when switching between previews", { timeout: 15000 }, async () => {
		vi.spyOn(ingestionTaskAPI, "uploadAndParseFile").mockImplementation(async (file) => preview(file.name));
		await choose("one.res", "two.res");
		await click("上传并解析");
		const condition = () => host.querySelector('input[aria-label="工况说明"]') as HTMLInputElement;
		await act(async () => {
			Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, "value")?.set?.call(condition(), "工况 A");
			condition().dispatchEvent(new Event("input", { bubbles: true }));
		});
		expect(condition().value).toBe("工况 A");
		await click("查看");
		expect(condition().value).toBe("");
		await click("查看");
		expect(condition().value).toBe("工况 A");
	});
	it.each(["DRAFT", "ACCEPTED"] as const)(
		"resumes %s using the original task and file without admission",
		async (state) => {
			const admit = vi.spyOn(ingestionTaskAPI, "admitTask");
			const execute = vi
				.spyOn(ingestionTaskAPI, "executeTaskAsync")
				.mockResolvedValue({ taskId: 3, executionId: 11, status: "preparing" });
			await resBatchApi.resume({
				state,
				taskId: 3,
				fileId: "saved",
				fileName: "a.res",
				revisionId: "r1",
				caseKey: "a",
			});
			expect(admit).not.toHaveBeenCalled();
			expect(execute).toHaveBeenCalledWith(3, "res-3-saved");
		},
	);
	it("keeps old ingestion servers in preview mode", async () => {
		const file = preview("old.res");
		if (file.resProfile) delete file.resProfile.landingMode;
		vi.spyOn(ingestionTaskAPI, "uploadAndParseFile").mockResolvedValue(file);
		await choose("old.res");
		await click("上传并解析");
		expect(host.textContent).toContain("当前接入服务仅支持 RES 预览");
		expect(host.textContent).not.toContain("单文件确认入库");
	});
	it(
		"requires independent coverage and continues a blocked execution without recreating the task",
		{ timeout: 20000 },
		async () => {
			vi.spyOn(ingestionTaskAPI, "uploadAndParseFile").mockResolvedValue(preview("case_A.res"));
			const create = vi.spyOn(platformApi, "createIngestionTask").mockResolvedValue({ task: { id: 310 } });
			const admit = vi.spyOn(ingestionTaskAPI, "admitTask");
			const execute = vi
				.spyOn(ingestionTaskAPI, "executeTaskAsync")
				.mockRejectedValueOnce(new Error("execution unavailable"))
				.mockResolvedValueOnce({ taskId: 310, executionId: 805, status: "preparing" });
			const read = vi
				.spyOn(ingestionTaskAPI, "getExecution")
				.mockResolvedValue({ id: 805, taskId: 310, status: "success", rowsWritten: 2 });
			await choose("case_A.res");
			await click("上传并解析");
			expect(create).not.toHaveBeenCalled();
			expect(button("确认入库").disabled).toBe(true);
			const input = async (label: string, value: string) => {
				const el = host.querySelector(`input[aria-label="${label}"]`) as HTMLInputElement;
				await act(async () => {
					Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, "value")?.set?.call(el, value);
					el.dispatchEvent(new Event("input", { bubbles: true }));
				});
			};
			expect(host.textContent).toContain("专项库");
			expect(host.textContent).toContain(targetTable);
			expect(resCases.projects).toHaveBeenCalledWith("pg-1", "import");
			const confirm = () => Array.from(host.querySelectorAll('input[type="checkbox"]')).at(-1) as HTMLInputElement;
			expect(confirm().disabled).toBe(true);
			await input("预期终点", "50.1");
			await input("预期行数", "2");
			await act(async () => confirm().click());
			await input("工况说明", "已核对");
			expect(button("确认入库").disabled).toBe(true);
			await act(async () => confirm().click());
			await click("确认入库");
			expect(create).toHaveBeenCalledWith(
				expect.objectContaining({
					draft: true,
					runNow: false,
					source: expect.objectContaining({
						config: expect.objectContaining({
							_fileType: "res",
							_fileLanding: expect.objectContaining({ mode: "RES_APPEND", targetDataSourceId: "pg-1", targetTable }),
							_resCase: expect.objectContaining({
								projectId: "p1",
								modelId: "m1",
								planId: "plan1",
								caseKey: "case_A",
								coverage: expect.objectContaining({ expectedRows: 2, confirmed: true }),
							}),
						}),
					}),
				}),
			);
			expect(host.textContent).toContain("任务 #310");
			await click("继续原任务");
			expect(create).toHaveBeenCalledTimes(1);
			expect(admit).not.toHaveBeenCalled();
			expect(host.textContent).not.toMatch(/准入|审批/);
			expect(execute.mock.calls).toEqual([
				[310, "res-310-case_A.res"],
				[310, "res-310-case_A.res"],
			]);
			expect(host.textContent).not.toContain("已核验入库");
			await click("刷新执行结果");
			expect(read).toHaveBeenCalledWith(310, 805);
			expect(host.textContent).toContain("已核验入库，共 2 行");
		},
	);
	it("stops the remaining queue and clears results on an authorization change", async () => {
		let done!: (result: ManagedFileUploadResult) => void;
		const api = vi.spyOn(ingestionTaskAPI, "uploadAndParseFile").mockImplementation(
			() =>
				new Promise((resolve) => {
					done = resolve;
				}),
		);
		await choose("a.res", "b.res");
		await click("上传并解析");
		await click("停止后续上传");
		await act(async () => done(preview("a.res")));
		expect(api).toHaveBeenCalledTimes(1);
		expect(host.textContent).toContain("待上传");
		await act(async () => root.render(<Harness rank={0} />));
		expect(host.textContent).not.toContain("a.res");
		expect(button("选择RES文件").disabled).toBe(true);
	});
	it("does not display preview values without a matching seal", async () => {
		vi.spyOn(ingestionTaskAPI, "uploadAndParseFile").mockResolvedValue({
			...preview("a.res"),
			classificationSeal: undefined,
		});
		await choose("a.res");
		await click("上传并解析");
		expect(host.textContent).toContain("文件校验未完成");
		expect(host.textContent).not.toContain("3306");
	});
	it("rejects a mismatched hash without exposing the returned samples", async () => {
		vi.spyOn(ingestionTaskAPI, "uploadAndParseFile").mockResolvedValue({
			...preview("wrong.res"),
			fileHash: "c".repeat(64),
		});
		await choose("wrong.res");
		await click("上传并解析");
		expect(host.textContent).toContain("文件校验信息不匹配");
		expect(host.textContent).not.toContain("3306");
	});
	it("ignores late results and stops before the next upload when the queue is replaced", async () => {
		let finish!: (result: ManagedFileUploadResult) => void;
		const api = vi.spyOn(ingestionTaskAPI, "uploadAndParseFile").mockImplementation(
			() =>
				new Promise((resolve) => {
					finish = resolve;
				}),
		);
		await choose("old.res", "second.res");
		await click("上传并解析");
		await act(async () => root.render(<Harness rank={1} />));
		await act(async () => finish(preview("old.res")));
		expect(api).toHaveBeenCalledTimes(1);
		expect(host.textContent).not.toContain("old.res");
		expect(host.textContent).not.toContain("3306");
	});
});
