import api from "@/api/apiClient";
import type { ModelSpecStageGate } from "@/api/modelSpecApi";

export type DefinitionModelRef = { modelSpecId: string; revision: number; checksum: string };
export type DefinitionPublication = {
	id: string;
	model: DefinitionModelRef;
	actorId: string;
	comment: string;
	publishedAt: string;
};
export type DefinitionPublicationFact = {
	schemaVersion: 1;
	owner: "MODELING_DEFINITION";
	modelSpecId: string;
	state: "UNPUBLISHED" | "PUBLISHED" | "WITHDRAWN";
	savedDefinition: DefinitionModelRef;
	lastEventId: string | null;
	currentPublication: DefinitionPublication | null;
	canPublish: boolean;
	canWithdraw: boolean;
	observedAt: string;
};
export type DefinitionPublicationVersion = {
	publication: DefinitionPublication;
	withdrawn: boolean;
	withdrawnAt: string | null;
	canWithdraw: boolean;
};
export type DefinitionPublicationPage = {
	modelSpecId: string;
	content: DefinitionPublicationVersion[];
	nextBeforePublicationId: string | null;
	observedAt: string;
};
export type PublishDefinitionCommand = {
	revision: number;
	checksum: string;
	expectedEventId: string | null;
	idempotencyKey: string;
	comment: string;
};
export type WithdrawDefinitionCommand = { expectedEventId: string | null; idempotencyKey: string; comment: string };
export type DefinitionCommandResult = {
	command: {
		id: string;
		action: "PUBLISH" | "WITHDRAW";
		publicationId: string;
		definition: DefinitionModelRef;
		headAfterId: string | null;
		actorId: string;
		comment: string;
		createdAt: string;
	};
	currentFact: DefinitionPublicationFact;
	replayed: boolean;
};
export type DefinitionRules = { scope: "DEFINITION_RULES"; rules: ModelSpecStageGate };
const path = (id: string) => `/modeling/model-specs/${encodeURIComponent(id)}`;

export const getDefinitionPublication = (id: string) =>
	api.get<DefinitionPublicationFact>({ url: `${path(id)}/definition-publication`, _skipErrorToast: true } as Parameters<
		typeof api.get
	>[0]);
export const getDefinitionPublications = (id: string, beforePublicationId?: string | null) =>
	api.get<DefinitionPublicationPage>({
		url: `${path(id)}/definition-publications`,
		params: { limit: 20, ...(beforePublicationId == null ? {} : { beforePublicationId }) },
		_skipErrorToast: true,
	} as Parameters<typeof api.get>[0]);
export const getDefinitionRules = (id: string) =>
	api.get<DefinitionRules>({ url: `${path(id)}/definition-rules`, _skipErrorToast: true } as Parameters<
		typeof api.get
	>[0]);
export const publishDefinition = (id: string, data: PublishDefinitionCommand) =>
	api.post<DefinitionCommandResult>({
		url: `${path(id)}/definition-publications`,
		data,
		_skipErrorToast: true,
	} as Parameters<typeof api.post>[0]);
export const withdrawDefinition = (id: string, publicationId: string, data: WithdrawDefinitionCommand) =>
	api.post<DefinitionCommandResult>({
		url: `${path(id)}/definition-publications/${encodeURIComponent(publicationId)}/withdraw`,
		data,
		_skipErrorToast: true,
	} as Parameters<typeof api.post>[0]);
