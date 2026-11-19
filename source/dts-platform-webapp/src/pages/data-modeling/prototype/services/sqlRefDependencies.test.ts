// @vitest-environment jsdom
import { describe, expect, it } from "vitest";
import type { ModelSpecView } from "@/features/modeling/contracts/modelSpecV2Contract";
import { emptyModelDraft, type ModelSpecDraft, type ModelWorkbenchContext } from "./modelWorkbenchService";
import { extractExternalSqlRefNames, modelProxyRefName, syncSqlRefDependencies } from "./sqlRefDependencies";

const context: ModelWorkbenchContext = {
	planId: "10000000-0000-0000-0000-000000000001",
	domains: [],
	models: [],
	dimensions: [],
	standards: [],
	dataMarts: [],
	subjectDomains: [],
	sources: [],
	warehouseLayers: [],
	implementationCapabilities: {
		adapter: "postgres",
		inputModesByModelType: {
			SOURCE: ["GENERATED"],
			DIMENSION: ["GENERATED"],
			FACT: ["UPSTREAM_MODEL"],
			SUMMARY: ["UPSTREAM_MODEL"],
			APPLICATION: ["UPSTREAM_MODEL"],
		},
		loadStrategies: ["FULL"],
		materializationsByLoadStrategy: { FULL: ["table"] },
		settingKeys: [],
		partitionFieldsSupported: false,
		incrementalKeyRequired: false,
	},
};

const makeCandidate = (patch: Partial<ModelSpecView>): ModelSpecView =>
	({
		id: "20000000-0000-0000-0000-000000000001",
		planId: context.planId,
		name: "biz_dwd_patent_register",
		layer: "DWD",
		modelType: "FACT",
		revision: 3,
		checksum: "a".repeat(64),
		status: "DRAFT",
		contractVersion: 2,
		compatibilityMode: "CANONICAL",
		fields: [],
		sourceRefs: [],
		dependsOn: [],
		dimensionRefs: [],
		metricRefs: [],
		standardBindings: [],
		...patch,
	}) as unknown as ModelSpecView;

describe("sqlRefDependencies", () => {
	it("extracts external ref() calls while ignoring comments, stubs and internal project models", () => {
		const refs = extractExternalSqlRefNames([
			{
				path: "models/.dts_dependencies/dts_ref_200000000000.sql",
				content: "select * from {{ ref('should_ignore_stub') }}",
			},
			{
				path: "models/staging/int_patent_clean.sql",
				content: "select * from {{ ref('biz_dwd_patent_register') }}",
			},
			{
				path: "models/marts/biz_ads_patent_board.sql",
				content: `
					-- {{ ref('commented_out_single_line') }}
					/* {{ ref('commented_out_block') }} */
					{# {{ ref('commented_out_jinja') }} #}
					select *
					from {{ ref('int_patent_clean') }} a
					join {{ ref("dts_patent", "biz_dws_patent_monthly") }} b on a.id = b.id
				`,
			},
		]);
		expect(refs).toEqual(["biz_dwd_patent_register", "biz_dws_patent_monthly"]);
	});

	it("keeps an explicitly pinned dependency when SQL uses a Jinja assignment", () => {
		const draft = emptyModelDraft("application", context);
		const dependsOn = [{ modelSpecId: "orders", revision: 5 }];
		const result = syncSqlRefDependencies(
			{ ...draft, dependsOn },
			[{ path: "models/report.sql", content: "{% set orders = ref('ods_orders') %} select * from {{ orders }}" }],
			[],
		);
		expect(result.dependsOn).toEqual(dependsOn);
	});

	it("synchronizes dependsOn from SQL ref() names and preserves existing revision pins", () => {
		const dwd = makeCandidate({
			id: "20000000-0000-0000-0000-000000000001",
			name: "biz_dwd_patent_register",
			layer: "DWD",
			modelType: "FACT",
			revision: 4,
		});
		const dws = makeCandidate({
			id: "30000000-0000-0000-0000-000000000002",
			name: "专利汇总月报",
			layer: "DWS",
			modelType: "SUMMARY",
			revision: 2,
		});
		const draft = {
			...(emptyModelDraft("application", context) as ModelSpecDraft),
			planId: context.planId,
			base: makeCandidate({
				id: "40000000-0000-0000-0000-000000000003",
				name: "biz_ads_patent_board",
				layer: "ADS",
				modelType: "APPLICATION",
			}),
			dependsOn: [{ modelSpecId: dwd.id, revision: 2 }],
		};
		const synced = syncSqlRefDependencies(
			draft,
			[
				{
					path: "models/biz_ads_patent_board.sql",
					content: `select * from {{ ref('biz_dwd_patent_register') }} join {{ ref('${modelProxyRefName(dws.id)}') }} using (id)`,
				},
			],
			[dwd, dws],
		);
		expect(synced.dependsOn).toEqual([
			{ modelSpecId: dwd.id, revision: 2 },
			{ modelSpecId: dws.id, revision: 2 },
		]);
	});
});
