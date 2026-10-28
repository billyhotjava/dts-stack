// @vitest-environment jsdom
import { renderToStaticMarkup } from "react-dom/server";
import { afterEach, describe, expect, it, vi } from "vitest";
import type { CardData } from "../../screens/types";
import { GanttDatabaseDay } from "./GanttDatabaseDay";
import { BoardHierarchicalGanttWithModal } from "./ProjectDetailGanttModal";
import { ProjectGanttBoard } from "./ProjectGanttBoard";

const day: { now?: number; error?: string } = {};
const readDay = vi.fn((enabled: boolean) => (enabled ? { ...day } : { now: undefined, error: undefined }));
vi.mock("../utils/useEquipmentDay", async (original) => ({
	...(await original<typeof import("../utils/useEquipmentDay")>()),
	useEquipmentDay: (enabled: boolean) => readDay(enabled),
}));

afterEach(() => {
	delete day.now;
	delete day.error;
	readDay.mockClear();
});

const DATABASE_DAY = new Date(2026, 9, 28, 12).getTime();
const openTask = { name: "进行中", planDate: "2026-01-01", planEndDate: "2026-12-31", actualStartDate: "2026-01-05" };
const fromDatabase = { databaseId: 3, rows: [["x"]], cols: [{ name: "x" }] } as unknown as CardData;
const todayLine = "bg-red-500/60";

const board = (cardData: CardData | null, editor = false) =>
	renderToStaticMarkup(
		<GanttDatabaseDay cardData={cardData} editor={editor}>
			<ProjectGanttBoard tasks={[openTask] as never} />
		</GanttDatabaseDay>,
	);

describe("every gantt uses the database day (sprint108 D20, F3-T06)", () => {
	it("draws no today line without a database source and says why only in the editor", () => {
		expect(board(null, true)).toContain("数据源不是数据库，不显示今日线");
		const preview = board(null);
		expect(preview).not.toContain("数据源不是数据库");
		expect(preview).not.toContain(todayLine);
		expect(readDay).toHaveBeenCalledWith(false);
	});

	it("waits for the database day, reports a failure, then draws the today line", () => {
		expect(board(fromDatabase)).toContain("正在读取数据源当前日期…");
		day.error = "无法读取数据源当前日期，请稍后重试。";
		expect(board(fromDatabase)).toContain("无法读取数据源当前日期，请稍后重试。");
		delete day.error;
		day.now = DATABASE_DAY;
		const drawn = board(fromDatabase);
		expect(drawn).toContain(todayLine);
		expect(readDay).toHaveBeenLastCalledWith(true);
	});

	it("reads the database day for the project summary only when its source is a database", () => {
		const project = {
			rows: [["P1", "子一", "任务", "2026-01-01", "2026-12-31"]],
			cols: ["重大项目", "子项目", "任务", "计划开始日期", "计划完成日期"].map((name) => ({ name })),
		} as unknown as CardData;
		renderToStaticMarkup(<BoardHierarchicalGanttWithModal cardData={project} />);
		expect(readDay).toHaveBeenLastCalledWith(false);

		renderToStaticMarkup(<BoardHierarchicalGanttWithModal cardData={{ ...project, databaseId: 3 }} />);
		expect(readDay).toHaveBeenLastCalledWith(true);
	});
});
