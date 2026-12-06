export type RunIssueAction = {
	id?: string;
	actionType?: string;
	actor?: string;
	notes?: string;
	createdDate?: string;
};

export type RunIssueSummary = {
	runId?: string;
	ruleId?: string;
	ruleName?: string;
	bindingId?: string;
	datasetId?: string;
	datasetName?: string;
	status?: string;
	triggerType?: string;
	errorCategory?: string;
	rowsTotal?: number | null;
	failingRowCount?: number | null;
	passRate?: number | null;
	alertStatus?: string;
	alertOwnerLogin?: string;
	statisticsStatus?: string;
	executionOutcome?: string;
	startedAt?: string;
	finishedAt?: string;
	message?: string;
};

export type RunIssue = {
	id: string;
	sourceType?: string;
	sourceId?: string;
	datasetId?: string;
	title?: string;
	summary?: string;
	status?: string;
	severity?: string;
	priority?: string;
	dataLevel?: string;
	owner?: string;
	assignedTo?: string;
	createdBy?: string;
	createdDate?: string;
	dueAt?: string;
	resolution?: string;
	tags?: string[];
	overdue?: boolean;
	ownerDept?: string;
	datasetOwner?: string;
	canClaim?: boolean;
	actions?: RunIssueAction[];
	runSummary?: RunIssueSummary;
};

export type CurrentUserIdentity = {
	username?: string;
	preferred_username?: string;
	preferredUsername?: string;
	email?: string;
	name?: string;
};

export const collectUserIdentifiers = (user?: CurrentUserIdentity | Record<string, unknown>): string[] => {
	if (!user || typeof user !== "object") return [];
	const bag = user as Record<string, unknown>;
	const candidates = [bag.username, bag.preferred_username, bag.preferredUsername, bag.email, bag.name];
	const seen = new Set<string>();
	const identifiers: string[] = [];
	for (const candidate of candidates) {
		if (typeof candidate !== "string") continue;
		const trimmed = candidate.trim();
		if (!trimmed) continue;
		const key = trimmed.toLowerCase();
		if (seen.has(key)) continue;
		seen.add(key);
		identifiers.push(trimmed);
	}
	return identifiers;
};

export const isIssueAssigneeOrOwner = (
	issue?: Pick<RunIssue, "assignedTo" | "owner" | "createdBy">,
	user?: CurrentUserIdentity | Record<string, unknown>,
): boolean => {
	if (!issue) return false;
	const userIdentifiers = new Set(collectUserIdentifiers(user).map((item) => item.toLowerCase()));
	if (userIdentifiers.size === 0) return false;
	const targets = [issue.assignedTo, issue.owner, issue.createdBy]
		.map((item) => String(item || "").trim().toLowerCase())
		.filter(Boolean);
	return targets.some((target) => userIdentifiers.has(target));
};

export const isIssueDatasetOwner = (
	issue?: Pick<RunIssue, "assignedTo" | "datasetOwner">,
	user?: CurrentUserIdentity | Record<string, unknown>,
): boolean => {
	if (!issue || String(issue.assignedTo || "").trim()) return false;
	const datasetOwner = String(issue.datasetOwner || "").trim().toLowerCase();
	if (!datasetOwner) return false;
	return collectUserIdentifiers(user).some((item) => item.toLowerCase() === datasetOwner);
};

export const resolveClaimAssignee = (
	issue: Pick<RunIssue, "assignedTo">,
	user: CurrentUserIdentity | Record<string, unknown> | undefined,
	canManage: boolean,
): string | undefined => {
	const identifiers = collectUserIdentifiers(user);
	const primary = identifiers[0];
	const currentAssignee = String(issue.assignedTo || "").trim();
	if (canManage) {
		return primary || currentAssignee || undefined;
	}
	if (!currentAssignee) {
		return primary;
	}
	return currentAssignee;
};

export const findRunIssue = (issues: RunIssue[], runId: string) =>
	issues.find(
		(issue) => String(issue.sourceType || "").toUpperCase() === "QUALITY_RUN" && String(issue.sourceId || "") === runId,
	);

export const runNeedsDisposition = (status?: string) =>
	["FAILED", "ERROR", "ABORTED", "CANCELLED", "TIMED_OUT"].includes(String(status || "").toUpperCase());

export const buildIssueUpdatePayload = (issue: RunIssue, patch: Partial<RunIssue>) => {
	const next = { ...issue, ...patch };
	return {
		datasetId: next.datasetId,
		title: next.title,
		summary: next.summary,
		status: next.status,
		severity: next.severity,
		priority: next.priority,
		dataLevel: next.dataLevel,
		owner: next.owner,
		assignedTo: next.assignedTo,
		dueAt: next.dueAt,
		resolution: next.resolution,
		tags: next.tags,
	};
};
