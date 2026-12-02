import apiClient from "@/api/apiClient";

export type MetamodelCategory = "TECHNICAL" | "BUSINESS" | "OPERATIONAL";
export type MetamodelValueType = "STRING" | "NUMBER" | "BOOLEAN" | "DATE" | "ENUM" | "REF";
export type MetamodelCardinality = "ONE_TO_ONE" | "ONE_TO_MANY" | "MANY_TO_ONE" | "MANY_TO_MANY";

export interface MetamodelType {
	id: string;
	code: string;
	name: string;
	category: MetamodelCategory | string;
	parentTypeCode?: string | null;
	description?: string | null;
	builtin: boolean;
	enabled: boolean;
	createdBy?: string | null;
	createdDate?: string | null;
	lastModifiedBy?: string | null;
	lastModifiedDate?: string | null;
}

export interface MetamodelTypePayload {
	code?: string;
	name: string;
	category: MetamodelCategory | string;
	parentTypeCode?: string | null;
	description?: string | null;
	enabled?: boolean;
}

export interface MetamodelAttribute {
	id: string;
	typeCode: string;
	attrKey: string;
	attrName: string;
	valueType: MetamodelValueType | string;
	required: boolean;
	enumOptionsJson?: string | null;
	defaultValue?: string | null;
	description?: string | null;
	sortOrder: number;
	enabled: boolean;
	createdBy?: string | null;
	createdDate?: string | null;
	lastModifiedBy?: string | null;
	lastModifiedDate?: string | null;
}

export interface MetamodelAttributePayload {
	typeCode: string;
	attrKey: string;
	attrName: string;
	valueType: MetamodelValueType | string;
	required?: boolean;
	enumOptionsJson?: string | null;
	defaultValue?: string | null;
	description?: string | null;
	sortOrder?: number;
	enabled?: boolean;
}

export interface MetamodelRelation {
	id: string;
	code: string;
	name: string;
	sourceTypeCode: string;
	targetTypeCode: string;
	cardinality: MetamodelCardinality | string;
	directional: boolean;
	description?: string | null;
	enabled: boolean;
	createdBy?: string | null;
	createdDate?: string | null;
	lastModifiedBy?: string | null;
	lastModifiedDate?: string | null;
}

export interface MetamodelRelationPayload {
	code?: string;
	name: string;
	sourceTypeCode: string;
	targetTypeCode: string;
	cardinality?: MetamodelCardinality | string;
	directional?: boolean;
	description?: string | null;
	enabled?: boolean;
}

export interface AssetCustomAttrValueItem {
	id: string;
	assetId: string;
	typeCode: string;
	attrKey: string;
	valueJson?: string | null;
	updatedBy?: string | null;
	updatedAt?: string | null;
}

export interface AssetCustomAttributesView {
	assetId: string;
	typeCode: string;
	definitions: MetamodelAttribute[];
	values: Record<string, unknown>;
	items: AssetCustomAttrValueItem[];
}

export interface AssetCustomRelationView {
	id: string;
	relationCode: string;
	relationName: string;
	sourceAssetId: string;
	targetAssetId: string;
	sourceTypeCode?: string | null;
	targetTypeCode?: string | null;
	cardinality: string;
	directional: boolean;
	directionRelativeToAsset: "OUTGOING" | "INCOMING" | "BIDIRECTIONAL" | string;
	propertiesJson?: string | null;
	createdBy?: string | null;
	createdAt?: string | null;
}

export interface AssetCustomRelationCreatePayload {
	relationCode: string;
	sourceAssetId?: string;
	targetAssetId?: string;
	sourceTypeCode?: string;
	targetTypeCode?: string;
	propertiesJson?: string | null;
}

export interface MetamodelImpactNode {
	assetId: string;
	typeCode?: string | null;
	hop: number;
	relationDirection: string;
}

export interface MetamodelImpactEdge {
	instanceId?: string | null;
	relationCode: string;
	relationName: string;
	sourceAssetId: string;
	targetAssetId: string;
	sourceTypeCode?: string | null;
	targetTypeCode?: string | null;
	directional: boolean;
	propertiesJson?: string | null;
	hop: number;
}

export interface MetamodelImpactResult {
	rootAssetId: string;
	maxDepth: number;
	direction: string;
	nodes: MetamodelImpactNode[];
	edges: MetamodelImpactEdge[];
}

export const listMetamodelTypes = (params?: { category?: string; enabledOnly?: boolean }) =>
	apiClient.get<MetamodelType[]>({
		url: "/catalog/metamodel/types",
		params,
	});

export const createMetamodelType = (data: MetamodelTypePayload) =>
	apiClient.post<MetamodelType>({
		url: "/catalog/metamodel/types",
		data,
	});

export const updateMetamodelType = (id: string, data: MetamodelTypePayload) =>
	apiClient.put<MetamodelType>({
		url: `/catalog/metamodel/types/${encodeURIComponent(id)}`,
		data,
	});

export const deleteMetamodelType = (id: string) =>
	apiClient.delete<boolean>({
		url: `/catalog/metamodel/types/${encodeURIComponent(id)}`,
	});

export const listMetamodelAttributes = (params?: { typeCode?: string; enabledOnly?: boolean }) =>
	apiClient.get<MetamodelAttribute[]>({
		url: "/catalog/metamodel/attributes",
		params,
	});

export const createMetamodelAttribute = (data: MetamodelAttributePayload) =>
	apiClient.post<MetamodelAttribute>({
		url: "/catalog/metamodel/attributes",
		data,
	});

export const updateMetamodelAttribute = (id: string, data: MetamodelAttributePayload) =>
	apiClient.put<MetamodelAttribute>({
		url: `/catalog/metamodel/attributes/${encodeURIComponent(id)}`,
		data,
	});

export const deleteMetamodelAttribute = (id: string) =>
	apiClient.delete<boolean>({
		url: `/catalog/metamodel/attributes/${encodeURIComponent(id)}`,
	});

export const listMetamodelRelations = (params?: { typeCode?: string; enabledOnly?: boolean }) =>
	apiClient.get<MetamodelRelation[]>({
		url: "/catalog/metamodel/relations",
		params,
	});

export const createMetamodelRelation = (data: MetamodelRelationPayload) =>
	apiClient.post<MetamodelRelation>({
		url: "/catalog/metamodel/relations",
		data,
	});

export const updateMetamodelRelation = (id: string, data: MetamodelRelationPayload) =>
	apiClient.put<MetamodelRelation>({
		url: `/catalog/metamodel/relations/${encodeURIComponent(id)}`,
		data,
	});

export const deleteMetamodelRelation = (id: string) =>
	apiClient.delete<boolean>({
		url: `/catalog/metamodel/relations/${encodeURIComponent(id)}`,
	});

export const getAssetCustomAttributes = (assetId: string, typeCode?: string) =>
	apiClient.get<AssetCustomAttributesView>({
		url: `/catalog/assets-v2/${encodeURIComponent(assetId)}/custom-attributes`,
		params: typeCode ? { typeCode } : undefined,
	});

export const saveAssetCustomAttributes = (
	assetId: string,
	data: { typeCode?: string; values: Record<string, unknown> },
) =>
	apiClient.put<AssetCustomAttributesView>({
		url: `/catalog/assets-v2/${encodeURIComponent(assetId)}/custom-attributes`,
		data,
	});

export const listAssetCustomRelations = (assetId: string) =>
	apiClient.get<AssetCustomRelationView[]>({
		url: `/catalog/assets-v2/${encodeURIComponent(assetId)}/custom-relations`,
	});

export const getAssetCustomRelationImpact = (
	assetId: string,
	params?: { depth?: number; direction?: string },
) =>
	apiClient.get<MetamodelImpactResult>({
		url: `/catalog/assets-v2/${encodeURIComponent(assetId)}/custom-relations/impact`,
		params,
	});

export const createAssetCustomRelation = (assetId: string, data: AssetCustomRelationCreatePayload) =>
	apiClient.post<AssetCustomRelationView>({
		url: `/catalog/assets-v2/${encodeURIComponent(assetId)}/custom-relations`,
		data,
	});

export const deleteAssetCustomRelation = (assetId: string, instanceId: string) =>
	apiClient.delete<boolean>({
		url: `/catalog/assets-v2/${encodeURIComponent(assetId)}/custom-relations/${encodeURIComponent(instanceId)}`,
	});
