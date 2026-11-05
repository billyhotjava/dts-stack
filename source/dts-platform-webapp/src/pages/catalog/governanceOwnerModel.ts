export type OwnerDirectoryUser = {
	disabled?: boolean;
	id?: string;
	username: string;
	displayName?: string;
	deptCode?: string;
	deptName?: string;
};
export type OwnerDirectoryDept = { code: string; id?: number; nameZh?: string; aliases?: string[] };
export type SelectOption = { value: string; label: string; disabled?: boolean };

export const isServiceOwner = (value?: string | null): boolean =>
	Boolean(value?.trim().toLowerCase().startsWith("service:"));
const person = (users: OwnerDirectoryUser[], key?: string | null) =>
	users.find((user) => user.username === key?.trim() || (user.id && user.id === key?.trim()));

/** A legacy name fabricated as a code is readable, but new values use the organization ID. */
export function canonicalDeptCode(dept: OwnerDirectoryDept): string {
	return dept.id != null &&
		(!dept.code?.trim() || (dept.code.trim() === dept.nameZh?.trim() && /[^\x21-\x7e]/.test(dept.code)))
		? String(dept.id)
		: dept.code.trim();
}

/** Resolve all aliases together: ambiguous names/codes must never grant a department match. */
export function normalizeOwnerDept(depts: OwnerDirectoryDept[], value?: string | null): string | undefined {
	const key = value?.trim();
	if (!key) return undefined;
	if (!depts.length) return key;
	const matches = depts.filter((dept) =>
		[dept.code, dept.id == null ? "" : String(dept.id), dept.nameZh, ...(dept.aliases || [])].some(
			(alias) => alias?.trim() === key,
		),
	);
	const identities = new Set(matches.map((dept) => (dept.id == null ? canonicalDeptCode(dept) : String(dept.id))));
	return identities.size === 1 ? canonicalDeptCode(matches[0]) : undefined;
}

export function deptSelectOptions(
	depts: OwnerDirectoryDept[],
	current?: string | null,
	users: OwnerDirectoryUser[] = [],
): SelectOption[] {
	const known = new Map<string, OwnerDirectoryDept>();
	for (const dept of depts) {
		const code = canonicalDeptCode(dept);
		if (code) known.set(dept.id == null ? code : String(dept.id), { ...dept, code });
	}
	// Directory-user names are a legacy display fallback only when no organization tree is available.
	if (!depts.length)
		for (const user of users) {
			const code = user.deptCode?.trim();
			if (code && user.deptName?.trim() && !known.has(code)) known.set(code, { code, nameZh: user.deptName.trim() });
		}
	const rows = [...known.values()];
	const options: SelectOption[] = rows.map((dept) => ({
		value: dept.code,
		label: dept.nameZh ? `${dept.nameZh}（${dept.code}）` : dept.code,
		...(!depts.length ? { disabled: true } : {}),
	}));
	const key = current?.trim();
	if (key && !normalizeOwnerDept(depts, key) && !options.some((option) => option.value === key))
		options.unshift({ value: key, label: `${key}（部门待确认）`, disabled: true });
	return options;
}

export function ownerSelectOptions(
	users: OwnerDirectoryUser[],
	deptCode?: string | null,
	current?: string | null,
	depts: OwnerDirectoryDept[] = [],
): SelectOption[] {
	const dept = normalizeOwnerDept(depts, deptCode);
	const options: SelectOption[] = users
		.filter(
			(user) =>
				!user.disabled &&
				!isServiceOwner(user.username) &&
				(!deptCode?.trim() || (dept && normalizeOwnerDept(depts, user.deptCode) === dept)),
		)
		.map((user) => ({
			value: user.username,
			label:
				user.displayName && user.displayName !== user.username
					? `${user.displayName}（${user.username}）`
					: user.username,
		}));
	const saved = current?.trim();
	const resolved = person(users, saved);
	if (saved && !isServiceOwner(saved) && !options.some((option) => option.value === (resolved?.username || saved)))
		options.unshift({
			value: resolved?.username || saved,
			label: `${resolved?.displayName || saved}（归属待确认）`,
			disabled: true,
		});
	return options;
}

/** Defaults are one assignment; viewing an asset never persists or transfers ownership. */
export function defaultOwnerFields(
	dataset: { owner?: string | null; ownerDept?: string | null },
	user: { username?: string | null; deptCode?: string | null },
	users: OwnerDirectoryUser[] = [],
	depts: OwnerDirectoryDept[] = [],
): { businessOwner?: string; ownerDept?: string } {
	const savedOwner = dataset.owner?.trim();
	const savedDept = dataset.ownerDept?.trim();
	const ownerDept = normalizeOwnerDept(depts, savedDept) || savedDept || undefined;
	if (isServiceOwner(savedOwner)) return { businessOwner: undefined, ownerDept };
	if (savedOwner) {
		const owner = person(users, savedOwner);
		return {
			businessOwner: owner?.username || savedOwner,
			ownerDept: ownerDept || deptForOwner(users, savedOwner, depts),
		};
	}
	const signedIn = person(users, user.username);
	const viewerDept = normalizeOwnerDept(depts, signedIn?.deptCode || user.deptCode);
	return {
		businessOwner:
			signedIn && !signedIn.disabled && (!ownerDept || ownerDept === viewerDept) ? signedIn.username : undefined,
		ownerDept: ownerDept || viewerDept,
	};
}

export function deptForOwner(
	users: OwnerDirectoryUser[],
	username?: string | null,
	depts: OwnerDirectoryDept[] = [],
): string | undefined {
	return normalizeOwnerDept(depts, person(users, username)?.deptCode);
}

export function ownerLeavesDept(
	users: OwnerDirectoryUser[],
	username?: string | null,
	deptCode?: string | null,
	depts: OwnerDirectoryDept[] = [],
): boolean {
	const dept = normalizeOwnerDept(depts, deptCode);
	return Boolean(username && deptCode && (!dept || deptForOwner(users, username, depts) !== dept));
}
