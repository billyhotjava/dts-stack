import { z } from "zod";
import type { ObjectDefinition } from "@/api/services/masterDataDefinitionService";

const fieldCode = z.string().regex(/^[a-z][a-z0-9_]{0,63}$/);
const objectCode = z.string().regex(/^[A-Z][A-Z0-9_]{0,63}$/);
const message = z.string().trim().min(1).max(200);
const field = z.object({
	code: fieldCode,
	label: z.string().trim().min(1).max(120),
	dataType: z.enum(["STRING", "BOOLEAN", "DATE", "INTEGER", "DECIMAL"]),
	required: z.boolean(),
	maxLength: z.number().int().min(1).max(4096).nullable().default(null),
	reference: z.enum(["ORGANIZATION", "PERSON"]).nullable().default(null),
	allowedValues: z
		.array(z.string())
		.nullable()
		.optional()
		.transform((values) => values ?? []),
	description: z.string().nullable().optional(),
	precision: z.number().int().min(1).max(38).nullable().optional(),
	scale: z.number().int().min(0).max(38).nullable().optional(),
	minValue: z.string().nullable().optional(),
	maxValue: z.string().nullable().optional(),
	pattern: z.string().max(128).nullable().optional(),
});
const rule = z.discriminatedUnion("type", [
	z.object({
		type: z.literal("REQUIRED_WHEN"),
		field: fieldCode,
		when: z.object({
			field: fieldCode,
			op: z.enum(["EQ", "IN", "NOT_EMPTY"]),
			values: z.array(z.union([z.string(), z.number(), z.boolean()])).default([]),
		}),
		message,
	}),
	z.object({
		type: z.literal("COMPARE"),
		left: fieldCode,
		op: z.enum(["LT", "LE", "EQ", "GE", "GT"]),
		right: fieldCode,
		message,
	}),
]);
const definitionFile = z.object({
	name: z.string().trim().min(1).max(120),
	description: z.string().nullable().optional(),
	businessKey: fieldCode,
	ownerDepartmentField: fieldCode,
	classificationField: fieldCode.nullable().optional(),
	minimumClassification: z.enum(["INTERNAL", "SECRET", "CONFIDENTIAL"]).nullable().optional(),
	fields: z.array(field).min(1).max(100),
	rules: z
		.array(rule)
		.max(50)
		.nullable()
		.optional()
		.transform((rules) => rules ?? []),
});
const registrationFile = z.object({ objectCode, definition: definitionFile });
export type DefinitionRegistration = { objectCode?: string; definition: ObjectDefinition };

export function parseObjectDefinitionFile(content: string): DefinitionRegistration {
	let data: unknown;
	try {
		data = JSON.parse(content.replace(/^\uFEFF/, ""));
	} catch (error) {
		throw new Error("无法读取 JSON 定义，请检查文件格式。", { cause: error });
	}

	const wrapped = typeof data === "object" && data !== null && "definition" in data;
	const parsed = wrapped ? registrationFile.safeParse(data) : definitionFile.safeParse(data);
	if (!parsed.success) {
		const path = parsed.error.issues[0]?.path.join(".");
		throw new Error(path ? `定义文件字段 ${path} 无效。` : "定义文件必须包含对象定义。");
	}
	return "definition" in parsed.data ? parsed.data : { definition: parsed.data };
}
