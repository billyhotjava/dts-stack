import type { ModelSpecImportPreviewItem } from "@/api/modelSpecImportApi";
import type { ModelingImportDomainBinding } from "@/api/services/modelingImportContextService";
import { isReviewableAction } from "./ReverseImportChangeSummary";

export type PreviewDomain = Pick<ModelingImportDomainBinding, "domainId" | "name" | "code">;
export type PreviewScopeFilter = { domain: string; layer: string; changedOnly: boolean };
export const EMPTY_PREVIEW_SCOPE: PreviewScopeFilter = { domain: "", layer: "", changedOnly: false };
const NO_PROJECTION = "__NO_PROJECTION__";
const UNSET = "__UNSET__";

/** Scope comes from the frozen server projection, including conflict reconciliation and item overrides. */
export function previewItemScope(item: ModelSpecImportPreviewItem) {
	const spec = item.proposedModelSpec;
	if (!spec) return { domain: NO_PROJECTION, layer: NO_PROJECTION };
	const text = (value: unknown) => (typeof value === "string" && value.trim() ? value.trim() : UNSET);
	return { domain: text(spec.domainId), layer: text(spec.layer) };
}

export function previewScopeLabels(item: ModelSpecImportPreviewItem, domains: readonly PreviewDomain[]) {
	const scope = previewItemScope(item);
	const domain = domains.find((value) => value.domainId === scope.domain);
	return {
		domain:
			scope.domain === NO_PROJECTION
				? "未生成模型定义"
				: scope.domain === UNSET
					? "未绑定数据域"
					: domain?.name || domain?.code || scope.domain,
		layer: scope.layer === NO_PROJECTION ? "未生成模型定义" : scope.layer === UNSET ? "未设置分层" : scope.layer,
	};
}

export function previewScopeOptions(items: ModelSpecImportPreviewItem[], domains: readonly PreviewDomain[]) {
	const domain = new Map<string, string>(),
		layer = new Map<string, string>();
	for (const item of items) {
		const scope = previewItemScope(item),
			labels = previewScopeLabels(item, domains);
		domain.set(scope.domain, labels.domain);
		layer.set(scope.layer, labels.layer);
	}
	const options = (values: Map<string, string>) =>
		Array.from(values, ([value, label]) => ({ value, label })).sort((a, b) => a.label.localeCompare(b.label));
	return { domains: options(domain), layers: options(layer) };
}

export function filterPreviewScope(items: ModelSpecImportPreviewItem[], filter: PreviewScopeFilter) {
	return items.filter((item) => {
		const scope = previewItemScope(item);
		return (
			(!filter.domain || scope.domain === filter.domain) &&
			(!filter.layer || scope.layer === filter.layer) &&
			(!filter.changedOnly || isReviewableAction(item.action))
		);
	});
}
