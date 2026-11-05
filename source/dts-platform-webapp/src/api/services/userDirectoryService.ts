import apiClient from "../apiClient";

export interface UserDirectoryEntry {
	disabled?: boolean;
	id: string;
	username: string;
	displayName?: string;
	fullName?: string;
	deptCode?: string;
	deptName?: string;
}

const unwrap = (payload: any): any[] => {
	if (Array.isArray(payload)) return payload;
	if (payload && Array.isArray(payload.data)) return payload.data;
	return [];
};

export async function searchUsers(
	keyword?: string,
	options: { strict?: boolean; availableOnly?: boolean } = {},
): Promise<UserDirectoryEntry[]> {
	try {
		const params: Record<string, string | boolean> = { availableOnly: options.availableOnly ?? true };
		if (keyword && keyword.trim()) {
			params.keyword = keyword.trim();
		}
		const payload = await apiClient.get<any>({ url: "/directory/users", params });
		const list = unwrap(payload);
		return list
			.map((item: any) => {
				const id = String(item?.id ?? item?.userId ?? item?.username ?? "").trim();
				const username = String(item?.username ?? "").trim();
				if (!id || !username) {
					return null;
				}
				const rawFullName = String(item?.fullName ?? item?.name ?? "").trim();
				const fallbackDisplay = rawFullName || username;
				const displayName = String((item?.displayName ?? fallbackDisplay) || username).trim();
				const deptCodeRaw = item?.deptCode ?? item?.department ?? item?.dept_code;
				const deptCode = typeof deptCodeRaw === "string" ? deptCodeRaw.trim() : "";
				const deptNameRaw = item?.deptName ?? item?.departmentName ?? item?.dept_name ?? item?.org_name;
				const deptName = typeof deptNameRaw === "string" ? deptNameRaw.trim() : "";
				return {
					id,
					username,
					displayName,
					fullName: rawFullName || undefined,
					deptCode: deptCode || undefined,
					deptName: deptName || undefined,
				} as UserDirectoryEntry;
			})
			.filter((it: UserDirectoryEntry | null): it is UserDirectoryEntry => Boolean(it));
	} catch (error) {
		if (options.strict) throw error;
		console.warn("[userDirectoryService] searchUsers failed:", (error as any)?.message || error);
		return [];
	}
}

/** Load a saved owner independently of the first page of search candidates. */
export async function resolveDirectoryUser(principalKey: string): Promise<UserDirectoryEntry | undefined> {
	try {
		const payload = await apiClient.get<any>({ url: "/directory/users/resolve", params: { principalKey } });
		const item = payload?.data || payload;
		return item?.username ? { ...item, id: String(item.id || item.username) } : undefined;
	} catch (error) {
		if ((error as { response?: { status?: number } })?.response?.status === 404) return undefined;
		throw error;
	}
}

export default {
	searchUsers,
};
