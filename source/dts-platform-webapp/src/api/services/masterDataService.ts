import apiClient from "../apiClient";

export interface MasterDataOrganization {
	id: string;
	parentId: string | null;
	code: string | null;
	name: string;
	enabled: boolean;
}

export interface MasterDataPerson {
	id: string;
	personCode: string;
	name: string | null;
	deptCode: string | null;
	organizationName: string | null;
	enabled: boolean;
}

interface MasterDataPeoplePage {
	items: MasterDataPerson[];
	total: number;
}

interface MasterDataPeopleQuery {
	page: number;
	size: number;
	keyword?: string;
	orgId?: string;
	referenceOnly?: boolean;
}

export function listMasterDataOrganizations(
	signal: AbortSignal,
	referenceOnly?: boolean,
): Promise<MasterDataOrganization[]> {
	const config = {
		url: "/master-data/organizations",
		params: referenceOnly ? { referenceOnly } : undefined,
		signal,
		_skipErrorToast: true,
	};
	return apiClient.get<MasterDataOrganization[]>(config);
}

export function listMasterDataPeople(
	params: MasterDataPeopleQuery,
	signal: AbortSignal,
): Promise<MasterDataPeoplePage> {
	const config = { url: "/master-data/people", params, signal, _skipErrorToast: true };
	return apiClient.get<MasterDataPeoplePage>(config);
}
