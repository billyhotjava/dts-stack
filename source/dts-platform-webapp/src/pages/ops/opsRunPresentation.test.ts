import { describe, expect, it } from "vitest";
import {
	executionStepLabel,
	formatRunDuration,
	instanceStatusLabel,
	instanceTaskName,
	isManagedModelDag,
	selectLogTask,
} from "./opsRunPresentation";

describe("运维运行信息", () => {
	it("recognizes canonical release and operational DAGs without matching unrelated names", () => {
		expect(isManagedModelDag("dts_release_build_postgres_primary")).toBe(true);
		expect(isManagedModelDag("dts_plan_123")).toBe(true);
		expect(isManagedModelDag("ingestion_revision_2")).toBe(false);
	});
	it("keeps business task names and gives shared model executors a readable title", () => {
		expect(
			instanceTaskName({
				id: "1",
				dagId: "dts_release_build_postgres_primary",
				artifactName: "dts_release_build_postgres_primary",
			}),
		).toBe("模型发布构建");
		expect(instanceTaskName({ id: "1", dagId: "dts_plan_1", artifactName: "财务日加工" })).toBe("财务日加工");
	});
	it("distinguishes warnings, failures and unknown states", () => {
		expect(instanceStatusLabel("warn")).toBe("有告警");
		expect(instanceStatusLabel("upstream_failed")).toBe("上游失败");
		expect(instanceStatusLabel("future_state")).toBe("待确认");
	});
	it("formats a duration without showing NaN or raw milliseconds for long jobs", () => {
		expect(formatRunDuration(0)).toBe("0 毫秒");
		expect(formatRunDuration(90000)).toBe("1 分 30 秒");
		expect(formatRunDuration(3660000)).toBe("1 小时 1 分");
		expect(formatRunDuration(Number.NaN)).toBe("—");
	});
	it("selects the observed failure and retains its actual attempt", () => {
		const result = selectLogTask([
			{ task_id: "dbt_build", state: "success", try_number: 1 },
			{ task_id: "finalize_run", state: "failed", try_number: 3 },
		] as any);
		expect(result).toMatchObject({ task_id: "finalize_run", try_number: 3 });
		expect(executionStepLabel(result.task_id)).toBe("结束本次运行");
	});
});
