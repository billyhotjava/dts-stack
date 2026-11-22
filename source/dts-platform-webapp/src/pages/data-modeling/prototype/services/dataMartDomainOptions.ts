import { listPlanningCatalogDomains } from "./planningCatalogDomainService";

export type DataMartCategoryOption = { id: string; code: string; name: string };

/**
 * Unified data domain model: a data mart can associate with any active data domain
 * (top-level or child).
 */
export const loadDataMartCategoryOptions = async (): Promise<DataMartCategoryOption[]> => {
	const domains = await listPlanningCatalogDomains();
	return domains.map((item) => ({ id: item.id, code: item.code, name: item.name }));
};
