export type ModelRelationshipIntent = {
	dimensionModelSpecId: string;
	dimensionRevision: number;
	dimensionChecksum: string;
	cardinality: "ONE_TO_ONE" | "MANY_TO_ONE" | "ONE_TO_MANY";
	keys: { factField: string; dimensionField: string }[];
	referenceCheck: boolean;
	nullPolicy: "IGNORE" | "FAIL";
};
export const relationshipIntentsFromSettings = (settings?: Record<string, unknown>): ModelRelationshipIntent[] => {
	const value = settings?.relationshipIntents;
	if (value == null) return [];
	if (!Array.isArray(value) || value.length > 32) throw new Error("已保存的模型关系意图格式无效");
	return value.map((row) => {
		if (
			!row ||
			typeof row.dimensionModelSpecId !== "string" ||
			!Number.isInteger(row.dimensionRevision) ||
			typeof row.dimensionChecksum !== "string" ||
			!Array.isArray(row.keys)
		)
			throw new Error("已保存的模型关系身份不完整");
		return { ...row, keys: row.keys.map((key: ModelRelationshipIntent["keys"][number]) => ({ ...key })) };
	});
};
