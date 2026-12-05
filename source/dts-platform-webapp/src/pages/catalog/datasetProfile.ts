import { formatNumber } from "@/utils/format";

export type DatasetFieldProfile = {
	nullCount?: number;
	valuesCount?: number;
	distinctCount?: number;
	uniqueCount?: number;
	timestamp?: number;
};

type DatasetProfileColumn = { id?: string; name?: string; profileJson?: string };

function parseRecord(value: unknown): Record<string, unknown> | undefined {
	if (typeof value !== "string") return undefined;
	try {
		const record: unknown = JSON.parse(value);
		if (record && typeof record === "object" && !Array.isArray(record)) return record as Record<string, unknown>;
	} catch {
		// Historical metadata may be malformed. Only recognized fields can be displayed.
	}
	return undefined;
}

function readCount(value: unknown): number | undefined {
	return typeof value === "number" && Number.isSafeInteger(value) && value >= 0 ? value : undefined;
}

function readTimestamp(value: unknown): number | undefined {
	const timestamp = readCount(value);
	return timestamp !== undefined && timestamp > 0 && Number.isFinite(new Date(timestamp).getTime())
		? timestamp
		: undefined;
}

export function readDatasetFieldProfile(value: unknown): DatasetFieldProfile | undefined {
	const record = parseRecord(value);
	if (!record) return undefined;
	const nullCount = readCount(record.nullCount);
	const distinctCount = readCount(record.distinctCount);
	const uniqueCount = readCount(record.uniqueCount);
	if (nullCount === undefined && distinctCount === undefined && uniqueCount === undefined) return undefined;
	return {
		nullCount,
		valuesCount: readCount(record.valuesCount),
		distinctCount,
		uniqueCount,
		timestamp: readTimestamp(record.timestamp),
	};
}

export function datasetFieldProfiles(
	visibleColumns: DatasetProfileColumn[],
	profileColumns: DatasetProfileColumn[],
): ReadonlyMap<string, DatasetFieldProfile> {
	const byId = new Map(profileColumns.map((column) => [column.id, column]));
	const visibleNameCounts = new Map<string, number>();
	const sourceByName = new Map<string, DatasetProfileColumn | undefined>();
	for (const column of visibleColumns) {
		if (column.name) visibleNameCounts.set(column.name, (visibleNameCounts.get(column.name) ?? 0) + 1);
	}
	for (const column of profileColumns) {
		if (column.name) sourceByName.set(column.name, sourceByName.has(column.name) ? undefined : column);
	}
	const profiles = new Map<string, DatasetFieldProfile>();
	for (const { id, name } of visibleColumns) {
		if (!id) continue;
		const exactColumn = byId.get(id);
		const source = exactColumn ?? (name && visibleNameCounts.get(name) === 1 ? sourceByName.get(name) : undefined);
		const profile = readDatasetFieldProfile(source?.profileJson);
		if (profile) profiles.set(id, profile);
	}
	return profiles;
}

export function readDatasetTableProfile(value: unknown) {
	const record = parseRecord(value);
	const sampleType = record?.profileSampleType;
	const sampleSize = record?.profileSample;
	const sampled =
		typeof sampleSize === "number" &&
		Number.isFinite(sampleSize) &&
		sampleSize > 0 &&
		((sampleType === "PERCENTAGE" && sampleSize <= 100) ||
			(sampleType === "ROWS" && Number.isSafeInteger(sampleSize)));
	return {
		rowCount: readCount(record?.rowCount),
		columnCount: readCount(record?.columnCount),
		timestamp: readTimestamp(record?.timestamp),
		profileSample: sampled ? sampleSize : undefined,
		profileSampleType: sampled ? sampleType : undefined,
	};
}

export function datasetProfileSampleLabel(profile: ReturnType<typeof readDatasetTableProfile>): string | undefined {
	if (profile.profileSample === undefined) return undefined;
	if (profile.profileSampleType === "ROWS") return `抽样，最多 ${formatNumber(profile.profileSample)} 行`;
	if (profile.profileSample === 100) return "全量";
	return `抽样 ${formatNumber(profile.profileSample)}%`;
}

export function datasetMetadataDiagnostics(value: unknown): string | undefined {
	const record = parseRecord(value);
	if (!record) return undefined;
	const metadata = Object.fromEntries(
		["id", "name", "fullyQualifiedName", "tableType", "serviceType"].flatMap((key) =>
			typeof record[key] === "string" ? [[key, record[key]]] : [],
		),
	);
	return Object.keys(metadata).length ? JSON.stringify(metadata) : undefined;
}
