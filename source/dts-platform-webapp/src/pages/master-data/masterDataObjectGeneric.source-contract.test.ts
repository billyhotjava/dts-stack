import { readFileSync, readdirSync } from "node:fs";
import { expect, test } from "vitest";

const OBJECT_SPECIFIC_CODE =
	/\b(?:PROJECT_ARCHIVE|MDM_SUPPLIER|MDM_CONTRACT|resp_dept_code|cycle_start_date|cycle_end_date|signing_stage_code)\b|ProjectArchive|project-archive/;

test("master data pages and API clients use the published definition instead of object-specific code", () => {
	const pages = new URL("./", import.meta.url);
	const services = new URL("../../api/services/", import.meta.url);
	const sources = [
		...readdirSync(pages, { recursive: true })
			.filter((path) => /\.tsx?$/.test(path) && !path.includes(".test."))
			.map((path) => new URL(path, pages)),
		...readdirSync(services)
			.filter((path) => /^masterData.*\.ts$/.test(path) && !path.includes(".test."))
			.map((path) => new URL(path, services)),
	];
	const violations = sources.flatMap((source) => {
		const match = readFileSync(source, "utf8").match(OBJECT_SPECIFIC_CODE);
		return match ? [`${source.pathname}: ${match[0]}`] : [];
	});

	expect(violations).toEqual([]);
});
