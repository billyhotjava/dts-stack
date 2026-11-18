import { message, Modal, Select } from "antd";
import { useCallback, useEffect, useMemo, useRef, useState } from "react";
import {
	analyticsApi,
	type CurrentUser,
	type PlatformRole,
	type PlatformUser,
	type ScreenListItem,
} from "../../../api/analyticsApi";
import {
	ALL_DEPTS_GRANT_TOKEN,
	buildDepartmentLabelMap,
	flattenPlatformOrgDepartments,
	isAllDeptsGrantToken,
	type OrgDepartmentOption,
} from "./orgDepartmentOptions";

export interface ScreenBatchGrantModalProps {
	open: boolean;
	screens: ScreenListItem[];
	onClose: () => void;
	onSuccess?: () => void;
}

type SelectedTarget = {
	key: string;
	granteeType: "USER" | "ROLE";
	granteeId: string;
	label: string;
};

const PAGE_SIZE = 8;

function normalizeSearch(value: string | null | undefined): string {
	return (value || "").trim().toLowerCase();
}

function isCurrentUserCandidate(user: PlatformUser, currentUser: CurrentUser | null): boolean {
	if (!currentUser) return false;
	const currentKeys = [
		currentUser.id == null ? null : String(currentUser.id),
		currentUser.platform_username,
		currentUser.email,
	]
		.map(normalizeSearch)
		.filter(Boolean);
	if (currentKeys.length === 0) return false;
	return [user.id, user.username]
		.map(normalizeSearch)
		.filter(Boolean)
		.some((k) => currentKeys.includes(k));
}

export function ScreenBatchGrantModal({ open, screens, onClose, onSuccess }: ScreenBatchGrantModalProps) {
	const [granteeType, setGranteeType] = useState<"USER" | "ROLE">("ROLE");
	const [dataScopeChoice, setDataScopeChoice] = useState<"SELF" | "CUSTOM" | "ALL">("SELF");
	const [searchQuery, setSearchQuery] = useState("");
	const [selectedTargets, setSelectedTargets] = useState<Map<string, SelectedTarget>>(new Map());
	const [selectedExtraDepts, setSelectedExtraDepts] = useState<string[]>([]);
	const [grantSelfDeptChecked, setGrantSelfDeptChecked] = useState(true);
	const [submitting, setSubmitting] = useState(false);
	const [error, setError] = useState<string | null>(null);

	const [currentUser, setCurrentUser] = useState<CurrentUser | null>(null);
	const [platformUsers, setPlatformUsers] = useState<PlatformUser[]>([]);
	const [usersLoading, setUsersLoading] = useState(false);
	const [roles, setRoles] = useState<PlatformRole[]>([]);
	const [rolesLoading, setRolesLoading] = useState(false);
	const [orgDepts, setOrgDepts] = useState<OrgDepartmentOption[]>([]);
	const [currentPage, setCurrentPage] = useState(1);
	const userSearchSeqRef = useRef(0);

	const loadUsers = useCallback(async (keyword: string) => {
		if (typeof analyticsApi.listPlatformUsers !== "function") return;
		const seq = ++userSearchSeqRef.current;
		setUsersLoading(true);
		try {
			const list = await analyticsApi.listPlatformUsers(keyword || undefined);
			if (seq !== userSearchSeqRef.current) return;
			setPlatformUsers((prev) => {
				if (!list || list.length === 0) return prev;
				const map = new Map<string, PlatformUser>();
				for (const item of prev) {
					const k = normalizeSearch(item.username || item.id);
					if (k) map.set(k, item);
				}
				for (const item of list) {
					const k = normalizeSearch(item.username || item.id);
					if (k) map.set(k, { ...map.get(k), ...item });
				}
				return Array.from(map.values());
			});
		} finally {
			if (seq === userSearchSeqRef.current) {
				setUsersLoading(false);
			}
		}
	}, []);

	useEffect(() => {
		if (!open) return;
		setError(null);
		setSearchQuery("");
		setCurrentPage(1);
		setSelectedTargets(new Map());
		setSelectedExtraDepts([]);
		setDataScopeChoice("SELF");
		setGrantSelfDeptChecked(true);

		if (typeof analyticsApi.getCurrentUser === "function") {
			analyticsApi.getCurrentUser().then(setCurrentUser).catch(() => setCurrentUser(null));
		}
		if (typeof analyticsApi.listPlatformRoles === "function") {
			setRolesLoading(true);
			analyticsApi
				.listPlatformRoles()
				.then((r) => setRoles(r || []))
				.catch(() => setRoles([]))
				.finally(() => setRolesLoading(false));
		}
		if (typeof analyticsApi.listPlatformOrgs === "function") {
			analyticsApi
				.listPlatformOrgs()
				.then((nodes) => setOrgDepts(flattenPlatformOrgDepartments(nodes)))
				.catch(() => setOrgDepts([]));
		}
		void loadUsers("");
	}, [open, loadUsers]);

	useEffect(() => {
		if (!open || granteeType !== "USER") return;
		const timer = setTimeout(() => {
			void loadUsers(searchQuery);
		}, 250);
		return () => clearTimeout(timer);
	}, [open, granteeType, searchQuery, loadUsers]);

	useEffect(() => {
		setCurrentPage(1);
	}, [granteeType, searchQuery]);

	const batchScopeMode = useMemo<"ALL_DEPTS" | "SELF_DEPT" | "SCREEN_ONLY">(() => {
		if (screens.length === 0) return "SCREEN_ONLY";
		if (screens.every((s) => s.grantScopeMode === "ALL_DEPTS")) {
			return "ALL_DEPTS";
		}
		if (
			screens.every((s) => s.grantScopeMode === "ALL_DEPTS" || s.grantScopeMode === "SELF_DEPT") &&
			screens.some((s) => Boolean(String(s.operatorDeptCode || "").trim()))
		) {
			return "SELF_DEPT";
		}
		return "SCREEN_ONLY";
	}, [screens]);

	const operatorDeptCode = useMemo(() => {
		for (const s of screens) {
			const code = String(s.operatorDeptCode || "").trim();
			if (code) return code;
		}
		return "";
	}, [screens]);

	const hasSelfDeptOnlyScreen = useMemo(
		() => screens.some((s) => s.grantScopeMode === "SELF_DEPT" && !s.canManageScreenAcl && !s.canManage),
		[screens],
	);

	const deptLabelMap = useMemo(() => buildDepartmentLabelMap(orgDepts), [orgDepts]);
	const resolveDeptName = useCallback(
		(code: string) => deptLabelMap.get(code) || code,
		[deptLabelMap],
	);
	const operatorDeptLabel = operatorDeptCode ? resolveDeptName(operatorDeptCode) : "";

	const deptSelectOptions = useMemo(
		() => orgDepts.map((d) => ({ value: d.code, label: d.label })),
		[orgDepts],
	);

	const effectiveExtraDeptCodes = useMemo(() => {
		if (batchScopeMode === "ALL_DEPTS") {
			if (dataScopeChoice === "ALL") return [ALL_DEPTS_GRANT_TOKEN];
			if (dataScopeChoice === "CUSTOM") return selectedExtraDepts;
			return [] as string[];
		}
		if (batchScopeMode === "SELF_DEPT" && operatorDeptCode) {
			if (hasSelfDeptOnlyScreen) return [operatorDeptCode];
			return grantSelfDeptChecked ? [operatorDeptCode] : [];
		}
		return [] as string[];
	}, [batchScopeMode, dataScopeChoice, grantSelfDeptChecked, hasSelfDeptOnlyScreen, operatorDeptCode, selectedExtraDepts]);

	const effectiveExtraDeptLabels = useMemo(
		() =>
			effectiveExtraDeptCodes
				.filter((code) => !isAllDeptsGrantToken(code))
				.map((code) => resolveDeptName(code)),
		[effectiveExtraDeptCodes, resolveDeptName],
	);

	const customScopeMissingDepts =
		batchScopeMode === "ALL_DEPTS" && dataScopeChoice === "CUSTOM" && selectedExtraDepts.length === 0;

	const filteredUsers = useMemo(() => {
		const kw = normalizeSearch(searchQuery);
		return platformUsers.filter((u) => {
			if (isCurrentUserCandidate(u, currentUser)) return false;
			if (!kw) return true;
			return [u.username, u.displayName, u.deptName, u.deptCode]
				.map(normalizeSearch)
				.some((v) => v.includes(kw));
		});
	}, [platformUsers, searchQuery, currentUser]);

	const filteredRoles = useMemo(() => {
		const kw = normalizeSearch(searchQuery);
		if (!kw) return roles;
		return roles.filter(
			(r) => normalizeSearch(r.name).includes(kw) || normalizeSearch(r.description).includes(kw),
		);
	}, [roles, searchQuery]);

	const candidateList: Array<PlatformUser | PlatformRole> =
		granteeType === "USER" ? filteredUsers : filteredRoles;
	const totalItems = candidateList.length;
	const totalPages = Math.max(1, Math.ceil(totalItems / PAGE_SIZE));
	const safePage = Math.min(currentPage, totalPages);
	const pagedItems = candidateList.slice((safePage - 1) * PAGE_SIZE, safePage * PAGE_SIZE);

	const toTarget = (item: PlatformUser | PlatformRole): SelectedTarget => {
		if (granteeType === "USER") {
			const u = item as PlatformUser;
			return {
				key: `USER:${u.username}`,
				granteeType: "USER",
				granteeId: u.username,
				label: u.displayName ? `${u.displayName} (${u.username})` : u.username,
			};
		}
		const r = item as PlatformRole;
		return {
			key: `ROLE:${r.name}`,
			granteeType: "ROLE",
			granteeId: r.name,
			label: r.description ? `${r.description} (${r.name})` : r.name,
		};
	};

	const toggleTarget = (target: SelectedTarget) => {
		setSelectedTargets((prev) => {
			const next = new Map(prev);
			if (next.has(target.key)) {
				next.delete(target.key);
			} else {
				next.set(target.key, target);
			}
			return next;
		});
	};

	const isAllPageSelected =
		pagedItems.length > 0 && pagedItems.every((item) => selectedTargets.has(toTarget(item).key));

	const togglePageAll = () => {
		setSelectedTargets((prev) => {
			const next = new Map(prev);
			const pageTargets = pagedItems.map(toTarget);
			if (isAllPageSelected) {
				pageTargets.forEach((t) => next.delete(t.key));
			} else {
				pageTargets.forEach((t) => next.set(t.key, t));
			}
			return next;
		});
	};

	const handleSubmit = async () => {
		if (screens.length === 0 || selectedTargets.size === 0 || submitting) return;
		setSubmitting(true);
		setError(null);
		try {
			const scopePayload =
				batchScopeMode === "ALL_DEPTS"
					? { extraDeptCodes: effectiveExtraDeptCodes, mergeExtraDepts: false }
					: {
							...(effectiveExtraDeptCodes.length > 0 ? { extraDeptCodes: effectiveExtraDeptCodes } : {}),
							mergeExtraDepts: true,
						};
			const res = await analyticsApi.batchAddScreenGrants({
				screenIds: screens.map((s) => s.id),
				targets: Array.from(selectedTargets.values()).map((t) => ({
					granteeType: t.granteeType,
					granteeId: t.granteeId,
				})),
				permission: "VIEWER",
				...scopePayload,
			});
			message.success(`已完成 ${res.screenCount} 块大屏批量授权（生效 ${res.appliedCount} 条）`);
			onSuccess?.();
			onClose();
		} catch (e) {
			setError(e instanceof Error ? e.message : "批量授权失败");
		} finally {
			setSubmitting(false);
		}
	};

	if (!open) {
		return null;
	}

	return (
		<Modal
			open={open}
			onCancel={onClose}
			title={`批量权限设置（已选 ${screens.length} 块大屏）`}
			width={820}
			footer={null}
			destroyOnClose
		>
			<div className="space-y-3.5 pt-1">
				{error && (
					<div className="border border-error bg-error/10 text-error rounded-lg p-2.5 text-sm whitespace-pre-wrap">
						{error}
					</div>
				)}

				<div className="rounded-lg border border-border-default bg-surface-secondary/50 p-2.5">
					<div className="text-xs text-text-secondary mb-1.5">目标已发布大屏（共 {screens.length} 块）：</div>
					<div className="flex flex-wrap gap-1.5 max-h-[72px] overflow-y-auto">
						{screens.map((s) => (
							<span
								key={String(s.id)}
								className="inline-flex items-center px-2 py-0.5 rounded border border-border-default bg-surface-card text-xs text-text-primary"
							>
								{s.name || `大屏 #${s.id}`}
							</span>
						))}
					</div>
				</div>

				{/* Step 1: Principal type & search */}
				<div className="flex items-center gap-3 flex-wrap">
					<div className="flex items-center gap-1.5">
						<span className="text-sm text-text-secondary">授权类型</span>
						<select
							className="px-2.5 py-1.5 border border-border-default rounded bg-surface-card text-text-primary text-sm focus:outline-none focus:border-brand"
							value={granteeType}
							onChange={(e) => setGranteeType(e.target.value as "USER" | "ROLE")}
						>
							<option value="ROLE">角色（推荐用于多人/多屏共享）</option>
							<option value="USER">用户</option>
						</select>
					</div>
					<div className="flex-1 min-w-[200px]">
						<input
							className="w-full px-2.5 py-1.5 border border-border-default rounded bg-surface-card text-text-primary text-sm focus:outline-none focus:border-brand"
							value={searchQuery}
							onChange={(e) => setSearchQuery(e.target.value)}
							placeholder={granteeType === "USER" ? "搜索用户名、姓名或部门..." : "搜索角色ID或角色名称..."}
						/>
					</div>
				</div>

				{/* Step 2: Clear separation — Screen access vs Data scope */}
				{batchScopeMode === "ALL_DEPTS" && (
					<div className="p-2.5 rounded-lg border border-border-default bg-surface-secondary/50 space-y-2">
						<div className="flex items-center gap-4 flex-wrap">
							<span className="text-sm font-medium text-text-primary whitespace-nowrap">此屏可看数据</span>
							<label className="inline-flex items-center gap-1.5 text-sm text-text-primary cursor-pointer">
								<input
									type="radio"
									name="batch-screen-data-scope"
									checked={dataScopeChoice === "SELF"}
									onChange={() => setDataScopeChoice("SELF")}
									className="cursor-pointer"
								/>
								<span>{granteeType === "ROLE" ? "仅成员本部门（默认）" : "仅本部门（默认）"}</span>
							</label>
							<label className="inline-flex items-center gap-1.5 text-sm text-text-primary cursor-pointer">
								<input
									type="radio"
									name="batch-screen-data-scope"
									checked={dataScopeChoice === "CUSTOM"}
									onChange={() => setDataScopeChoice("CUSTOM")}
									className="cursor-pointer"
								/>
								<span>{granteeType === "ROLE" ? "成员本部门 + 指定部门" : "本部门 + 指定部门"}</span>
							</label>
							<label className="inline-flex items-center gap-1.5 text-sm text-text-primary cursor-pointer">
								<input
									type="radio"
									name="batch-screen-data-scope"
									checked={dataScopeChoice === "ALL"}
									onChange={() => setDataScopeChoice("ALL")}
									className="cursor-pointer"
								/>
								<span>全所部门</span>
							</label>
						</div>
						{dataScopeChoice === "CUSTOM" && (
							<div className="flex items-center gap-2.5 flex-wrap pt-1">
								<span className="text-xs text-text-secondary whitespace-nowrap">额外可看部门</span>
								<Select
									mode="multiple"
									allowClear
									showSearch
									optionFilterProp="label"
									placeholder="选择允许在所选大屏额外查看数据的部门（可多选）"
									value={selectedExtraDepts}
									onChange={(vals) => setSelectedExtraDepts(vals)}
									options={deptSelectOptions}
									style={{ minWidth: 320, flex: 1 }}
								/>
							</div>
						)}
						{dataScopeChoice === "ALL" && (
							<div className="text-xs text-text-secondary">
								包含当前及以后新增的所有部门数据，仅对所选大屏生效；被授权人仍是查看者，不能向他人转授权。
							</div>
						)}
					</div>
				)}
				{batchScopeMode === "SELF_DEPT" && operatorDeptCode && (
					<div className="p-2.5 rounded-lg border border-brand/25 bg-brand/5 flex items-center justify-between gap-2 flex-wrap">
						<div className="flex items-center gap-3 flex-wrap">
							<span className="text-sm font-medium text-text-primary whitespace-nowrap">此屏可看数据</span>
							<label className="inline-flex items-center gap-2 text-sm text-text-primary cursor-pointer">
								<input
									type="checkbox"
									checked={hasSelfDeptOnlyScreen ? true : grantSelfDeptChecked}
									disabled={hasSelfDeptOnlyScreen}
									onChange={(e) => setGrantSelfDeptChecked(e.target.checked)}
									className="cursor-pointer"
								/>
								<span>
									本部门 + <strong className="text-brand">{operatorDeptLabel}</strong> 数据
								</span>
							</label>
						</div>
						<span className="text-xs text-text-secondary">幂等合并已有权限，仅对所选大屏生效</span>
					</div>
				)}
				{batchScopeMode === "SCREEN_ONLY" && (
					<div className="px-3 py-2 rounded-lg border border-border-default bg-surface-secondary/40 text-xs text-text-secondary">
						此操作仅共享大屏查看权；被授权人打开所选大屏时仅可查看各自所属部门的数据。
					</div>
				)}

				{/* Candidate list */}
				<div className="rounded-lg border border-border-default overflow-hidden">
					<div className="grid grid-cols-[40px_1fr_1fr_120px] items-center bg-surface-secondary px-3 py-2 text-sm font-medium text-text-secondary">
						<div>
							<input
								type="checkbox"
								checked={isAllPageSelected}
								onChange={togglePageAll}
								className="cursor-pointer"
							/>
						</div>
						{granteeType === "USER" ? (
							<>
								<div>用户名</div>
								<div>姓名</div>
								<div>所属部门</div>
							</>
						) : (
							<>
								<div>角色ID</div>
								<div>角色名称</div>
								<div>来源</div>
							</>
						)}
					</div>
					{usersLoading || rolesLoading ? (
						<div className="py-6 text-center text-sm text-text-muted">加载中...</div>
					) : pagedItems.length === 0 ? (
						<div className="py-6 text-center text-sm text-text-muted">
							{searchQuery ? "无匹配结果" : "暂无候选对象"}
						</div>
					) : (
						pagedItems.map((item) => {
							const target = toTarget(item);
							const checked = selectedTargets.has(target.key);
							const sourceLabels: Record<string, string> = { builtin: "内置", custom: "自定义", assignment: "分配" };
							return (
								<div
									key={target.key}
									onClick={() => toggleTarget(target)}
									className={`grid grid-cols-[40px_1fr_1fr_120px] items-center border-t border-border-default px-3 py-2 text-sm cursor-pointer ${checked ? "bg-brand/5" : "hover:bg-surface-secondary/50"}`}
								>
									<div>
										<input
											type="checkbox"
											checked={checked}
											onChange={() => toggleTarget(target)}
											onClick={(e) => e.stopPropagation()}
											className="cursor-pointer"
										/>
									</div>
									{granteeType === "USER" ? (
										<>
											<div className="text-text-primary truncate">{(item as PlatformUser).username}</div>
											<div className="text-text-primary truncate">{(item as PlatformUser).displayName || "-"}</div>
											<div className="text-text-secondary truncate">
												{(item as PlatformUser).deptName || (item as PlatformUser).deptCode || "-"}
											</div>
										</>
									) : (
										<>
											<div className="font-medium text-text-primary truncate">{(item as PlatformRole).name}</div>
											<div className="text-text-secondary truncate">{(item as PlatformRole).description || "-"}</div>
											<div className="text-text-secondary truncate">
												{sourceLabels[(item as PlatformRole).source || ""] || (item as PlatformRole).source || "-"}
											</div>
										</>
									)}
								</div>
							);
						})
					)}
				</div>

				{/* Selected target pills */}
				{selectedTargets.size > 0 && (
					<div className="flex flex-wrap gap-1.5 items-center">
						<span className="text-xs text-text-secondary">已选对象：</span>
						{Array.from(selectedTargets.values()).map((t) => (
							<span
								key={t.key}
								className="inline-flex items-center gap-1 px-2 py-0.5 rounded bg-brand/10 text-brand text-xs"
							>
								{t.granteeType === "ROLE" ? "[角色]" : "[用户]"} {t.label}
								<button
									type="button"
									className="border-none bg-transparent text-brand hover:text-error cursor-pointer p-0 leading-none"
									onClick={() => toggleTarget(t)}
								>
									&times;
								</button>
							</span>
						))}
					</div>
				)}

				{selectedTargets.size > 0 && (
					<div className="px-3 py-2 rounded-md border border-brand/25 bg-brand/5 text-xs text-text-primary">
						所选 <strong>{selectedTargets.size}</strong> 个用户/角色在以上{" "}
						<strong>{screens.length}</strong> 块大屏 — <strong>大屏权限：</strong>查看者 ｜{" "}
						<strong>此屏可看数据：</strong>
						{effectiveExtraDeptCodes.some((c) => isAllDeptsGrantToken(c)) ? (
							<strong className="text-brand">全所部门（仅所选大屏生效）</strong>
						) : effectiveExtraDeptLabels.length > 0 ? (
							<span>
								{granteeType === "ROLE" ? "成员本部门" : "本部门"} +{" "}
								<strong className="text-brand">{effectiveExtraDeptLabels.join("、")}</strong>
							</span>
						) : (
							<span>{granteeType === "ROLE" ? "仅成员本部门" : "仅各自本部门"}</span>
						)}
					</div>
				)}

				<div className="flex items-center justify-between flex-wrap gap-2 pt-1">
					<div className="text-sm text-text-muted">
						当前页候选 {totalItems} 条
						{totalPages > 1 && (
							<span className="ml-3 inline-flex items-center gap-1">
								<button
									type="button"
									className="px-2 py-0.5 rounded border border-border-default bg-surface-card text-xs cursor-pointer disabled:opacity-40"
									disabled={safePage <= 1}
									onClick={() => setCurrentPage((p) => Math.max(1, p - 1))}
								>
									上一页
								</button>
								<span className="text-xs text-text-secondary">
									{safePage} / {totalPages}
								</span>
								<button
									type="button"
									className="px-2 py-0.5 rounded border border-border-default bg-surface-card text-xs cursor-pointer disabled:opacity-40"
									disabled={safePage >= totalPages}
									onClick={() => setCurrentPage((p) => Math.min(totalPages, p + 1))}
								>
									下一页
								</button>
							</span>
						)}
					</div>
					<div className="flex items-center gap-2">
						<button
							type="button"
							className="px-3 py-1.5 rounded-md border border-border-default bg-surface-card text-text-primary text-sm cursor-pointer hover:border-brand"
							onClick={onClose}
							disabled={submitting}
						>
							取消
						</button>
						<button
							type="button"
							className="px-3.5 py-1.5 rounded-md border border-brand bg-brand text-white text-sm cursor-pointer hover:opacity-85 disabled:opacity-40 disabled:cursor-not-allowed"
							onClick={handleSubmit}
							disabled={submitting || selectedTargets.size === 0 || screens.length === 0 || customScopeMissingDepts}
						>
							{submitting
								? "批量授权中..."
								: customScopeMissingDepts && selectedTargets.size > 0
									? "请先选择指定部门"
									: `确认批量授权（${screens.length} 屏）`}
						</button>
					</div>
				</div>
			</div>
		</Modal>
	);
}
