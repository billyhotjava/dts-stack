import assert from "node:assert/strict";
import test from "node:test";
import {
	buildHelpTopicHref,
	HELP_SECTIONS,
	HELP_TOPICS,
	resolveHelpTopic,
	searchHelpTopics,
} from "./helpTopics.ts";

test("covers all DTS core product areas and v2.2.5 GAP capabilities from onboarding through administration", () => {
	assert.deepEqual(
		HELP_TOPICS.map((topic) => topic.id),
		[
			"overview",
			"workbench",
			"data-integration",
			"data-filling",
			"data-modeling",
			"construction-planning",
			"model-center",
			"model-definition",
			"model-implementation",
			"model-verification",
			"model-delivery",
			"sql-modeling",
			"visual-pipeline-sandbox",
			"metric-workbench",
			"governance",
			"metadata-unstructured",
			"assets",
			"data-security-backup",
			"quality-security-lineage",
			"metrics-bi",
			"services-products",
			"operations",
			"administration",
		],
	);
	assert.ok(HELP_SECTIONS.length >= 8);
});

test("resolves the most specific route topic across legacy and newly added workspaces and falls back to overview", () => {
	assert.equal(resolveHelpTopic("/data-modeling/home/workspace").id, "data-modeling");
	assert.equal(resolveHelpTopic("/data-architecture").id, "construction-planning");
	assert.equal(resolveHelpTopic("/data-modeling/planning").id, "construction-planning");
	assert.equal(resolveHelpTopic("/data-modeling/dimensions/workbench").id, "model-center");
	assert.equal(resolveHelpTopic("/data-modeling/metrics/atomic").id, "metric-workbench");
	assert.equal(resolveHelpTopic("/governance/standards/elements").id, "governance");
	assert.equal(resolveHelpTopic("/data-modeling/standards/documents").id, "governance");
	assert.equal(resolveHelpTopic("/foundation/data-sources/api").id, "data-integration");
	assert.equal(resolveHelpTopic("/foundation/data-sources/filling").id, "data-filling");
	assert.equal(resolveHelpTopic("/explore/etl/scripts").id, "visual-pipeline-sandbox");
	assert.equal(resolveHelpTopic("/catalog/metadata-management").id, "metadata-unstructured");
	assert.equal(resolveHelpTopic("/catalog/unstructured-assets").id, "metadata-unstructured");
	assert.equal(resolveHelpTopic("/catalog/search").id, "assets");
	assert.equal(resolveHelpTopic("/security/data-security").id, "data-security-backup");
	assert.equal(resolveHelpTopic("/ops/backup-recovery").id, "data-security-backup");
	assert.equal(resolveHelpTopic("/catalog/lineage").id, "quality-security-lineage");
	assert.equal(resolveHelpTopic("/governance/rules/catalog").id, "quality-security-lineage");
	assert.equal(resolveHelpTopic("/bi/screens").id, "metrics-bi");
	assert.equal(resolveHelpTopic("/ops/alerts").id, "operations");
	assert.equal(resolveHelpTopic("/unknown-page").id, "overview");
});

test("resolves model-workbench help by valid wizard step only", () => {
	assert.equal(resolveHelpTopic("/data-modeling/dimensions/workbench", undefined, "definition").id, "model-definition");
	assert.equal(
		resolveHelpTopic("/data-modeling/dimensions/workbench", undefined, "implementation").id,
		"model-implementation",
	);
	assert.equal(
		resolveHelpTopic("/data-modeling/dimensions/workbench", undefined, "verification").id,
		"model-verification",
	);
	assert.equal(resolveHelpTopic("/data-modeling/dimensions/workbench/", undefined, "delivery").id, "model-delivery");
	for (const invalidStep of ["1", "2", "3", "4", "unknown"]) {
		assert.equal(resolveHelpTopic("/data-modeling/dimensions/workbench", undefined, invalidStep).id, "model-center");
	}
	assert.equal(
		resolveHelpTopic("/data-modeling/dimensions/workbench", undefined, 1 as unknown as string).id,
		"model-center",
	);
	assert.equal(resolveHelpTopic("/data-modeling/dimensions/workbench", undefined, "unknown").id, "model-center");
	assert.equal(resolveHelpTopic("/data-modeling/dimensions/other", undefined, "implementation").id, "model-center");
});

test("honors a requested full-help topic and builds a stable deep link", () => {
	assert.equal(resolveHelpTopic("/settings/help", "operations").id, "operations");
	assert.equal(
		resolveHelpTopic("/data-modeling/dimensions/workbench", "model-delivery", "definition").id,
		"model-delivery",
	);
	assert.equal(resolveHelpTopic("/settings/help", "not-found").id, "overview");
	assert.equal(buildHelpTopicHref("data-modeling"), "/settings/help?topic=data-modeling");
});

test("maintains topic registry integrity, unique route prefixes, valid quick links, and referential consistency", () => {
	const topicIds = new Set(HELP_TOPICS.map((topic) => topic.id));
	assert.ok(HELP_TOPICS.length <= 30);
	assert.equal(topicIds.size, HELP_TOPICS.length);

	const seenPrefixes = new Map<string, string>();
	for (const topic of HELP_TOPICS) {
		assert.ok(topic.steps.length > 0, `${topic.id} must define operational steps`);
		assert.ok(topic.keywords.length > 0, `${topic.id} must define search keywords`);
		for (const prefix of topic.routePrefixes) {
			assert.ok(prefix.startsWith("/"), `${topic.id} route prefix must start with /: ${prefix}`);
			assert.ok(
				!seenPrefixes.has(prefix),
				`Duplicate routePrefix ${prefix} on ${topic.id} and ${seenPrefixes.get(prefix)}`,
			);
			seenPrefixes.set(prefix, topic.id);
		}
		for (const link of topic.quickLinks ?? []) {
			assert.ok(link.label.trim().length > 0, `${topic.id} quickLink requires non-empty label`);
			assert.ok(link.to.startsWith("/"), `${topic.id} quickLink must start with /: ${link.to}`);
		}
		for (const relatedTopicId of topic.relatedTopicIds) {
			assert.ok(topicIds.has(relatedTopicId), `${topic.id} references missing topic ${relatedTopicId}`);
		}
	}
});

test("supports keyword search and category filtering across all newly closed GAP operational guides", () => {
	const expectedKeywordTopicPairs: Array<[string, string]> = [
		["多层级", "construction-planning"],
		["数据集市", "construction-planning"],
		["替换审批", "governance"],
		["Excel导入", "governance"],
		["JSONB", "data-integration"],
		["Kafka", "data-integration"],
		["SSL", "data-integration"],
		["Upsert", "data-integration"],
		["信创库", "data-integration"],
		["数据填报", "data-filling"],
		["脚本沙箱", "visual-pipeline-sandbox"],
		["多目标编排", "visual-pipeline-sandbox"],
		["元模型", "metadata-unstructured"],
		["非结构化", "metadata-unstructured"],
		["永久销毁", "assets"],
		["隔离Schema", "data-security-backup"],
		["批量脱敏", "data-security-backup"],
		["规则清洗", "quality-security-lineage"],
		["自动恢复", "quality-security-lineage"],
		["扩展属性", "metric-workbench"],
		["离线地图", "metrics-bi"],
		["多页大屏", "metrics-bi"],
		["Word", "metrics-bi"],
		["全链路审计", "operations"],
		["防爆破", "administration"],
	];

	for (const [keyword, expectedTopicId] of expectedKeywordTopicPairs) {
		const matchedIds = searchHelpTopics(HELP_TOPICS, keyword).map((topic) => topic.id);
		assert.ok(
			matchedIds.includes(expectedTopicId),
			`Expected keyword "${keyword}" to match topic "${expectedTopicId}", got [${matchedIds.join(", ")}]`,
		);
	}

	const governanceOnly = searchHelpTopics(HELP_TOPICS, "", "治理控制");
	assert.deepEqual(
		governanceOnly.map((topic) => topic.id),
		["data-security-backup", "quality-security-lineage"],
	);
});

test("keeps time-field guidance in the definition topic and exposes model implementation from the center", () => {
	const serializedTopics = HELP_TOPICS.map((topic) => ({ id: topic.id, content: JSON.stringify(topic) }));
	const definition = getTopic("model-definition");
	assert.equal(serializedTopics.filter((topic) => topic.content.includes("不转换字段类型或已有数据")).length, 1);
	assert.ok(definition.steps.some((step) => step.includes("具有业务时间含义的字段")));
	assert.ok(definition.steps.some((step) => step.includes("普通明细模型可以不选择时间字段")));
	assert.ok(getTopic("model-center").relatedTopicIds.includes("model-implementation"));
	assert.ok(getTopic("model-implementation").steps.some((step) => step.includes("结构化白名单")));
	assert.ok(getTopic("model-implementation").steps.some((step) => step.includes("服务端安全转义")));
});

function getTopic(topicId: string) {
	const topic = HELP_TOPICS.find((candidate) => candidate.id === topicId);
	assert.ok(topic, `expected topic ${topicId}`);
	return topic;
}
