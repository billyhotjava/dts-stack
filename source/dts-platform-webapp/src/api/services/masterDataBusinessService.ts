import apiClient from "../apiClient";
import type {
	DefinitionAction,
	DefinitionStatus,
	ObjectDefinition,
	ObjectDefinitionCatalog,
} from "./masterDataDefinitionService";

export interface BusinessDomain {
	id: string;
	code: string | null;
	name: string;
	permissions: { edit: boolean; review: boolean; publish: boolean };
	recordPermissions: { edit: boolean; review: boolean; publish: boolean };
	maxDataLevel: string | null;
	actorId: string;
}

export interface BusinessObject {
	objectCode: string;
	domainCode: string | null;
	name: string;
	currentVersion: number | null;
	definition: ObjectDefinition | null;
}

export interface BusinessObjectScope {
	domainId: string;
	objectCode: string;
}

export type BusinessRecordValues = Record<string, string | number | boolean | null>;
export type BusinessRecordStatus = "ACTIVE" | "RETIRED";
export type BusinessRecordOperation = "UPSERT" | "RETIRE" | "RESTORE";

export interface BusinessRecordSummary {
	id: string;
	businessKey: string;
	ownerDepartmentCode: string | null;
	classification: string;
	currentVersion: number | null;
	recordStatus: BusinessRecordStatus | null;
	workflowVersion: number | null;
	workflowStatus: DefinitionStatus | null;
}

export interface BusinessRecordVersion {
	recordId: string;
	version: number;
	revision: number;
	status: DefinitionStatus;
	operation: BusinessRecordOperation;
	definitionVersion: number;
	classification: string;
	values: BusinessRecordValues;
	authorId: string | null;
	reviewerId: string | null;
	publisherId: string | null;
	reviewComment: string | null;
	createdAt: string;
	updatedAt: string;
	submittedAt: string | null;
	reviewedAt: string | null;
	publishedAt: string | null;
	baseVersion?: number | null;
	targetVersion?: number | null;
	changeComment?: string | null;
}

export interface BusinessRecordDetail {
	id: string;
	businessKey: string;
	ownerDepartmentCode?: string;
	currentVersion: number | null;
	recordStatus: BusinessRecordStatus | null;
	actorId: string;
	versions: BusinessRecordVersion[];
}

interface BusinessRecordPage {
	items: BusinessRecordSummary[];
	total: number;
	page: number;
	size: number;
}

export interface BusinessRecordInput {
	values: BusinessRecordValues;
	classification: string;
}

export type ApprovalSubjectType = "DEFINITION" | "RECORD";
export type ApprovalProvider = "BUILTIN" | "EXTERNAL";
export type ApprovalStatus = "PENDING" | "APPROVED" | "REJECTED";
export type ApprovalListScope = "review" | "mine";

export interface ApprovalTicket {
	id: string;
	subjectType: ApprovalSubjectType;
	domainId: string;
	domainName: string;
	objectCode: string;
	objectName: string;
	recordId: string | null;
	businessKey: string | null;
	version: number;
	provider: ApprovalProvider;
	status: ApprovalStatus;
	submitterId: string;
	decidedBy: string | null;
	decisionComment: string | null;
	externalRef: string | null;
	createdAt: string;
	decidedAt: string | null;
}

const base = "/master-data/business-domains";
const inlineErrors = { _skipErrorToast: true };
const objectListPath = (domainId: string) => `${base}/${encodeURIComponent(domainId)}/objects`;
const objectPath = ({ domainId, objectCode }: BusinessObjectScope) =>
	`${objectListPath(domainId)}/${encodeURIComponent(objectCode)}`;
const recordPath = (scope: BusinessObjectScope, id: string) => `${objectPath(scope)}/records/${encodeURIComponent(id)}`;

export const listMasterDataBusinessDomains = (signal: AbortSignal) =>
	apiClient.get<BusinessDomain[]>({ url: base, signal, ...inlineErrors });

export const listMasterDataApprovals = (scope: ApprovalListScope, signal: AbortSignal, provider?: "BUILTIN") =>
	apiClient.get<ApprovalTicket[]>({
		url: `${base}/approvals`,
		params: provider ? { scope, provider } : { scope },
		signal,
		...inlineErrors,
	});

export const listMasterDataBusinessObjects = (domainId: string, signal: AbortSignal) =>
	apiClient.get<BusinessObject[]>({ url: objectListPath(domainId), signal, ...inlineErrors });

export const registerBusinessObject = (domainId: string, objectCode: string, definition: ObjectDefinition) =>
	apiClient.post({ url: objectListPath(domainId), data: { objectCode, definition }, ...inlineErrors });

export const getBusinessObjectDefinitions = (scope: BusinessObjectScope, signal: AbortSignal) =>
	apiClient.get<ObjectDefinitionCatalog>({ url: `${objectPath(scope)}/definition`, signal, ...inlineErrors });

export const createBusinessObjectDefinitionVersion = (scope: BusinessObjectScope, definition: ObjectDefinition) =>
	apiClient.post<{ version: number }>({
		url: `${objectPath(scope)}/definition/versions`,
		data: definition,
		...inlineErrors,
	});

export const updateBusinessObjectDefinitionVersion = (
	scope: BusinessObjectScope,
	version: { version: number; revision: number },
	definition: ObjectDefinition,
) =>
	apiClient.put<{ version: number }>({
		url: `${objectPath(scope)}/definition/versions/${version.version}`,
		data: { revision: version.revision, definition },
		...inlineErrors,
	});

export const transitionBusinessObjectDefinition = (
	scope: BusinessObjectScope,
	version: { version: number; revision: number },
	action: DefinitionAction,
	comment?: string,
) =>
	apiClient.post<{ version: number; status: DefinitionStatus }>({
		url: `${objectPath(scope)}/definition/versions/${version.version}/${action}`,
		data: { revision: version.revision, comment },
		...inlineErrors,
	});

export const listBusinessRecords = (
	scope: BusinessObjectScope,
	params: { page: number; size: number; keyword?: string },
	signal: AbortSignal,
) => apiClient.get<BusinessRecordPage>({ url: `${objectPath(scope)}/records`, params, signal, ...inlineErrors });

export const getBusinessRecord = (scope: BusinessObjectScope, id: string, signal: AbortSignal) =>
	apiClient.get<BusinessRecordDetail>({ url: recordPath(scope, id), signal, ...inlineErrors });

export const createBusinessRecord = (scope: BusinessObjectScope, data: BusinessRecordInput & { requestId: string }) =>
	apiClient.post<BusinessRecordVersion>({ url: `${objectPath(scope)}/records`, data, ...inlineErrors });

export const reviseBusinessRecord = (
	scope: BusinessObjectScope,
	id: string,
	data: BusinessRecordInput & { baseVersion: number | null; requestId: string },
) => apiClient.post<BusinessRecordVersion>({ url: `${recordPath(scope, id)}/versions`, data, ...inlineErrors });

export const updateBusinessRecordDraft = (
	scope: BusinessObjectScope,
	id: string,
	version: number,
	data: BusinessRecordInput & { revision: number },
) =>
	apiClient.put<BusinessRecordVersion>({
		url: `${recordPath(scope, id)}/versions/${version}`,
		data,
		...inlineErrors,
	});

export const transitionBusinessRecord = (
	scope: BusinessObjectScope,
	id: string,
	version: number,
	action: DefinitionAction,
	data: { revision: number; comment?: string },
) =>
	apiClient.post<BusinessRecordVersion>({
		url: `${recordPath(scope, id)}/versions/${version}/${action}`,
		data,
		...inlineErrors,
	});

export const changeBusinessRecordLifecycle = (
	scope: BusinessObjectScope,
	id: string,
	action: "retire" | "restore",
	data: { baseVersion: number; requestId: string; targetVersion?: number; comment?: string },
) => apiClient.post<BusinessRecordVersion>({ url: `${recordPath(scope, id)}/${action}`, data, ...inlineErrors });
