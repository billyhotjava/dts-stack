import { Pagination, Select } from 'antd';
import { useEffect, useState, useCallback, useMemo, useRef } from 'react';
import {
	analyticsApi,
	type CurrentUser,
	type ScreenAclEntry,
	type ScreenGrantCapabilities,
	type PlatformUser,
	type PlatformRole,
} from '../../../api/analyticsApi';
import { SortableHeader } from '../../../components/SortableHeader';
import { stringComparator, useTableSort } from '../../../hooks/useTableSort';
import { sanitizeDisplayText } from '../../../utils/displayText';
import {
	ALL_DEPTS_GRANT_TOKEN,
	buildDepartmentLabelMap,
	flattenPlatformOrgDepartments,
	isAllDeptsGrantToken,
	resolveSelectableDepartmentOptions,
	type OrgDepartmentOption,
} from './orgDepartmentOptions';

interface ScreenGrantManagerProps {
	screenId?: string | number;
	isOwner?: boolean;
	capabilities?: ScreenGrantCapabilities | null;
}

type GrantRowWithDept = ScreenAclEntry & {
	subjectDeptCode?: string;
	subjectDeptName?: string;
	granteeDeptCode?: string;
	granteeDeptName?: string;
	deptCode?: string;
	deptName?: string;
};

const GRANTEE_TYPE_LABELS: Record<string, string> = { USER: '用户', ROLE: '角色' };
const PERM_LABELS: Record<string, string> = { OWNER: '拥有者', MANAGE: '管理者', READ: '查看者' };
const INSTITUTE_ROLE_CODES = new Set([
	'ROLE_INST_LEADER',
	'INST_LEADER',
	'ROLE_INST_DATA_OWNER',
	'INST_DATA_OWNER',
	'ROLE_OP_ADMIN',
	'OP_ADMIN',
	'ROLE_ADMIN',
	'ADMIN',
	'SUPERUSER',
]);

function toBackendPermission(perm: 'MANAGE' | 'READ'): string {
	return perm === 'MANAGE' ? 'MANAGER' : 'VIEWER';
}

function normalizeGrantSearchValue(value: string | null | undefined): string {
	return (value || '').trim().toLowerCase();
}


function matchesGrantUserSearch(user: PlatformUser, searchQuery: string): boolean {
	const keyword = normalizeGrantSearchValue(searchQuery);
	if (!keyword) return true;
	return [user.username, user.displayName, user.deptName, user.deptCode]
		.map(normalizeGrantSearchValue)
		.some((value) => value.includes(keyword));
}

function mergePlatformUsers(existing: PlatformUser[], incoming: PlatformUser[]): PlatformUser[] {
	if (incoming.length === 0) return existing;
	const byKey = new Map<string, PlatformUser>();
	for (const user of existing) {
		const key = normalizeGrantSearchValue(user.username || user.id);
		if (key) byKey.set(key, user);
	}
	for (const user of incoming) {
		const key = normalizeGrantSearchValue(user.username || user.id);
		if (key) byKey.set(key, { ...byKey.get(key), ...user });
	}
	return Array.from(byKey.values());
}

function isCurrentGrantUser(user: PlatformUser, currentUser: CurrentUser | null): boolean {
	if (!currentUser) return false;
	const currentKeys = [
		currentUser.id == null ? null : String(currentUser.id),
		currentUser.platform_username,
		currentUser.email,
	].map(normalizeGrantSearchValue).filter(Boolean);
	if (currentKeys.length === 0) return false;
	const userKeys = [user.id, user.username].map(normalizeGrantSearchValue).filter(Boolean);
	return userKeys.some((key) => currentKeys.includes(key));
}

function isInstituteFullScopeGrant(row: ScreenAclEntry): boolean {
	if (row.subjectType === 'ROLE') {
		return INSTITUTE_ROLE_CODES.has(String(row.subjectId || '').trim().toUpperCase());
	}
	return false;
}

const PAGE_SIZE = 10;

export function ScreenGrantManager({ screenId, isOwner = false, capabilities }: ScreenGrantManagerProps) {
	// ── Existing grants ──
	const [loading, setLoading] = useState(false);
	const [error, setError] = useState<string | null>(null);
	const [forbidden, setForbidden] = useState(false);
	const [rows, setRows] = useState<ScreenAclEntry[]>([]);
	const [currentUser, setCurrentUser] = useState<CurrentUser | null>(null);
	const [localCapabilities, setLocalCapabilities] = useState<ScreenGrantCapabilities | null>(null);
	const [orgDepts, setOrgDepts] = useState<OrgDepartmentOption[]>([]);

	// ── Add grant form ──
	const [granteeType, setGranteeType] = useState<'USER' | 'ROLE'>('USER');
	const [addPerm, setAddPerm] = useState<'MANAGE' | 'READ'>('READ');
	const [dataScopeChoice, setDataScopeChoice] = useState<'SELF' | 'CUSTOM' | 'ALL'>('ALL');
	const [searchQuery, setSearchQuery] = useState('');
	const [selectedIds, setSelectedIds] = useState<Set<string>>(new Set());
	const [selectedExtraDepts, setSelectedExtraDepts] = useState<string[]>([]);
	const [grantSelfDeptChecked, setGrantSelfDeptChecked] = useState(true);
	const [adding, setAdding] = useState(false);

	// ── Inline row extra-dept editing ──
	const [editingRowId, setEditingRowId] = useState<string | number | null>(null);
	const [editingRowDepts, setEditingRowDepts] = useState<string[]>([]);
	const [savingRowId, setSavingRowId] = useState<string | number | null>(null);

	// ── Candidate data sources ──
	const [platformUsers, setPlatformUsers] = useState<PlatformUser[]>([]);
	const [usersLoading, setUsersLoading] = useState(false);
	const [roles, setRoles] = useState<PlatformRole[]>([]);
	const [rolesLoading, setRolesLoading] = useState(false);

	// ── Existing grant display directory ──
	const [grantUserDirectory, setGrantUserDirectory] = useState<PlatformUser[]>([]);
	const userSearchSeqRef = useRef(0);

	// ── Pagination ──
	const [currentPage, setCurrentPage] = useState(1);

	const effectiveCapabilities = capabilities ?? localCapabilities;
	const grantScopeMode = effectiveCapabilities?.grantScopeMode ?? (isOwner ? 'SCREEN_ONLY' : 'NONE');
	const canManageScreenAcl = effectiveCapabilities ? effectiveCapabilities.canManageScreenAcl : isOwner;
	const operatorDeptCode = String(effectiveCapabilities?.operatorDeptCode ?? '').trim();

	// ── Load existing grants ──
	const loadGrants = useCallback(async () => {
		if (!screenId) return;
		setLoading(true);
		setError(null);
		setForbidden(false);
		try {
			const acl = await analyticsApi.getScreenAcl(screenId);
			setRows(acl || []);
		} catch (e: unknown) {
			const status = (e as { status?: number }).status;
			if (status === 403) {
				setForbidden(true);
			} else {
				setError(e instanceof Error ? e.message : '加载权限失败');
			}
			setRows([]);
		} finally {
			setLoading(false);
		}
	}, [screenId]);

	useEffect(() => {
		if (!screenId) return;
		loadGrants();
	}, [screenId, loadGrants]);

	useEffect(() => {
		if (!screenId || capabilities !== undefined) return;
		let cancelled = false;
		if (typeof analyticsApi.getScreenGrantCapabilities === 'function') {
			analyticsApi
				.getScreenGrantCapabilities(screenId)
				.then((caps) => {
					if (!cancelled) setLocalCapabilities(caps);
				})
				.catch(() => {
					if (!cancelled) setLocalCapabilities(null);
				});
		}
		return () => {
			cancelled = true;
		};
	}, [screenId, capabilities]);

	useEffect(() => {
		analyticsApi.getCurrentUser().then(setCurrentUser).catch(() => setCurrentUser(null));
	}, []);

	useEffect(() => {
		let cancelled = false;
		if (typeof analyticsApi.listPlatformOrgs === 'function') {
			analyticsApi
				.listPlatformOrgs()
				.then((nodes) => {
					if (!cancelled) setOrgDepts(flattenPlatformOrgDepartments(nodes));
				})
				.catch(() => {
					if (!cancelled) setOrgDepts([]);
				});
		}
		return () => {
			cancelled = true;
		};
	}, [screenId]);

	// ── Load platform users ──
	const loadUsers = useCallback(async (keyword: string) => {
		const seq = ++userSearchSeqRef.current;
		setUsersLoading(true);
		try {
			const result = await analyticsApi.listPlatformUsers(keyword || undefined);
			if (seq !== userSearchSeqRef.current) return;
			setPlatformUsers((current) => mergePlatformUsers(current, result || []));
		} catch {
			// Keep the cached directory so local display-name filtering still works.
		} finally {
			if (seq === userSearchSeqRef.current) {
				setUsersLoading(false);
			}
		}
	}, []);

	const loadGrantUserDirectory = useCallback(async () => {
		try {
			const result = await analyticsApi.listPlatformUsers(undefined, false);
			setGrantUserDirectory(result || []);
		} catch {
			setGrantUserDirectory([]);
		}
	}, []);

	// ── Load roles ──
	const loadRoles = useCallback(async () => {
		setRolesLoading(true);
		try {
			const result = await analyticsApi.listPlatformRoles();
			setRoles(result || []);
		} catch {
			setRoles([]);
		} finally {
			setRolesLoading(false);
		}
	}, []);

	// ── Trigger load on mount ──
	useEffect(() => {
		loadGrantUserDirectory();
		loadRoles();
	}, [loadGrantUserDirectory, loadRoles]);

	// Reset selection state when tab changes
	useEffect(() => {
		setSearchQuery('');
		setSelectedIds(new Set());
		setCurrentPage(1);
		if (granteeType === 'USER') {
			loadUsers('');
		}
	}, [granteeType, loadUsers]);

	// ── Debounced user search ──
	useEffect(() => {
		if (granteeType !== 'USER') return;
		const timer = setTimeout(() => {
			loadUsers(searchQuery);
		}, 250);
		return () => clearTimeout(timer);
	}, [searchQuery, granteeType, loadUsers]);

	const deptLabelMap = useMemo(() => buildDepartmentLabelMap(orgDepts), [orgDepts]);
	const resolveDeptName = useCallback(
		(code: string): string => {
			const trimmed = String(code || '').trim();
			if (!trimmed) return '';
			return deptLabelMap.get(trimmed) || trimmed;
		},
		[deptLabelMap],
	);
	const operatorDeptLabel = useMemo(
		() => (operatorDeptCode ? resolveDeptName(operatorDeptCode) : ''),
		[operatorDeptCode, resolveDeptName],
	);

	const selectableDeptOptions = useMemo(
		() => resolveSelectableDepartmentOptions(orgDepts, grantScopeMode, effectiveCapabilities?.allowedDeptCodes),
		[effectiveCapabilities?.allowedDeptCodes, grantScopeMode, orgDepts],
	);

	const effectiveExtraDeptCodes = useMemo(() => {
		if (addPerm !== 'READ') return [] as string[];
		if (grantScopeMode === 'ALL_DEPTS') {
			if (dataScopeChoice === 'ALL') {
				return [ALL_DEPTS_GRANT_TOKEN];
			}
			if (dataScopeChoice === 'CUSTOM') {
				return selectedExtraDepts;
			}
			return [] as string[];
		}
		if (grantScopeMode === 'SELF_DEPT' && operatorDeptCode) {
			if (!canManageScreenAcl) {
				return [operatorDeptCode];
			}
			return grantSelfDeptChecked ? [operatorDeptCode] : [];
		}
		return [] as string[];
	}, [addPerm, canManageScreenAcl, dataScopeChoice, grantScopeMode, grantSelfDeptChecked, operatorDeptCode, selectedExtraDepts]);

	const effectiveExtraDeptLabels = useMemo(
		() =>
			effectiveExtraDeptCodes
				.filter((code) => !isAllDeptsGrantToken(code))
				.map((code) => resolveDeptName(code))
				.filter(Boolean),
		[effectiveExtraDeptCodes, resolveDeptName],
	);

	const customScopeMissingDepts =
		addPerm === 'READ' &&
		grantScopeMode === 'ALL_DEPTS' &&
		dataScopeChoice === 'CUSTOM' &&
		selectedExtraDepts.length === 0;

	// ── Filtered roles (frontend filter) ──
	const filteredRoles = useMemo(() => {
		if (!searchQuery.trim()) return roles;
		const kw = searchQuery.trim().toLowerCase();
		return roles.filter(
			(r) =>
				(r.name || '').toLowerCase().includes(kw) ||
				(r.description || '').toLowerCase().includes(kw),
		);
	}, [roles, searchQuery]);

	const filteredUsers = useMemo(() => {
		return platformUsers.filter(
			(user) => !isCurrentGrantUser(user, currentUser) && matchesGrantUserSearch(user, searchQuery),
		);
	}, [platformUsers, searchQuery, currentUser]);

	// ── Build lookup maps for existing grants ──
	const userDisplayMap = useMemo(() => {
		const map = new Map<string, PlatformUser>();
		for (const u of grantUserDirectory) {
			if (u.username) map.set(u.username.toLowerCase(), u);
			if (u.id != null) map.set(String(u.id).toLowerCase(), u);
			if (u.displayName) map.set(u.displayName.trim().toLowerCase(), u);
		}
		return map;
	}, [grantUserDirectory]);

	// Backfill any existing grant user not yet in userDisplayMap
	useEffect(() => {
		const missingKeys = rows
			.filter((row) => row.subjectType === 'USER')
			.map((row) => (row.subjectUsername || row.subjectId || '').trim())
			.filter((key) => key && !/^\d+$/.test(key) && !userDisplayMap.has(key.toLowerCase()));
		if (missingKeys.length === 0) return;
		const uniqueKeys = Array.from(new Set(missingKeys));
		for (const key of uniqueKeys) {
			void analyticsApi.listPlatformUsers(key, false).then((found) => {
				if (found && found.length > 0) {
					setGrantUserDirectory((current) => mergePlatformUsers(current, found));
				}
			});
		}
	}, [rows, userDisplayMap]);

	const roleDisplayMap = useMemo(() => {
		const map = new Map<string, PlatformRole>();
		for (const r of roles) {
			map.set(r.name.toLowerCase(), r);
		}
		return map;
	}, [roles]);

	const findGrantUser = (row: ScreenAclEntry): PlatformUser | undefined => {
		if (row.subjectType !== 'USER') return undefined;
		const lookupKeys = [row.subjectId, row.subjectUsername, sanitizeDisplayText(row.subjectName)]
			.filter(Boolean)
			.map((id) => String(id).trim().toLowerCase());
		return lookupKeys.map((id) => userDisplayMap.get(id)).find(Boolean);
	};

	const resolveGrantLabel = (row: ScreenAclEntry): string => {
		if (row.subjectType === 'USER') {
			const u = findGrantUser(row);
			if (u) return u.displayName || u.username;
			if (row.subjectName) return sanitizeDisplayText(row.subjectName) || row.subjectName;
			if (row.subjectUsername) return row.subjectUsername;
		}
		if (row.subjectType === 'ROLE') {
			const r = roleDisplayMap.get((row.subjectId || '').toLowerCase());
			if (r) return r.description || r.name;
		}
		return row.subjectId;
	};

	const resolveGrantDepartment = (row: ScreenAclEntry): string => {
		if (row.subjectType !== 'USER') return '-';
		const u = findGrantUser(row);
		if (u) return u.deptName || u.deptCode || '-';
		const grant = row as GrantRowWithDept;
		return (
			grant.subjectDeptName ||
			grant.granteeDeptName ||
			grant.deptName ||
			grant.subjectDeptCode ||
			grant.granteeDeptCode ||
			grant.deptCode ||
			'-'
		);
	};

	const grantSortColumns = useMemo(
		() => ({
			subjectType: stringComparator<ScreenAclEntry>(
				(r) => GRANTEE_TYPE_LABELS[r.subjectType] || r.subjectType,
			),
			label: stringComparator<ScreenAclEntry>((r) => resolveGrantLabel(r)),
			department: stringComparator<ScreenAclEntry>((r) => resolveGrantDepartment(r)),
			perm: stringComparator<ScreenAclEntry>((r) => PERM_LABELS[r.perm] || r.perm),
		}),
		// Label and department resolution depend on user/role maps; recompute when those change.
		// eslint-disable-next-line react-hooks/exhaustive-deps
		[userDisplayMap, roleDisplayMap],
	);
	const { sortedItems: sortedGrants, sortState: grantSortState, requestSort: requestGrantSort } =
		useTableSort(rows, {
			columns: grantSortColumns,
			defaultSort: { key: 'subjectType', direction: 'asc' },
		});

	const [grantQuery, setGrantQuery] = useState('');
	const [grantPerm, setGrantPerm] = useState('');
	const [grantPage, setGrantPage] = useState(1);
	const [checkedGrants, setCheckedGrants] = useState<Array<string | number>>([]);
	const [removing, setRemoving] = useState(false);
	const filteredGrants = sortedGrants.filter(row =>
		(!grantPerm || row.perm === grantPerm) &&
		[resolveGrantLabel(row), row.subjectUsername, row.subjectId].some(value =>
			normalizeGrantSearchValue(value).includes(normalizeGrantSearchValue(grantQuery))),
	);
	const visiblePage = Math.min(grantPage, Math.max(1, Math.ceil(filteredGrants.length / PAGE_SIZE)));
	const grantPageRows = filteredGrants.slice((visiblePage - 1) * PAGE_SIZE, visiblePage * PAGE_SIZE);
	const removableIds = (entries: ScreenAclEntry[]) => entries.flatMap(row =>
		canManageScreenAcl && row.perm !== 'OWNER' && row.id != null ? [row.id] : []);
	const pageIds = removableIds(grantPageRows);
	const selectedGrantIds = removableIds(filteredGrants).filter(id => checkedGrants.includes(id));
	const pageChecked = pageIds.length > 0 && pageIds.every(id => checkedGrants.includes(id));

	const candidateList: (PlatformUser | PlatformRole)[] = granteeType === 'USER' ? filteredUsers : filteredRoles;
	const totalItems = candidateList.length;
	const totalPages = Math.max(1, Math.ceil(totalItems / PAGE_SIZE));
	const safePage = Math.min(currentPage, totalPages);
	const pagedItems = candidateList.slice((safePage - 1) * PAGE_SIZE, safePage * PAGE_SIZE);

	// Reset page when search changes
	useEffect(() => {
		setCurrentPage(1);
	}, [searchQuery, granteeType]);

	// ── Checkbox helpers ──
	const getCandidateId = (item: PlatformUser | PlatformRole): string => {
		if (granteeType === 'USER') {
			return (item as PlatformUser).username;
		}
		return (item as PlatformRole).name;
	};

	const toggleSelect = (id: string) => {
		setSelectedIds((prev) => {
			const next = new Set(prev);
			if (next.has(id)) next.delete(id);
			else next.add(id);
			return next;
		});
	};

	const isAllPageSelected = pagedItems.length > 0 && pagedItems.every((item) => selectedIds.has(getCandidateId(item)));

	const togglePageAll = () => {
		setSelectedIds((prev) => {
			const next = new Set(prev);
			const pageIds = pagedItems.map(getCandidateId);
			if (isAllPageSelected) {
				pageIds.forEach((id) => next.delete(id));
			} else {
				pageIds.forEach((id) => next.add(id));
			}
			return next;
		});
	};

	// ── Add selected grants ──
	const handleAddSelected = async () => {
		if (!screenId || selectedIds.size === 0) return;
		setAdding(true);
		setError(null);
		try {
			const permission = toBackendPermission(addPerm);
			const extraPayload =
				addPerm !== 'READ'
					? { extraDeptCodes: [] as string[], mergeExtraDepts: false }
					: grantScopeMode === 'ALL_DEPTS'
						? { extraDeptCodes: effectiveExtraDeptCodes, mergeExtraDepts: false }
						: {
								...(effectiveExtraDeptCodes.length > 0 ? { extraDeptCodes: effectiveExtraDeptCodes } : {}),
								mergeExtraDepts: true,
							};
			for (const granteeId of selectedIds) {
				await analyticsApi.addScreenGrant(screenId, {
					granteeType,
					granteeId,
					permission,
					...extraPayload,
				});
			}
			setSelectedIds(new Set());
			if (grantScopeMode === 'ALL_DEPTS') {
				setSelectedExtraDepts([]);
				setDataScopeChoice('ALL');
			}
			await loadGrants();
		} catch (e) {
			setError(e instanceof Error ? e.message : '添加权限失败');
		} finally {
			setAdding(false);
		}
	};

	// ── Append extra departments on existing row ──
	const handleAppendExtraDepts = async (row: ScreenAclEntry, deptCodesToAppend: string[]) => {
		if (!screenId || row.id == null || deptCodesToAppend.length === 0) return;
		setSavingRowId(row.id);
		setError(null);
		try {
			await analyticsApi.addScreenGrant(screenId, {
				granteeType: row.subjectType,
				granteeId: row.subjectUsername || row.subjectId,
				permission: 'VIEWER',
				extraDeptCodes: deptCodesToAppend,
				mergeExtraDepts: true,
			});
			setEditingRowId(null);
			setEditingRowDepts([]);
			await loadGrants();
		} catch (e) {
			setError(e instanceof Error ? e.message : '补充部门权限失败');
		} finally {
			setSavingRowId(null);
		}
	};

	// ── Revoke single extra department from row ──
	const handleRevokeExtraDept = async (row: ScreenAclEntry, deptCode: string) => {
		if (!screenId || row.id == null || !deptCode) return;
		setSavingRowId(row.id);
		setError(null);
		try {
			await analyticsApi.revokeScreenGrantDept(screenId, row.id, deptCode);
			await loadGrants();
		} catch (e) {
			setError(e instanceof Error ? e.message : '撤销部门权限失败');
		} finally {
			setSavingRowId(null);
		}
	};

	// ── Revoke grant ──
	const handleRevoke = async (ids: Array<string | number>) => {
		if (!screenId || removing || !ids.length || !confirm(`确定移除选中的 ${ids.length} 条权限吗？`)) return;
		setRemoving(true);
		setError(null);
		const removed = new Set<string | number>();
		try {
			for (const id of ids) {
				await analyticsApi.revokeScreenGrant(screenId, id);
				removed.add(id);
			}
		} catch (e) {
			setError(`已移除 ${removed.size} 条，移除失败：${e instanceof Error ? e.message : '请求失败'}`);
		} finally {
			setRows(current => current.filter(row => row.id == null || !removed.has(row.id)));
			setCheckedGrants(current => current.filter(id => !removed.has(id)));
			setRemoving(false);
		}
	};

	const assignablePerms: ('MANAGE' | 'READ')[] = isOwner ? ['MANAGE', 'READ'] : ['READ'];

	const cellCls = 'px-3 py-2 text-sm text-text-primary';
	const headerCls = 'text-left font-medium px-3 py-2 text-sm text-text-secondary bg-surface-secondary';

	const renderRowDataScope = (row: ScreenAclEntry) => {
		if (isInstituteFullScopeGrant(row)) {
			return (
				<span className="inline-flex items-center px-2 py-0.5 rounded bg-brand/10 text-brand text-xs font-medium">
					全所部门（角色自带）
				</span>
			);
		}
		const extraCodes = Array.isArray(row.extraDeptCodes) ? row.extraDeptCodes : [];
		const hasScreenAllDepts = extraCodes.some((code) => isAllDeptsGrantToken(code));
		const specificExtraCodes = extraCodes.filter((code) => !isAllDeptsGrantToken(code));
		const baseText =
			row.subjectType === 'ROLE'
				? '成员本部门'
				: row.perm === 'OWNER'
					? '本部门（所级角色看全所）'
					: '本部门';
		const rowBusy = savingRowId != null && String(savingRowId) === String(row.id);
		const isEditingThisRow = editingRowId != null && String(editingRowId) === String(row.id);

		if (hasScreenAllDepts) {
			const canRevokeAllDepts = row.id != null && grantScopeMode === 'ALL_DEPTS';
			return (
				<div className="flex items-center gap-1.5 flex-wrap">
					<span
						className="inline-flex items-center gap-1 px-2 py-0.5 rounded border border-brand/35 bg-brand/10 text-brand text-xs font-medium"
						title="允许在此大屏查看当前及后续新增的所有部门数据（仅此屏生效，不可转授权）"
					>
						全所部门
						{canRevokeAllDepts && (
							<button
								type="button"
								className="ml-0.5 border-none bg-transparent text-brand hover:text-error cursor-pointer p-0 leading-none"
								disabled={rowBusy}
								onClick={() => void handleRevokeExtraDept(row, ALL_DEPTS_GRANT_TOKEN)}
								title="撤回全所部门数据范围，恢复为仅看本部门（保留大屏查看权）"
							>
								&times;
							</button>
						)}
					</span>
				</div>
			);
		}

		const canAppendSelfDept =
			row.perm !== 'OWNER' &&
			row.id != null &&
			grantScopeMode === 'SELF_DEPT' &&
			Boolean(operatorDeptCode) &&
			!specificExtraCodes.includes(operatorDeptCode);
		const canManageAllDeptsOnRow =
			row.perm !== 'OWNER' && row.perm !== 'MANAGE' && row.id != null && grantScopeMode === 'ALL_DEPTS';
		const canAppendAnyDept = canManageAllDeptsOnRow && selectableDeptOptions.length > 0;

		return (
			<div className="flex items-center gap-1.5 flex-wrap">
				<span className="inline-flex items-center px-2 py-0.5 rounded bg-surface-secondary text-text-secondary text-xs">
					{baseText}
				</span>
				{specificExtraCodes.map((code) => {
					const canRemoveTag =
						row.id != null &&
						(grantScopeMode === 'ALL_DEPTS' ||
							(grantScopeMode === 'SELF_DEPT' && Boolean(operatorDeptCode) && code === operatorDeptCode));
					return (
						<span
							key={code}
							className="inline-flex items-center gap-1 px-2 py-0.5 rounded border border-brand/30 bg-brand/10 text-brand text-xs font-medium"
							title={`额外授权查看部门编码：${code}`}
						>
							+{resolveDeptName(code)}
							{canRemoveTag && (
								<button
									type="button"
									className="ml-0.5 border-none bg-transparent text-brand hover:text-error cursor-pointer p-0 leading-none"
									disabled={rowBusy}
									onClick={() => void handleRevokeExtraDept(row, code)}
									title={`撤销查看${resolveDeptName(code)}数据`}
								>
									&times;
								</button>
							)}
						</span>
					);
				})}
				{canAppendSelfDept && (
					<button
						type="button"
						className="px-1.5 py-0.5 rounded border border-dashed border-brand/50 bg-transparent text-xs text-brand cursor-pointer hover:bg-brand/10 disabled:opacity-40"
						disabled={rowBusy}
						onClick={() => void handleAppendExtraDepts(row, [operatorDeptCode])}
						title={`允许在此大屏额外查看${operatorDeptLabel}数据`}
					>
						+{operatorDeptLabel}
					</button>
				)}
				{canAppendAnyDept && !isEditingThisRow && (
					<button
						type="button"
						className="px-1.5 py-0.5 rounded border border-dashed border-border-default bg-transparent text-xs text-text-secondary cursor-pointer hover:border-brand hover:text-brand disabled:opacity-40"
						disabled={rowBusy}
						onClick={() => {
							setEditingRowId(row.id ?? null);
							setEditingRowDepts([]);
						}}
					>
						+部门
					</button>
				)}
				{canManageAllDeptsOnRow && !isEditingThisRow && (
					<button
						type="button"
						className="px-1.5 py-0.5 rounded border border-dashed border-brand/40 bg-transparent text-xs text-brand cursor-pointer hover:bg-brand/10 disabled:opacity-40"
						disabled={rowBusy}
						onClick={() => void handleAppendExtraDepts(row, [ALL_DEPTS_GRANT_TOKEN])}
						title="设为在此大屏可看全所所有部门数据（仅此屏生效）"
					>
						全所部门
					</button>
				)}
				{canAppendAnyDept && isEditingThisRow && (
					<div className="flex items-center gap-1 w-full mt-1">
						<Select
							mode="multiple"
							size="small"
							allowClear
							showSearch
							optionFilterProp="label"
							placeholder="选择额外部门"
							value={editingRowDepts}
							onChange={(vals) => setEditingRowDepts(vals)}
							options={selectableDeptOptions.filter((opt) => !specificExtraCodes.includes(opt.value))}
							style={{ minWidth: 180, flex: 1 }}
						/>
						<button
							type="button"
							className="px-2 py-0.5 rounded bg-brand text-white text-xs border-none cursor-pointer disabled:opacity-40"
							disabled={rowBusy || editingRowDepts.length === 0}
							onClick={() => void handleAppendExtraDepts(row, editingRowDepts)}
						>
							确定
						</button>
						<button
							type="button"
							className="px-2 py-0.5 rounded border border-border-default bg-surface-card text-text-secondary text-xs cursor-pointer"
							disabled={rowBusy}
							onClick={() => {
								setEditingRowId(null);
								setEditingRowDepts([]);
							}}
						>
							取消
						</button>
					</div>
				)}
			</div>
		);
	};

	return (
		<>
			{!screenId && <div className="text-sm opacity-80">请先保存大屏后再配置权限。</div>}
			{forbidden && (
				<div className="border border-warning bg-warning/10 text-text-primary rounded-lg px-4 py-6 mb-3 text-center">
					<div className="text-sm font-medium mb-1">无权管理此大屏的权限</div>
					<div className="text-sm text-text-secondary">
						需具备大屏拥有者、所级领导/管理员或本部门领导身份（针对已发布大屏）方可配置共享权限。
					</div>
				</div>
			)}
			{error && !forbidden && (
				<div className="border border-error bg-error/10 text-error rounded-lg p-2.5 mb-3 text-sm whitespace-pre-wrap">
					{error}
				</div>
			)}

			{/* ── Section 1: Existing Grants ── */}
			{!forbidden && <div className="mb-5">
				<div className="text-sm font-medium text-text-primary mb-2">已有权限</div>
				<div className="flex flex-wrap items-center gap-2 mb-2">
					<input aria-label="按名称搜索已有权限" placeholder="搜索名称" className="rounded border px-2 py-1" value={grantQuery}
						onChange={e => { setGrantQuery(e.target.value); setGrantPage(1); setCheckedGrants([]); }} />
					<select aria-label="按大屏权限筛选" className="rounded border px-2 py-1" value={grantPerm}
						onChange={e => { setGrantPerm(e.target.value); setGrantPage(1); setCheckedGrants([]); }}>
						<option value="">全部权限</option>
						{Object.entries(PERM_LABELS).map(([key, label]) => <option key={key} value={key}>{label}</option>)}
					</select>
					{canManageScreenAcl && <button type="button" disabled={removing || !selectedGrantIds.length}
						className="px-2 py-0.5 rounded border border-border-default bg-surface-card text-sm text-error cursor-pointer hover:border-error hover:bg-error/10 disabled:opacity-50 disabled:cursor-not-allowed disabled:hover:border-border-default disabled:hover:bg-surface-card"
						onClick={() => void handleRevoke(selectedGrantIds)}>批量移除（{selectedGrantIds.length}）</button>}
				</div>
				{loading ? (
					<div className="text-sm text-text-muted py-4 text-center">加载中...</div>
				) : filteredGrants.length === 0 ? (
					<div className="text-sm text-text-muted py-4 text-center border border-border-default rounded-lg">{rows.length ? '没有匹配的权限记录' : '暂无权限记录'}</div>
				) : (
					<div className="rounded-lg border border-border-default overflow-hidden">
						<table className="w-full border-collapse">
							<thead>
								<tr>
									{canManageScreenAcl && <th className={headerCls}><input type="checkbox" aria-label="选择本页可移除权限"
										disabled={removing || !pageIds.length} checked={pageChecked} onChange={() =>
											setCheckedGrants(current => pageChecked ? current.filter(id => !pageIds.includes(id)) : Array.from(new Set([...current, ...pageIds])))}
									/></th>}
									<SortableHeader
										sortKey="subjectType"
										sortState={grantSortState}
										onSort={requestGrantSort}
										className="text-sm text-text-secondary bg-surface-secondary"
									>
										类型
									</SortableHeader>
									<SortableHeader
										sortKey="label"
										sortState={grantSortState}
										onSort={requestGrantSort}
										className="text-sm text-text-secondary bg-surface-secondary"
									>
										名称
									</SortableHeader>
									<SortableHeader
										sortKey="department"
										sortState={grantSortState}
										onSort={requestGrantSort}
										className="text-sm text-text-secondary bg-surface-secondary"
									>
										部门
									</SortableHeader>
									<th className={headerCls}>此屏可看数据</th>
									<SortableHeader
										sortKey="perm"
										sortState={grantSortState}
										onSort={requestGrantSort}
										className="text-sm text-text-secondary bg-surface-secondary"
									>
										大屏权限
									</SortableHeader>
									<th className={`${headerCls} text-right`}>操作</th>
								</tr>
							</thead>
							<tbody>
								{grantPageRows.map((row, idx) => (
									<tr key={row.id ?? idx} className="border-t border-border-default">
										{canManageScreenAcl && <td className={cellCls}>
											{row.perm !== 'OWNER' && row.id != null && <input type="checkbox" aria-label={`选择权限：${resolveGrantLabel(row)}`}
												disabled={removing} checked={checkedGrants.includes(row.id)} onChange={() => {
													const id = row.id!;
													setCheckedGrants(current => current.includes(id) ? current.filter(item => item !== id) : [...current, id]);
												}} />}
										</td>}
										<td className={cellCls}>{GRANTEE_TYPE_LABELS[row.subjectType] || row.subjectType}</td>
										<td className={cellCls}>{resolveGrantLabel(row)}</td>
										<td className={`${cellCls} text-text-secondary`}>{resolveGrantDepartment(row)}</td>
										<td className={cellCls}>{renderRowDataScope(row)}</td>
										<td className={cellCls}>
											<span className={row.perm === 'OWNER' ? 'font-semibold text-brand' : ''}>
												{PERM_LABELS[row.perm] || row.perm}
											</span>
										</td>
										<td className={`${cellCls} text-right`}>
											{row.perm !== 'OWNER' && row.id != null && canManageScreenAcl ? (
												<button
													type="button"
													className="px-2 py-0.5 rounded border border-border-default bg-surface-card text-sm text-error cursor-pointer hover:border-error hover:bg-error/10"
													disabled={removing}
													onClick={() => void handleRevoke([row.id!])}
												>
													移除
												</button>
											) : null}
										</td>
									</tr>
								))}
							</tbody>
						</table>
						<Pagination className="p-2" size="small" current={visiblePage} pageSize={PAGE_SIZE}
							total={filteredGrants.length} onChange={setGrantPage} showSizeChanger={false} hideOnSinglePage />
					</div>
				)}
			</div>}

			{/* ── Section 2: Add Grant ── */}
			{screenId && !forbidden && (
				<div className="border-t border-border-default pt-4">
					<div className="text-sm font-medium text-text-primary mb-3">添加权限</div>

					{/* Type & perm selectors */}
					<div className="flex items-center gap-3 mb-3 flex-wrap">
						<div className="flex items-center gap-1.5">
							<span className="text-sm text-text-secondary">授权类型</span>
							<select
								className="px-2.5 py-1.5 border border-border-default rounded bg-surface-card text-text-primary text-sm focus:outline-none focus:border-brand"
								value={granteeType}
								onChange={(e) => {
									setGranteeType(e.target.value as 'USER' | 'ROLE');
									setSelectedIds(new Set());
								}}
							>
								<option value="USER">用户</option>
								<option value="ROLE">角色</option>
							</select>
						</div>
						<div className="flex items-center gap-1.5">
							<span className="text-sm text-text-secondary">大屏权限</span>
							<select
								className="px-2.5 py-1.5 border border-border-default rounded bg-surface-card text-text-primary text-sm focus:outline-none focus:border-brand"
								value={addPerm}
								onChange={(e) => setAddPerm(e.target.value as 'MANAGE' | 'READ')}
							>
								{assignablePerms.map((p) => (
									<option key={p} value={p}>{PERM_LABELS[p]}</option>
								))}
							</select>
						</div>
						<div className="flex-1 min-w-[180px]">
							<input
								className="w-full px-2.5 py-1.5 border border-border-default rounded bg-surface-card text-text-primary text-sm focus:outline-none focus:border-brand"
								value={searchQuery}
								onChange={(e) => setSearchQuery(e.target.value)}
								placeholder={granteeType === 'USER' ? '搜索用户名或姓名...' : '搜索角色ID或角色名称...'}
							/>
						</div>
					</div>

					{/* Step 2: Clear separation — Data scope on this screen */}
					{addPerm === 'MANAGE' && (
						<div className="mb-3 px-3 py-2 rounded-lg border border-border-default bg-surface-secondary/40 text-xs text-text-secondary">
							「管理者」用于协作编辑大屏内容；查看数据时按其自身角色或所属部门生效。
						</div>
					)}
					{addPerm === 'READ' && grantScopeMode === 'ALL_DEPTS' && (
						<div className="mb-3 p-2.5 rounded-lg border border-border-default bg-surface-secondary/50 space-y-2">
							<div className="flex items-center gap-4 flex-wrap">
								<span className="text-sm font-medium text-text-primary whitespace-nowrap">此屏可看数据</span>
								<label className="inline-flex items-center gap-1.5 text-sm text-text-primary cursor-pointer">
									<input
										type="radio"
										name={`screen-data-scope-${String(screenId)}`}
										checked={dataScopeChoice === 'ALL'}
										onChange={() => setDataScopeChoice('ALL')}
										className="cursor-pointer"
									/>
									<span>全所部门（默认）</span>
								</label>
								<label className="inline-flex items-center gap-1.5 text-sm text-text-primary cursor-pointer">
									<input
										type="radio"
										name={`screen-data-scope-${String(screenId)}`}
										checked={dataScopeChoice === 'SELF'}
										onChange={() => setDataScopeChoice('SELF')}
										className="cursor-pointer"
									/>
									<span>{granteeType === 'ROLE' ? '仅成员本部门' : '仅本部门'}</span>
								</label>
								<label className="inline-flex items-center gap-1.5 text-sm text-text-primary cursor-pointer">
									<input
										type="radio"
										name={`screen-data-scope-${String(screenId)}`}
										checked={dataScopeChoice === 'CUSTOM'}
										onChange={() => setDataScopeChoice('CUSTOM')}
										className="cursor-pointer"
									/>
									<span>{granteeType === 'ROLE' ? '成员本部门 + 指定部门' : '本部门 + 指定部门'}</span>
								</label>
							</div>
							{dataScopeChoice === 'CUSTOM' && (
								<div className="flex items-center gap-2.5 flex-wrap pt-1">
									<span className="text-xs text-text-secondary whitespace-nowrap">额外可看部门</span>
									<Select
										mode="multiple"
										allowClear
										showSearch
										optionFilterProp="label"
										placeholder="选择允许在此大屏额外查看数据的部门（支持多选）"
										value={selectedExtraDepts}
										onChange={(vals) => setSelectedExtraDepts(vals)}
										options={selectableDeptOptions}
										style={{ minWidth: 320, flex: 1 }}
									/>
								</div>
							)}
							{dataScopeChoice === 'ALL' && (
								<div className="text-xs text-text-secondary">
									包含当前及以后新增的所有部门数据，仅对当前大屏生效；被授权人仍是查看者，不能向他人转授权。
								</div>
							)}
						</div>
					)}
					{addPerm === 'READ' && grantScopeMode === 'SELF_DEPT' && operatorDeptCode && (
						<div className="mb-3 p-2.5 rounded-lg border border-brand/25 bg-brand/5 flex items-center justify-between gap-2 flex-wrap">
							<div className="flex items-center gap-3 flex-wrap">
								<span className="text-sm font-medium text-text-primary whitespace-nowrap">此屏可看数据</span>
								<label className="inline-flex items-center gap-2 text-sm text-text-primary cursor-pointer">
									<input
										type="checkbox"
										checked={!canManageScreenAcl ? true : grantSelfDeptChecked}
										disabled={!canManageScreenAcl}
										onChange={(e) => setGrantSelfDeptChecked(e.target.checked)}
										className="cursor-pointer"
									/>
									<span>
										本部门 + <strong className="text-brand">{operatorDeptLabel}</strong> 数据
									</span>
								</label>
							</div>
							<span className="text-xs text-text-secondary">
								仅对当前大屏生效，保留被授权人原有本部门范围
							</span>
						</div>
					)}
					{addPerm === 'READ' && grantScopeMode === 'SCREEN_ONLY' && (
						<div className="mb-3 px-3 py-2 rounded-lg border border-border-default bg-surface-secondary/40 text-xs text-text-secondary">
							此操作仅共享大屏查看权；被授权人打开大屏时仅可查看各自所属部门的数据。
						</div>
					)}

					{/* Candidate table */}
					<div className="rounded-lg border border-border-default overflow-hidden mb-3">
						<table className="w-full border-collapse">
							<thead>
								<tr>
									<th className={`${headerCls} w-10`}>
										<input
											type="checkbox"
											checked={isAllPageSelected}
											onChange={togglePageAll}
											className="cursor-pointer"
										/>
									</th>
									{granteeType === 'USER' ? (
										<>
											<th className={headerCls}>用户名</th>
											<th className={headerCls}>姓名</th>
											<th className={headerCls}>部门</th>
										</>
									) : (
										<>
											<th className={headerCls}>角色ID</th>
											<th className={headerCls}>角色名称</th>
											<th className={headerCls}>来源</th>
										</>
									)}
								</tr>
							</thead>
							<tbody>
								{(usersLoading || rolesLoading) ? (
									<tr>
										<td colSpan={4} className="text-center text-sm text-text-muted py-6">加载中...</td>
									</tr>
								) : pagedItems.length === 0 ? (
									<tr>
										<td colSpan={4} className="text-center text-sm text-text-muted py-6">
											{searchQuery ? '无匹配结果' : '暂无数据'}
										</td>
									</tr>
								) : granteeType === 'USER' ? (
									(pagedItems as PlatformUser[]).map((user) => {
										const uid = user.username;
										return (
											<tr
												key={uid}
												className={`border-t border-border-default cursor-pointer transition-colors duration-100 ${selectedIds.has(uid) ? 'bg-brand/5' : 'hover:bg-surface-secondary/50'}`}
												onClick={() => toggleSelect(uid)}
											>
												<td className={cellCls}>
													<input
														type="checkbox"
														checked={selectedIds.has(uid)}
														onChange={() => toggleSelect(uid)}
														onClick={(e) => e.stopPropagation()}
														className="cursor-pointer"
													/>
												</td>
												<td className={cellCls}>{user.username}</td>
												<td className={cellCls}>{user.displayName || '-'}</td>
												<td className={`${cellCls} text-text-secondary`}>{user.deptName || user.deptCode || '-'}</td>
											</tr>
										);
									})
								) : (
									(pagedItems as PlatformRole[]).map((role) => {
										const rid = role.name;
										const sourceLabels: Record<string, string> = { builtin: '内置', custom: '自定义', assignment: '分配' };
										return (
											<tr
												key={rid}
												className={`border-t border-border-default cursor-pointer transition-colors duration-100 ${selectedIds.has(rid) ? 'bg-brand/5' : 'hover:bg-surface-secondary/50'}`}
												onClick={() => toggleSelect(rid)}
											>
												<td className={cellCls}>
													<input
														type="checkbox"
														checked={selectedIds.has(rid)}
														onChange={() => toggleSelect(rid)}
														onClick={(e) => e.stopPropagation()}
														className="cursor-pointer"
													/>
												</td>
												<td className={`${cellCls} font-medium`}>{role.name}</td>
												<td className={`${cellCls} text-text-secondary`}>{role.description || '-'}</td>
												<td className={cellCls}>{sourceLabels[role.source || ''] || role.source || '-'}</td>
											</tr>
										);
									})
								)}
							</tbody>
						</table>
					</div>

					{/* Confirmation summary */}
					{selectedIds.size > 0 && (
						<div className="mb-2.5 px-3 py-2 rounded-md border border-brand/25 bg-brand/5 text-xs text-text-primary">
							所选 <strong>{selectedIds.size}</strong> {granteeType === 'USER' ? '人' : '个角色'} —{' '}
							<strong>大屏权限：</strong>
							{PERM_LABELS[addPerm]} ｜ <strong>此屏可看数据：</strong>
							{addPerm === 'MANAGE' ? (
								<span>按本人角色或所属部门</span>
							) : effectiveExtraDeptCodes.some((c) => isAllDeptsGrantToken(c)) ? (
								<strong className="text-brand">全所部门（仅此屏生效）</strong>
							) : effectiveExtraDeptLabels.length > 0 ? (
								<span>
									{granteeType === 'ROLE' ? '成员本部门' : '本部门'} +{' '}
									<strong className="text-brand">{effectiveExtraDeptLabels.join('、')}</strong>
								</span>
							) : (
								<span>{granteeType === 'ROLE' ? '仅成员本部门' : '仅各自本部门'}</span>
							)}
						</div>
					)}

					{/* Pagination & action */}
					<div className="flex items-center justify-between flex-wrap gap-2">
						<div className="text-sm text-text-muted">
							共 {totalItems} 条
							{selectedIds.size > 0 && (
								<span className="ml-2 text-brand font-medium">已选 {selectedIds.size} 项</span>
							)}
						</div>
						<div className="flex items-center gap-1.5">
							{totalPages > 1 && (
								<div className="flex items-center gap-1 mr-3">
									<button
										type="button"
										className="px-2 py-1 rounded border border-border-default bg-surface-card text-sm cursor-pointer hover:border-brand disabled:opacity-40 disabled:cursor-not-allowed"
										disabled={safePage <= 1}
										onClick={() => setCurrentPage((p) => Math.max(1, p - 1))}
									>
										上一页
									</button>
									<span className="text-sm text-text-secondary px-1.5">{safePage} / {totalPages}</span>
									<button
										type="button"
										className="px-2 py-1 rounded border border-border-default bg-surface-card text-sm cursor-pointer hover:border-brand disabled:opacity-40 disabled:cursor-not-allowed"
										disabled={safePage >= totalPages}
										onClick={() => setCurrentPage((p) => Math.min(totalPages, p + 1))}
									>
										下一页
									</button>
								</div>
							)}
							<button
								type="button"
								className="px-3 py-1.5 rounded-md border border-brand bg-brand text-white text-sm cursor-pointer hover:opacity-85 disabled:opacity-40 disabled:cursor-not-allowed"
								onClick={handleAddSelected}
								disabled={adding || selectedIds.size === 0 || customScopeMissingDepts}
							>
								{adding
									? '授权中...'
									: customScopeMissingDepts && selectedIds.size > 0
										? '请先选择指定部门'
										: selectedIds.size > 0
											? `授权 ${selectedIds.size} ${granteeType === 'USER' ? '人' : '个角色'}`
										: '添加选中的 0 项'}
							</button>
						</div>
					</div>
				</div>
			)}
		</>
	);
}
