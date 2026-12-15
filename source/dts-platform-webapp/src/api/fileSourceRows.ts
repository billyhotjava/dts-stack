import api from "./apiClient";

export type FileSourceCell = {
	columnIndex: number;
	address: string | null;
	type: string;
	value: string | null;
	formula: string | null;
	cachedType: string | null;
	numberFormat: string | null;
};

export type FileSourceRow = {
	fileId: string;
	fileChecksum: string;
	fileType: string;
	sheetName: string | null;
	sheetIndex: number | null;
	rowNumber: number;
	rowNumberKind: "WORKSHEET_ROW" | "CSV_RECORD" | "RES_PHYSICAL_LINE";
	headerCells: FileSourceCell[];
	cells: FileSourceCell[];
};

export type FileSourceRowRequest = {
	fileId: string;
	fileChecksum: string;
	rowNumber: number;
	sheetName?: string;
	sheetIndex?: number;
};

export const lookupFileSourceRow = (data: FileSourceRowRequest) =>
	api.post<FileSourceRow>({ url: "/ingestion/files/source-rows/lookup", data });
