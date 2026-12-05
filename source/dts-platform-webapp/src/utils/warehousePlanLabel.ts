export type WarehousePlanLabelInput = {
	id?: string | null;
	code?: string | null;
	name?: string | null;
	ownerDepartmentId?: string | null;
	ownerDept?: string | null;
};

export function formatDepartmentLabel(
	departmentCode: string | null | undefined,
	departmentNames: ReadonlyMap<string, string> | null | undefined,
): string {
	const code = departmentCode?.trim();
	if (!code) return "";
	return departmentNames?.get(code)?.trim() || `部门 ${code}`;
}

export function formatWarehousePlanLabel(
	plan: WarehousePlanLabelInput,
	departmentNames: ReadonlyMap<string, string> | null | undefined,
): string {
	const name = plan.name?.trim() || plan.id?.trim() || "";
	const department = formatDepartmentLabel(plan.ownerDepartmentId ?? plan.ownerDept, departmentNames);
	if (!department) return name;
	return name ? `${department} · ${name}` : department;
}

export function formatWarehousePlanOptionLabels<T extends WarehousePlanLabelInput>(
	plans: readonly T[],
	departmentNames: ReadonlyMap<string, string> | null | undefined,
	formatSuffix?: (plan: T) => string,
): Map<string, string> {
	const entries = plans.map((plan, index) => {
		const key = plan.id?.trim() || String(index);
		const base = formatWarehousePlanLabel(plan, departmentNames);
		const suffix = formatSuffix?.(plan)?.trim() || "";
		const label = suffix ? `${base} · ${suffix}` : base;
		return { key, plan, base, suffix, label };
	});
	const counts = new Map<string, number>();
	for (const item of entries) {
		counts.set(item.label, (counts.get(item.label) || 0) + 1);
	}
	const labels = new Map<string, string>();
	for (const item of entries) {
		if ((counts.get(item.label) || 0) <= 1) {
			labels.set(item.key, item.label);
			continue;
		}
		const disambiguator = item.plan.code?.trim() || item.plan.id?.trim().slice(0, 8) || "";
		if (!disambiguator) {
			labels.set(item.key, item.label);
			continue;
		}
		const uniqueBase = item.base ? `${disambiguator} · ${item.base}` : disambiguator;
		labels.set(item.key, item.suffix ? `${uniqueBase} · ${item.suffix}` : uniqueBase);
	}
	return labels;
}
