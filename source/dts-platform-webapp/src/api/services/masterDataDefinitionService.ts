import apiClient from "../apiClient";

export type ObjectFieldType = "STRING" | "BOOLEAN" | "DATE" | "INTEGER" | "DECIMAL";
export type ObjectFieldReference = "ORGANIZATION" | "PERSON";

export interface ObjectDefinitionField {
	code: string;
	label: string;
	dataType: ObjectFieldType;
	maxLength: number | null;
	required: boolean;
	reference: ObjectFieldReference | null;
	allowedValues?: string[];
	description?: string | null;
}

export interface ObjectDefinition {
	name: string;
	description?: string | null;
	businessKey: string;
	minimumClassification?: string | null;
	fields: ObjectDefinitionField[];
}

export type DefinitionStatus = "DRAFT" | "IN_REVIEW" | "APPROVED" | "REJECTED" | "PUBLISHED" | "SUPERSEDED";
export type DefinitionAction = "submit" | "approve" | "reject" | "publish";

export interface DefinitionVersion {
	version: number;
	revision: number;
	status: DefinitionStatus;
	definition: ObjectDefinition;
	authorId: string | null;
	reviewerId: string | null;
	publisherId: string | null;
	reviewComment: string | null;
	createdAt: string;
	updatedAt: string;
	submittedAt: string | null;
	reviewedAt: string | null;
	publishedAt: string | null;
}

export interface ObjectDefinitionCatalog {
	objectCode: string;
	domainCode: string;
	currentVersion: number | null;
	versions: DefinitionVersion[];
	actorId: string;
	permissions: { edit: boolean; review: boolean; publish: boolean };
}

const definitionUrl = "/master-data/object-definitions/project-archive";

export function getProjectArchiveDefinitions(signal: AbortSignal): Promise<ObjectDefinitionCatalog> {
	const config = { url: definitionUrl, signal, _skipErrorToast: true };
	return apiClient.get<ObjectDefinitionCatalog>(config);
}

export function getProjectArchiveTemplate(signal: AbortSignal): Promise<ObjectDefinition> {
	const config = { url: `${definitionUrl}/template`, signal, _skipErrorToast: true };
	return apiClient.get<ObjectDefinition>(config);
}

export function createProjectArchiveVersion(definition: ObjectDefinition): Promise<DefinitionVersion> {
	const config = { url: `${definitionUrl}/versions`, data: definition, _skipErrorToast: true };
	return apiClient.post<DefinitionVersion>(config);
}

export function updateProjectArchiveVersion(
	version: Pick<DefinitionVersion, "version" | "revision">,
	definition: ObjectDefinition,
): Promise<DefinitionVersion> {
	const config = {
		url: `${definitionUrl}/versions/${version.version}`,
		data: { revision: version.revision, definition },
		_skipErrorToast: true,
	};
	return apiClient.put<DefinitionVersion>(config);
}

export function transitionProjectArchiveVersion(
	version: Pick<DefinitionVersion, "version" | "revision">,
	action: DefinitionAction,
	comment?: string,
): Promise<DefinitionVersion> {
	const config = {
		url: `${definitionUrl}/versions/${version.version}/${action}`,
		data: { revision: version.revision, comment },
		_skipErrorToast: true,
	};
	return apiClient.post<DefinitionVersion>(config);
}
