// @vitest-environment node
import { readFileSync } from "node:fs";
import { describe, expect, it } from "vitest";

/**
 * Sprint108 D19/D20: every gantt judges "today" by the database day. The PC clock must not come back into these
 * files; `new Date(value)` stays allowed, `new Date()` and `Date.now()` do not.
 */
const GANTT_FILES = [
	"./components/ProjectGanttBoard.tsx",
	"./components/HierarchicalGantt.tsx",
	"./components/GanttTimeline.tsx",
	"./components/EquipmentGanttDates.tsx",
	"./components/equipmentGanttDates.helpers.ts",
	"./components/ProjectDetailGanttModal.tsx",
	"./components/GanttDatabaseDay.tsx",
	"./utils/equipmentGanttAdapter.ts",
	"./utils/equipmentRuntimeStatus.ts",
	"./utils/projectGanttRows.ts",
	"./utils/majorProjectAggregator.ts",
	"./utils/useEquipmentDay.ts",
	"../screens/renderers/echarts/plainGanttOption.ts",
	"../screens/renderers/echarts/PlainGanttChart.tsx",
];

describe("gantt files never read the PC clock", () => {
	it.each(GANTT_FILES)("%s", (path) => {
		const source = readFileSync(new URL(path, import.meta.url), "utf8");
		expect(source).not.toMatch(/Date\.now\(\)/);
		expect(source).not.toMatch(/new Date\(\s*\)/);
	});
});
