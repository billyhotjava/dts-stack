import assert from "node:assert/strict";
import test from "node:test";
import {
	defaultOwnerFields,
	deptSelectOptions,
	ownerSelectOptions,
	deptForOwner,
	ownerLeavesDept,
} from "./governanceOwnerModel.ts";

const departments = [
	{ id: 1152, code: "信息化", nameZh: "信息化", aliases: ["1152", "信息化"] },
	{ id: 1153, code: "财务部", nameZh: "财务部", aliases: ["1153", "财务部"] },
];
const people = [
	{ id: "gaoxin-id", username: "gaoxin", displayName: "高馨", deptCode: "1152", deptName: "信息化" },
	{ id: "xiezm-id", username: "xiezm", displayName: "谢志民", deptCode: "1153", deptName: "财务部" },
];

test("real directory data produces one option for each organization", () => {
	assert.deepEqual(
		deptSelectOptions(departments, "信息化", people).map((x) => x.value),
		["1152", "1153"],
	);
});
test("legacy department names and numeric IDs select the same people", () => {
	assert.deepEqual(
		ownerSelectOptions(people, "信息化", undefined, departments).map((x) => x.value),
		["gaoxin"],
	);
	assert.deepEqual(
		ownerSelectOptions(people, "1152", undefined, departments).map((x) => x.value),
		["gaoxin"],
	);
	assert.equal(deptForOwner(people, "gaoxin-id", departments), "1152");
	assert.equal(ownerLeavesDept(people, "gaoxin", "信息化", departments), false);
});
test("service identities never become selectable business owners", () => {
	assert.equal(
		ownerSelectOptions(people, undefined, "service:dts-platform-quality", departments).some((x) =>
			x.value.startsWith("service:"),
		),
		false,
	);
});
test("an existing owner without a department uses that person's department", () => {
	assert.deepEqual(
		defaultOwnerFields({ owner: "gaoxin" }, { username: "xiezm", deptCode: "1153" }, people, departments),
		{ businessOwner: "gaoxin", ownerDept: "1152" },
	);
});
test("an existing department does not acquire a different department's viewer", () => {
	assert.deepEqual(
		defaultOwnerFields({ ownerDept: "1152" }, { username: "xiezm", deptCode: "1153" }, people, departments),
		{ businessOwner: undefined, ownerDept: "1152" },
	);
});
test("a new assignment defaults to a consistent signed-in person and department", () => {
	assert.deepEqual(defaultOwnerFields({}, { username: "xiezm", deptCode: "财务部" }, people, departments), {
		businessOwner: "xiezm",
		ownerDept: "1153",
	});
});
test("a service owner remains unassigned until a person explicitly resolves ownership", () => {
	assert.deepEqual(
		defaultOwnerFields(
			{ owner: "service:dts-platform-quality" },
			{ username: "xiezm", deptCode: "1153" },
			people,
			departments,
		),
		{ businessOwner: undefined, ownerDept: undefined },
	);
});
test("duplicate department names do not merge distinct organizations", () => {
	const duplicate = [
		{ id: 1, code: "A", nameZh: "信息化" },
		{ id: 2, code: "B", nameZh: "信息化" },
	];
	assert.equal(deptSelectOptions(duplicate).length, 2);
	assert.equal(
		ownerSelectOptions([{ username: "ambiguous", deptCode: "信息化" }], "A", undefined, duplicate).length,
		0,
	);
});
