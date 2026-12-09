export type ObjectFieldType = "STRING" | "BOOLEAN" | "DATE" | "INTEGER" | "DECIMAL";
export type ObjectFieldReference = "ORGANIZATION" | "PERSON";
export type DefinitionComparison = "LT" | "LE" | "EQ" | "GE" | "GT";
export type DefinitionConditionOperator = "EQ" | "IN" | "NOT_EMPTY";

export type ObjectDefinitionRule =
	| {
			type: "REQUIRED_WHEN" | "UNIQUE_WHEN";
			field: string;
			when: { field: string; op: DefinitionConditionOperator; values: (string | number | boolean)[] };
			message: string;
	  }
	| {
			type: "COMPARE";
			left: string;
			op: DefinitionComparison;
			right: string;
			message: string;
	  };

export interface ObjectDefinitionField {
	code: string;
	label: string;
	dataType: ObjectFieldType;
	maxLength: number | null;
	required: boolean;
	reference: ObjectFieldReference | null;
	allowedValues?: string[];
	description?: string | null;
	precision?: number | null;
	scale?: number | null;
	minValue?: string | null;
	maxValue?: string | null;
	pattern?: string | null;
}

export interface ObjectCodeRule {
	prefix: string;
	serialWidth: number;
}

export interface ObjectDefinition {
	name: string;
	description?: string | null;
	businessKey: string;
	ownerDepartmentField?: string | null;
	classificationField?: string | null;
	minimumClassification?: string | null;
	codeRule?: ObjectCodeRule | null;
	fields: ObjectDefinitionField[];
	rules?: ObjectDefinitionRule[];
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
	domainCode: string | null;
	currentVersion: number | null;
	versions: DefinitionVersion[];
	actorId: string;
	permissions: { edit: boolean; review: boolean; publish: boolean };
}
