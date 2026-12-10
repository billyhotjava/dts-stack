import { zodResolver } from "@hookform/resolvers/zod";
import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { Button, Input as AntInput, Table, Tag, Tooltip } from "antd";
import { Building2, ChevronDown, ChevronRight, FolderTree, Network, Search, Users } from "lucide-react";
import { type ReactNode, useContext, useEffect, useMemo, useState } from "react";
import { type Resolver, useForm } from "react-hook-form";
import { toast } from "sonner";
import { z } from "zod";
import type { KeycloakUser } from "#/keycloak";
import { adminApi } from "@/admin/api/adminApi";
import { AdminSessionContext } from "@/admin/lib/session-context";
import {
	normalizeAdminRole,
	type OrganizationCreatePayload,
	type OrganizationNode,
	type OrganizationUpdatePayload,
} from "@/admin/types";
import { KeycloakGroupService, KeycloakUserService } from "@/api/services/keycloakService";
import { Icon } from "@/components/icon";
import { useUserInfo, useUserToken } from "@/store/userStore";
import { Dialog, DialogContent, DialogDescription, DialogFooter, DialogHeader, DialogTitle } from "@/ui/dialog";
import { Form, FormControl, FormDescription, FormField, FormItem, FormLabel, FormMessage } from "@/ui/form";
import { Input } from "@/ui/input";
import { Select, SelectContent, SelectItem, SelectTrigger, SelectValue } from "@/ui/select";
import { Switch } from "@/ui/switch";
import { Textarea } from "@/ui/textarea";
import { Text } from "@/ui/typography";
import OrgDepartmentRepairDialog from "./org-department-repair-dialog";
import { organizationStats } from "./org-department-repair";
import { isAssignableOrganization } from "./user-department";

const orgFormSchema = z
	.object({
		name: z.string().trim().min(1, "请输入部门名称"),
		shortName: z.preprocess((value) => {
			if (typeof value === "string") {
				const trimmed = value.trim();
				return trimmed.length === 0 ? undefined : trimmed;
			}
			return value ?? undefined;
		}, z.string().max(64, "部门简称不能超过 64 个字符").optional()),
		description: z.preprocess((value) => {
			if (typeof value === "string") {
				const trimmed = value.trim();
				return trimmed.length === 0 ? undefined : trimmed;
			}
			return value ?? undefined;
		}, z.string().max(2000, "部门说明过长").optional()),
		parentId: z.number().int().positive().nullable().optional(),
		isRoot: z.boolean().optional().default(false),
	})
	.superRefine((values, ctx) => {
		const parentProvided = values.parentId != null;
		const rootFlag = Boolean(values.isRoot);
		if (rootFlag && parentProvided) {
			ctx.addIssue({
				code: z.ZodIssueCode.custom,
				message: "ROOT 节点不能指定上级部门",
				path: ["parentId"],
			});
		}
		if (!rootFlag && !parentProvided) {
			ctx.addIssue({
				code: z.ZodIssueCode.custom,
				message: "请选择上级部门",
				path: ["parentId"],
			});
		}
	});

type OrgFormValues = z.infer<typeof orgFormSchema>;
type FlattenedOrganization = OrganizationNode & { level: number; path: string[] };

interface FormState {
	open: boolean;
	mode: "create" | "edit";
	parentId: number | null;
	target: FlattenedOrganization | null;
}

interface ParentOption {
	value: string;
	label: string;
	disabled?: boolean;
}

export default function OrgManagementView() {
	const queryClient = useQueryClient();
	const adminSession = useContext(AdminSessionContext);
	const { username, roles } = useUserInfo();
	const { accessToken } = useUserToken();
	const actor = username?.trim();
	const isSystemAdmin = adminSession
		? adminSession.role === "SYSADMIN" && adminSession.username === actor
		: roles?.some((role) => normalizeAdminRole(typeof role === "string" ? role : role.code) === "SYSADMIN");
	const repairActor = accessToken && isSystemAdmin && actor ? actor : null;
	const { data: tree = [], isLoading } = useQuery<OrganizationNode[]>({
		queryKey: ["admin", "organizations"],
		queryFn: () => adminApi.getOrganizations(),
		refetchOnWindowFocus: true,
		refetchInterval: 60000,
	});
	const [search, setSearch] = useState("");
	const [selectedId, setSelectedId] = useState<number | null>(null);
	const [syncDialogOpen, setSyncDialogOpen] = useState(false);
	const [repairDialogActor, setRepairDialogActor] = useState<string | null>(null);
	const [completedRepairId, setCompletedRepairId] = useState<string | null>(null);
	const [memberKeyword, setMemberKeyword] = useState("");
	useEffect(() => {
		setRepairDialogActor((current) => (current === repairActor ? current : null));
	}, [repairActor]);
	const [formState, setFormState] = useState<FormState>({
		open: false,
		mode: "create",
		parentId: null,
		target: null,
	});
	const [deleteState, setDeleteState] = useState<{ open: boolean; target: FlattenedOrganization | null }>({
		open: false,
		target: null,
	});
	const flattened = useMemo(() => flattenTree(tree), [tree]);
	const filteredTree = useMemo(() => {
		if (!search.trim()) return tree;
		const keyword = search.trim().toLowerCase();
		return filterTree(tree, keyword);
	}, [search, tree]);

	const rootNode = useMemo(() => flattened.find((node) => node.isRoot) ?? null, [flattened]);
	const rootNodeName = rootNode?.name ?? "";
	const rootExists = useMemo(() => rootNode != null, [rootNode]);

	const stats = useMemo(() => organizationStats(tree), [tree]);

	const selected = useMemo(() => {
		if (!selectedId) return null;
		return flattened.find((item) => item.id === selectedId) ?? null;
	}, [flattened, selectedId]);

	// Group members for the selected organization (by Keycloak group id)
	const [members, setMembers] = useState<Array<{ username: string; fullName?: string }>>([]);
	const [membersLoading, setMembersLoading] = useState(false);
	// biome-ignore lint/correctness/useExhaustiveDependencies: A repair can change members without changing the selected group.
	useEffect(() => {
		let cancelled = false;
		async function loadMembers() {
			if (!selected?.keycloakGroupId) {
				if (!cancelled) setMembers([]);
				return;
			}
			setMembersLoading(true);
			try {
				const list = await KeycloakGroupService.getGroupMembers(selected.keycloakGroupId);
				// Load all users once to enrich with full names
				let allUsers: KeycloakUser[] = [];
				try {
					allUsers = await KeycloakUserService.getAllUsers({ first: 0, max: 1000, includeGroups: true });
				} catch (e) {
					console.warn("load all users failed", e);
				}
				const byUsername = new Map<string, KeycloakUser>();
				allUsers.forEach((u) => {
					const key = (u.username || u.id || "").toString();
					if (key) byUsername.set(key, u);
				});

				// 员工列表只展示可用账号：MDM 新建的账号默认禁用，需管理员核对后启用，
				// 在部门预览里混着展示会让人误以为已经生效。
				const isAccountActive = (u?: KeycloakUser) => u?.enabled !== false;

				let result: Array<{ username: string; fullName?: string }> = [];
				if (Array.isArray(list) && list.length > 0) {
					result = list
						.map((uname) => {
							const u = byUsername.get(uname);
							return {
								username: uname,
								fullName: (u?.fullName || u?.firstName || u?.lastName || u?.attributes?.fullName?.[0]) as
									| string
									| undefined,
								active: isAccountActive(u),
							};
						})
						.filter((x) => x.username && x.active)
						.map(({ username, fullName }) => ({ username, fullName }));
				} else {
					// Fallback: dev store may return empty; derive by scanning users
					try {
						const normalizedPath = (selected.groupPath || "").startsWith("/")
							? selected.groupPath!
							: `/${selected.groupPath || ""}`;
						const orgIdText = String(selected.id);
						const matched = allUsers.filter((u) => {
							if (!isAccountActive(u)) return false;
							const groups = Array.isArray(u.groups)
								? u.groups.map((p: string) => (p && p.startsWith("/") ? p : `/${p}`))
								: [];
							const inGroup = groups.includes(normalizedPath);
							if (inGroup) return true;
							const deptCode = (u.attributes?.dept_code?.[0] || "").toString().trim();
							return deptCode && deptCode === orgIdText;
						});
						result = matched.map((u) => ({
							username: u.username || (u.id as string),
							fullName: (u.fullName || u.firstName || u.lastName || u.attributes?.fullName?.[0]) as string | undefined,
						}));
					} catch (scanErr) {
						console.warn("fallback scan users failed", scanErr);
					}
				}
				if (!cancelled) setMembers(result || []);
			} catch (e) {
				console.warn("Failed to load group members", e);
				if (!cancelled) setMembers([]);
			} finally {
				if (!cancelled) setMembersLoading(false);
			}
		}
		loadMembers();
		return () => {
			cancelled = true;
		};
	}, [selected?.keycloakGroupId, selected?.groupPath, selected?.id, completedRepairId]);

	const visibleMembers = useMemo(() => {
		const keyword = memberKeyword.trim().toLowerCase();
		if (!keyword) return members;
		return members.filter(
			(m) => m.username.toLowerCase().includes(keyword) || (m.fullName ?? "").toLowerCase().includes(keyword),
		);
	}, [memberKeyword, members]);

	const createMutation = useMutation({
		mutationFn: (payload: OrganizationCreatePayload) => adminApi.createOrganization(payload),
		onSuccess: (tree) => {
			queryClient.setQueryData(["admin", "organizations"], tree);
		},
		onError: (error: unknown) => {
			console.error(error);
			toast.error(error instanceof Error ? error.message : "创建部门失败");
		},
	});
	const updateMutation = useMutation({
		mutationFn: ({ id, payload }: { id: number; payload: OrganizationUpdatePayload }) =>
			adminApi.updateOrganization(id, payload),
		onSuccess: (tree) => {
			queryClient.setQueryData(["admin", "organizations"], tree);
		},
		onError: (error: unknown) => {
			console.error(error);
			toast.error(error instanceof Error ? error.message : "更新部门失败");
		},
	});
	const deleteMutation = useMutation({
		mutationFn: (id: number) => adminApi.deleteOrganization(id),
		onSuccess: (tree) => {
			queryClient.setQueryData(["admin", "organizations"], tree);
		},
		onError: (error: unknown) => {
			console.error(error);
			toast.error(error instanceof Error ? error.message : "删除部门失败");
		},
	});
	const syncMutation = useMutation({
		mutationFn: () => adminApi.syncOrganizations(),
		onSuccess: (tree) => {
			queryClient.setQueryData(["admin", "organizations"], tree);
			setSelectedId(null);
			toast.success("已从院端同步组织机构，列表已更新");
		},
		onError: (error: unknown) => {
			console.error(error);
			toast.error(error instanceof Error ? error.message : "同步组织数据失败");
		},
	});

	const refreshOrganizations = async () => {
		await queryClient.invalidateQueries({ queryKey: ["admin", "organizations"] });
	};

	const formLoading = createMutation.isPending || updateMutation.isPending;

	const openCreateRoot = () => {
		if (rootExists) {
			toast.error("仅允许存在一个根部门");
			return;
		}
		setFormState({ open: true, mode: "create", parentId: null, target: null });
	};

	const openCreateChild = () => {
		if (!selected) return;
		setFormState({ open: true, mode: "create", parentId: selected.id, target: selected });
	};

	const openEdit = () => {
		if (!selected) return;
		setFormState({ open: true, mode: "edit", parentId: selected.parentId ?? null, target: selected });
	};

	const openDelete = () => {
		if (!selected) return;
		setDeleteState({ open: true, target: selected });
	};
	const openSyncDialog = () => setSyncDialogOpen(true);
	const closeSyncDialog = () => {
		if (!syncMutation.isPending) {
			setSyncDialogOpen(false);
		}
	};

	const closeForm = () => setFormState({ open: false, mode: "create", parentId: null, target: null });
	const closeDelete = () => setDeleteState({ open: false, target: null });

	const handleSubmitForm = async (values: OrgFormValues) => {
		const rootFlag = Boolean(values.isRoot);
		const parentId = rootFlag ? null : values.parentId ?? null;
		if (formState.mode === "create") {
			if (rootFlag && rootExists) {
				toast.error("仅允许存在一个 ROOT 节点");
				return;
			}
			const payload: OrganizationCreatePayload = {
				name: values.name,
				shortName: values.shortName ?? null,
				description: values.description,
				parentId,
				isRoot: rootFlag,
			};
			try {
				await createMutation.mutateAsync(payload);
				closeForm();
				setSelectedId(parentId);
				await refreshOrganizations();
				toast.success("部门已创建，并已同步到 Keycloak");
			} catch (error) {
				console.error(error);
			}
			return;
		}

		if (formState.mode === "edit" && formState.target) {
			const payload: OrganizationUpdatePayload = {
				name: values.name,
				shortName: values.shortName ?? null,
				description: values.description,
				parentId,
				isRoot: values.isRoot,
			};
			try {
				await updateMutation.mutateAsync({ id: formState.target.id, payload });
				closeForm();
				await refreshOrganizations();
				toast.success("部门信息已更新，并已同步到 Keycloak");
			} catch (error) {
				console.error(error);
			}
		}
	};

	const handleConfirmDelete = async () => {
		const target = deleteState.target;
		if (!target) return;
		try {
			await deleteMutation.mutateAsync(target.id);
			closeDelete();
			setSelectedId((current) => {
				if (current === target.id) {
					return target.parentId ?? null;
				}
				return current;
			});
			await refreshOrganizations();
			toast.success("部门已删除，并已同步到 Keycloak");
		} catch (error) {
			console.error(error);
		}
	};

	const handleConfirmSync = async () => {
		try {
			await syncMutation.mutateAsync();
			closeSyncDialog();
		} catch (error) {
			console.error(error);
		}
	};

	const rootSelectionAllowed = useMemo(() => {
		if (!rootExists) {
			return true;
		}
		if (formState.mode === "edit" && formState.target?.isRoot) {
			return true;
		}
		return false;
	}, [formState.mode, formState.target?.isRoot, rootExists]);

	const rootToggleMessage = useMemo(() => {
		if (rootSelectionAllowed) {
			return undefined;
		}
		if (rootNodeName) {
			return `ROOT 节点已由 ${rootNodeName} 占用`;
		}
		return "仅允许存在一个 ROOT 节点";
	}, [rootSelectionAllowed, rootNodeName]);

	const editingNode = formState.mode === "edit" ? formState.target : null;
	const initialValues: OrgFormValues = editingNode
		? {
				name: editingNode.name,
				shortName: editingNode.shortName ?? "",
				description: editingNode.description ?? "",
				parentId: editingNode.parentId ?? null,
				isRoot: Boolean(editingNode.isRoot),
			}
		: {
				name: "",
				shortName: "",
				description: "",
				parentId: formState.parentId ?? null,
				isRoot: formState.parentId == null ? !rootExists : false,
			};

	const disabledParentIds = useMemo(() => {
		if (formState.mode !== "edit" || !formState.target) {
			return new Set<number>();
		}
		const ids = new Set<number>([formState.target.id]);
		for (const id of collectDescendantIds(formState.target)) {
			ids.add(id);
		}
		return ids;
	}, [formState]);

	const parentOptions = useMemo(() => {
		return flattened.map((node) => {
			const indentPrefix = node.level > 1 ? `${"--".repeat(node.level - 1)} ` : "";
			const label = `${indentPrefix}${node.name}`;
			return {
				value: node.id.toString(),
				label,
				disabled: disabledParentIds.has(node.id),
			};
		});
	}, [disabledParentIds, flattened]);

	return (
		<div className="space-y-4">
			<div className="flex items-center justify-center gap-2 rounded-md border border-dashed border-red-200 bg-red-50 px-4 py-3 text-center text-sm font-medium text-red-700 dark:border-red-900 dark:bg-red-950/40 dark:text-red-200">
				<Icon icon="mdi:star" className="h-5 w-5 text-red-500" />
				<span className="text-center">非密模块禁止处理涉密数据</span>
			</div>

			<section className="rounded-xl border border-border bg-card px-5 py-4 shadow-sm">
				<div className="flex flex-wrap items-start justify-between gap-4">
					<div className="flex items-start gap-3">
						<div className="flex h-10 w-10 items-center justify-center rounded-lg bg-primary/10 text-primary">
							<Building2 size={20} />
						</div>
						<div>
							<h2 className="text-lg font-semibold leading-tight">部门管理</h2>
							<p className="mt-1 text-sm text-muted-foreground">
								维护组织机构及对应的 Keycloak 部门组，查看部门成员，检查人员部门是否一致。
							</p>
						</div>
					</div>
					<div className="flex flex-wrap items-center gap-2">
						{repairActor ? <Button onClick={() => setRepairDialogActor(repairActor)}>检查人员部门</Button> : null}
						<Button onClick={openSyncDialog} disabled={syncMutation.isPending}>
							{syncMutation.isPending ? "同步中…" : "同步院端数据"}
						</Button>
						<Tooltip title={rootExists ? "已有根组织，请选中部门后创建下级" : undefined}>
							<Button type="primary" onClick={openCreateRoot} disabled={rootExists}>
								创建部门
							</Button>
						</Tooltip>
					</div>
				</div>
				<div className="mt-4 grid grid-cols-2 gap-3 md:grid-cols-4">
					<StatTile label="部门总数" value={stats.total} />
					<StatTile label="停用部门" value={stats.disabled} />
					<StatTile
						label="缺部门编码"
						value={stats.missingCode}
						hint="缺编码的部门暂用组织 ID 作为部门编码"
						warn={stats.missingCode > 0}
					/>
					<StatTile
						label="未关联 Keycloak 组"
						value={stats.missingGroup}
						hint="可通过“同步院端数据”把组织树同步到 Keycloak"
						warn={stats.missingGroup > 0}
					/>
				</div>
			</section>

			<div className="grid gap-4 xl:grid-cols-[380px_minmax(0,1fr)]">
				<section className="flex flex-col rounded-xl border border-border bg-card shadow-sm">
					<div className="space-y-3 border-b border-border px-4 py-3">
						<div className="flex items-center justify-between">
							<div className="flex items-center gap-2 text-sm font-semibold">
								<FolderTree size={16} className="text-muted-foreground" />
								组织结构
							</div>
							<span className="text-xs text-muted-foreground">共 {stats.total} 个</span>
						</div>
						<AntInput
							allowClear
							prefix={<Search size={14} className="text-muted-foreground" />}
							placeholder="搜索部门名称、简称、编码或组路径"
							value={search}
							onChange={(event) => setSearch(event.target.value)}
						/>
					</div>
					<div className="overflow-auto px-2 py-2" style={{ height: 600 }}>
						{isLoading ? (
							<Text variant="body3" className="p-4 text-muted-foreground">
								加载中...
							</Text>
						) : filteredTree.length === 0 ? (
							<Text variant="body3" className="p-4 text-muted-foreground">
								未找到匹配的部门。
							</Text>
						) : (
							<OrganizationTree
								tree={filteredTree}
								onSelect={setSelectedId}
								selectedId={selectedId}
								expandAll={Boolean(search.trim())}
							/>
						)}
					</div>
				</section>

				<div className="space-y-4">
					<section className="rounded-xl border border-border bg-card shadow-sm">
						<div className="flex flex-wrap items-center justify-between gap-3 border-b border-border px-5 py-3">
							<div className="flex min-w-0 items-center gap-2">
								<span className="truncate text-base font-semibold">{selected ? selected.name : "部门详情"}</span>
								{selected?.isRoot ? <Tag color="blue">根组织</Tag> : null}
								{selected && !selected.isRoot && !isAssignableOrganization(selected) ? <Tag>已停用</Tag> : null}
							</div>
							<div className="flex flex-wrap gap-2">
								<Button size="small" onClick={openCreateChild} disabled={!selected}>
									创建下级
								</Button>
								<Button size="small" onClick={openEdit} disabled={!selected}>
									编辑
								</Button>
								<Button size="small" danger onClick={openDelete} disabled={!selected || deleteMutation.isPending}>
									删除
								</Button>
							</div>
						</div>
						{selected ? (
							<div className="space-y-4 px-5 py-4">
								<dl className="grid gap-x-6 gap-y-3 text-sm sm:grid-cols-2">
									<DetailItem label="部门简称">
										{selected.shortName ? (
											<span>{selected.shortName}</span>
										) : (
											<span className="text-muted-foreground">未设置（默认显示部门全称）</span>
										)}
									</DetailItem>
									<DetailItem label="部门编码">
										{selected.deptCode ? (
											<span className="font-mono">{selected.deptCode}</span>
										) : (
											<span className="text-amber-600">未设置（暂用组织 ID {selected.id}）</span>
										)}
									</DetailItem>
									<DetailItem label="组织 ID">
										<span className="font-mono">{selected.id}</span>
									</DetailItem>
									<DetailItem label="上级部门">{selected.path.slice(0, -1).join(" / ") || "无（一级部门）"}</DetailItem>
									<DetailItem label="节点类型">{selected.isRoot ? "根组织（全局公开）" : "普通部门"}</DetailItem>
									<DetailItem label="状态">
										{selected.isRoot ? "-" : isAssignableOrganization(selected) ? "启用" : "停用（不能分配人员）"}
									</DetailItem>
									<DetailItem label="下级部门">{selected.children?.length ?? 0} 个</DetailItem>
									<DetailItem label="Keycloak 组 ID">
										{selected.keycloakGroupId ? (
											<span className="break-all font-mono text-xs">{selected.keycloakGroupId}</span>
										) : (
											<span className="text-amber-600">未关联</span>
										)}
									</DetailItem>
									<DetailItem label="组路径">
										<span className="break-all">{selected.groupPath ?? "-"}</span>
									</DetailItem>
								</dl>
								{selected.description ? (
									<div className="rounded-lg bg-muted/40 px-4 py-3 text-sm text-muted-foreground">
										{selected.description}
									</div>
								) : null}
							</div>
						) : (
							<EmptyHint icon={<Network size={28} />} text="从左侧组织结构中选择一个部门，查看详情和成员。" />
						)}
					</section>

					<section className="rounded-xl border border-border bg-card shadow-sm">
						<div className="flex flex-wrap items-center justify-between gap-3 border-b border-border px-5 py-3">
							<div className="flex items-center gap-2 text-base font-semibold">
								<Users size={16} className="text-muted-foreground" />
								部门成员
								{selected ? <Tag className="ml-1">{members.length}</Tag> : null}
							</div>
							{selected && members.length > 0 ? (
								<AntInput
									allowClear
									size="small"
									prefix={<Search size={12} className="text-muted-foreground" />}
									placeholder="按账号或姓名筛选"
									value={memberKeyword}
									onChange={(event) => setMemberKeyword(event.target.value)}
									style={{ width: 220 }}
								/>
							) : null}
						</div>
						{!selected ? (
							<EmptyHint icon={<Users size={28} />} text="选择部门后显示该部门 Keycloak 组中的可用账号。" />
						) : (
							<div className="px-5 py-3">
								<Table<{ username: string; fullName?: string }>
									size="small"
									rowKey="username"
									loading={membersLoading}
									dataSource={visibleMembers}
									locale={{ emptyText: "暂无成员" }}
									pagination={visibleMembers.length > 10 ? { pageSize: 10, showSizeChanger: false } : false}
									columns={[
										{
											title: "#",
											key: "index",
											width: 56,
											render: (_value, _record, index) => <span className="text-muted-foreground">{index + 1}</span>,
										},
										{ title: "账号", dataIndex: "username", ellipsis: true },
										{
											title: "姓名",
											dataIndex: "fullName",
											ellipsis: true,
											render: (value?: string) => value || "-",
										},
									]}
								/>
								<p className="mt-2 text-xs text-muted-foreground">
									成员按 Keycloak 部门组读取，停用账号不显示。
									{repairActor ? "与用户管理中的所属部门对不上时，可用“检查人员部门”修复。" : null}
								</p>
							</div>
						)}
					</section>
				</div>
			</div>

			<OrganizationFormDialog
				open={formState.open}
				mode={formState.mode}
				loading={formLoading}
				initialValues={initialValues}
				parentOptions={parentOptions}
				rootSelectionAllowed={rootSelectionAllowed}
				rootToggleMessage={rootToggleMessage}
				onSubmit={handleSubmitForm}
				onClose={closeForm}
			/>

			<ConfirmDeleteDialog
				open={deleteState.open}
				name={deleteState.target?.name}
				childCount={deleteState.target?.children?.length ?? 0}
				loading={deleteMutation.isPending}
				onCancel={closeDelete}
				onConfirm={handleConfirmDelete}
			/>

			{repairActor && repairDialogActor === repairActor ? (
				<OrgDepartmentRepairDialog
					key={repairActor}
					actor={repairActor}
					onClose={() => setRepairDialogActor(null)}
					onRepairComplete={setCompletedRepairId}
				/>
			) : null}

			<Dialog open={syncDialogOpen} onOpenChange={(val) => (val ? openSyncDialog() : closeSyncDialog())}>
				<DialogContent className="max-w-[480px]">
					<DialogHeader>
						<DialogTitle>同步院端组织数据</DialogTitle>
						<DialogDescription>请求院端推送最新组织机构，并把本地组织树同步到 Keycloak。</DialogDescription>
					</DialogHeader>
					<div className="space-y-2 text-sm text-muted-foreground">
						<p className="text-foreground">
							执行后本地组织、Keycloak 群组映射可能发生变化，请确认已经备份或在测试环境操作。
						</p>
						<ul className="list-disc space-y-1 pl-5">
							<li>院端数据为异步推送，到达后才会更新本地组织数据</li>
							<li>期间成员列表可能出现短暂变动</li>
							<li>建议在低峰期执行，避免影响正在进行的审批</li>
						</ul>
					</div>
					<DialogFooter className="justify-end gap-2">
						<Button type="text" onClick={closeSyncDialog} disabled={syncMutation.isPending}>
							取消
						</Button>
						<Button danger type="primary" onClick={handleConfirmSync} disabled={syncMutation.isPending}>
							{syncMutation.isPending ? "同步中…" : "确认同步"}
						</Button>
					</DialogFooter>
				</DialogContent>
			</Dialog>
		</div>
	);
}

function StatTile({ label, value, hint, warn }: { label: string; value: number; hint?: string; warn?: boolean }) {
	return (
		<div className="rounded-lg border border-border bg-background px-4 py-3" title={hint}>
			<div className="text-xs text-muted-foreground">{label}</div>
			<div className={`mt-1 text-2xl font-semibold tabular-nums ${warn ? "text-amber-600" : "text-foreground"}`}>
				{value}
			</div>
		</div>
	);
}

function DetailItem({ label, children }: { label: string; children: ReactNode }) {
	return (
		<div className="min-w-0">
			<dt className="text-xs text-muted-foreground">{label}</dt>
			<dd className="mt-0.5 text-foreground">{children}</dd>
		</div>
	);
}

function EmptyHint({ icon, text }: { icon: ReactNode; text: string }) {
	return (
		<div className="flex flex-col items-center justify-center gap-2 px-5 py-10 text-center text-sm text-muted-foreground">
			<span className="text-muted-foreground/60">{icon}</span>
			{text}
		</div>
	);
}

function flattenTree(
	tree: OrganizationNode[],
	level = 1,
	parentPath: string[] = [],
): FlattenedOrganization[] {
	const result: FlattenedOrganization[] = [];
	for (const node of tree) {
		const path = [...parentPath, node.name];
		const enriched: FlattenedOrganization = { ...node, level, path };
		result.push(enriched);
		if (node.children?.length) {
			result.push(...flattenTree(node.children, level + 1, path));
		}
	}
	return result;
}

function collectDescendantIds(node?: OrganizationNode | null): number[] {
	if (!node?.children?.length) {
		return [];
	}
	const ids: number[] = [];
	for (const child of node.children) {
		ids.push(child.id);
		ids.push(...collectDescendantIds(child));
	}
	return ids;
}

function filterTree(tree: OrganizationNode[], keyword: string): OrganizationNode[] {
	const includesKeyword = (value?: string | null) => (value ? value.toLowerCase().includes(keyword) : false);
	const matchNode = (node: OrganizationNode): OrganizationNode | null => {
		const hit =
			includesKeyword(node.name) ||
			includesKeyword(node.shortName) ||
			includesKeyword(node.deptCode) ||
			includesKeyword(node.description) ||
			includesKeyword(node.id ? String(node.id) : undefined) ||
			includesKeyword(node.groupPath) ||
			includesKeyword(node.keycloakGroupId);
		const children = node.children?.map(matchNode).filter((item): item is OrganizationNode => Boolean(item)) ?? [];
		if (hit || children.length > 0) {
			return { ...node, children };
		}
		return null;
	};
	return tree.map(matchNode).filter((item): item is OrganizationNode => Boolean(item));
}

interface TreeProps {
	tree: OrganizationNode[];
	onSelect: (id: number) => void;
	selectedId: number | null;
	expandAll: boolean;
	depth?: number;
}

/** 组织树：默认展开前两层，搜索时全部展开以便看到命中的下级。 */
function OrganizationTree({ tree, onSelect, selectedId, expandAll, depth = 0 }: TreeProps) {
	const [openState, setOpenState] = useState<Record<number, boolean>>({});
	return (
		<ul className="space-y-0.5">
			{tree.map((node) => {
				const isActive = selectedId === node.id;
				const hasChildren = Boolean(node.children?.length);
				const isOpen = expandAll || (openState[node.id] ?? depth < 1);
				const disabled = !node.isRoot && !isAssignableOrganization(node);
				return (
					<li key={node.id}>
						<div
							className={`flex items-center gap-1 rounded-md pr-2 text-sm transition ${
								isActive ? "bg-primary/10 text-primary" : "hover:bg-muted"
							}`}
							style={{ paddingLeft: depth * 16 + 4 }}
						>
							<button
								type="button"
								aria-label={isOpen ? "收起" : "展开"}
								className={`flex h-6 w-6 shrink-0 items-center justify-center rounded text-muted-foreground ${
									hasChildren ? "hover:bg-muted-foreground/10" : "invisible"
								}`}
								onClick={() => setOpenState((prev) => ({ ...prev, [node.id]: !isOpen }))}
							>
								{isOpen ? <ChevronDown size={14} /> : <ChevronRight size={14} />}
							</button>
							<button
								type="button"
								onClick={() => onSelect(node.id)}
								className="flex min-w-0 flex-1 items-center gap-2 py-1.5 text-left"
								title={node.description || undefined}
							>
								<span
									className={`truncate ${isActive ? "font-semibold" : ""} ${disabled ? "text-muted-foreground line-through" : ""}`}
								>
									{node.name}
								</span>
								{node.shortName && node.shortName.trim() && node.shortName.trim() !== node.name.trim() ? (
									<Tag color="blue" className="m-0 shrink-0 text-[11px] leading-4">
										{node.shortName.trim()}
									</Tag>
								) : null}
								{hasChildren ? (
									<span className="shrink-0 rounded bg-muted px-1.5 text-[11px] text-muted-foreground">
										{node.children?.length}
									</span>
								) : null}
								<span className="ml-auto flex shrink-0 items-center gap-1">
									{disabled ? <Tag className="m-0 text-[11px] leading-4">停用</Tag> : null}
									{node.isRoot ? null : node.deptCode ? (
										<span className="font-mono text-[11px] text-muted-foreground">{node.deptCode}</span>
									) : (
										<Tooltip title="未设置部门编码，暂用组织 ID">
											<Tag color="warning" className="m-0 text-[11px] leading-4">
												缺编码
											</Tag>
										</Tooltip>
									)}
								</span>
							</button>
						</div>
						{hasChildren && isOpen ? (
							<OrganizationTree
								tree={node.children ?? []}
								onSelect={onSelect}
								selectedId={selectedId}
								expandAll={expandAll}
								depth={depth + 1}
							/>
						) : null}
					</li>
				);
			})}
		</ul>
	);
}

interface OrganizationFormDialogProps {
	open: boolean;
	mode: "create" | "edit";
	loading?: boolean;
	initialValues: OrgFormValues;
	parentOptions: ParentOption[];
	rootSelectionAllowed: boolean;
	rootToggleMessage?: string;
	onSubmit: (values: OrgFormValues) => Promise<void>;
	onClose: () => void;
}

function OrganizationFormDialog({
	open,
	mode,
	loading,
	initialValues,
	parentOptions,
	rootSelectionAllowed,
	rootToggleMessage,
	onSubmit,
	onClose,
}: OrganizationFormDialogProps) {
	const form = useForm<OrgFormValues, any, OrgFormValues>({
		resolver: zodResolver(orgFormSchema) as Resolver<OrgFormValues>,
		defaultValues: initialValues,
	});

	useEffect(() => {
		if (open) {
			form.reset(initialValues);
		}
	}, [form, initialValues, open]);

	const handleOpenChange = (value: boolean) => {
		if (!value && !loading) {
			onClose();
		}
	};

	const handleSubmit = form.handleSubmit(async (values: OrgFormValues) => {
		await onSubmit(values);
	});

	const title = mode === "create" ? "创建部门" : "编辑部门";
	const submitText = mode === "create" ? "创建" : "保存";
	const isRootValue = form.watch("isRoot");

	useEffect(() => {
		if (open && !rootSelectionAllowed && form.getValues("isRoot")) {
			form.setValue("isRoot", false, { shouldValidate: false, shouldDirty: false });
		}
	}, [form, open, rootSelectionAllowed]);

	return (
		<Dialog open={open} onOpenChange={handleOpenChange}>
			<DialogContent className="min-w-[420px] max-w-[520px]">
				<DialogHeader>
					<DialogTitle>{title}</DialogTitle>
					<DialogDescription>提交后会立即保存并同步至 Keycloak。</DialogDescription>
				</DialogHeader>
				<div className="mt-4 flex items-center justify-center gap-2 rounded-md border border-dashed border-red-200 bg-red-50 px-4 py-3 text-center text-sm font-medium text-red-700 dark:border-red-900 dark:bg-red-950/40 dark:text-red-200">
					<Icon icon="mdi:star" className="h-5 w-5 text-red-500" />
					<span className="text-center">非密模块禁止处理涉密数据</span>
				</div>
				<Form {...form}>
					<form onSubmit={handleSubmit} className="space-y-4">
						<FormField
							control={form.control}
							name="name"
							render={({ field }) => (
								<FormItem>
									<FormLabel>部门名称</FormLabel>
									<FormControl>
										<Input placeholder="请输入部门名称" {...field} />
									</FormControl>
									<FormMessage />
								</FormItem>
							)}
						/>
						<FormField
							control={form.control}
							name="shortName"
							render={({ field }) => (
								<FormItem>
									<FormLabel>部门简称</FormLabel>
									<FormControl>
										<Input placeholder="可选，用于大屏图表、表格与筛选器展示（建议 2-8 字）" {...field} value={field.value ?? ""} />
									</FormControl>
									<FormDescription>留空则默认显示部门全称；院端同步不会覆盖已维护的简称。</FormDescription>
									<FormMessage />
								</FormItem>
							)}
						/>
						<FormField
							control={form.control}
							name="isRoot"
							render={({ field }) => (
								<FormItem className="flex items-start justify-between space-x-4 rounded-md border border-border/60 p-3">
									<div className="space-y-1">
										<FormLabel className="text-sm font-medium">标记为 ROOT 节点</FormLabel>
										<FormDescription>
											{rootSelectionAllowed
												? "ROOT 节点代表全局公开的组织，数据集归属此节点时所有用户均可访问。"
												: rootToggleMessage ?? "已有 ROOT 节点，其他部门不可标记为 ROOT。"}
										</FormDescription>
									</div>
									<FormControl>
										<Switch
											checked={Boolean(field.value)}
											disabled={!rootSelectionAllowed}
											title={
												rootSelectionAllowed
													? undefined
													: rootToggleMessage ?? "已有 ROOT 节点，其他部门不可标记为 ROOT。"
											}
											onCheckedChange={(checked) => {
												if (!rootSelectionAllowed) {
													return;
												}
												field.onChange(checked);
												if (checked) {
													form.setValue("parentId", null, { shouldValidate: true });
												}
											}}
										/>
									</FormControl>
								</FormItem>
							)}
						/>
						<FormField
							control={form.control}
							name="parentId"
							render={({ field }) => {
								const value = field.value == null ? "root" : String(field.value);
								return (
									<FormItem>
										<FormLabel>上级部门</FormLabel>
										<FormControl>
											<Select
												disabled={Boolean(isRootValue)}
												onValueChange={(next) => field.onChange(next === "root" ? null : Number(next))}
												value={value}
											>
												<SelectTrigger className="w-full justify-between" disabled={Boolean(isRootValue)}>
													<SelectValue placeholder="请选择上级部门" />
												</SelectTrigger>
												<SelectContent>
													<SelectItem value="root">无（一级部门）</SelectItem>
													{parentOptions.map((option) => (
														<SelectItem key={option.value} value={option.value} disabled={option.disabled}>
															{option.label}
														</SelectItem>
													))}
												</SelectContent>
											</Select>
										</FormControl>
										<FormDescription>{Boolean(isRootValue) ? "ROOT 节点不能指定上级部门" : "请选择该部门的父级组织"}</FormDescription>
										<FormMessage />
									</FormItem>
								);
							}}
						/>
						<FormField
							control={form.control}
							name="description"
							render={({ field }) => (
								<FormItem>
									<FormLabel>部门说明</FormLabel>
									<FormControl>
										<Textarea placeholder="可选，描述部门职责、范围等信息" rows={3} {...field} />
									</FormControl>
									<FormMessage />
								</FormItem>
							)}
						/>
						<DialogFooter>
							<Button htmlType="button" type="default" onClick={onClose} disabled={loading}>
								取消
							</Button>
							<Button htmlType="submit" type="primary" disabled={loading}>
								{loading ? `${submitText}中...` : submitText}
							</Button>
						</DialogFooter>
					</form>
				</Form>
			</DialogContent>
		</Dialog>
	);
}

interface ConfirmDeleteDialogProps {
	open: boolean;
	name?: string;
	childCount?: number;
	loading?: boolean;
	onCancel: () => void;
	onConfirm: () => void;
}

function ConfirmDeleteDialog({ open, name, childCount = 0, loading, onCancel, onConfirm }: ConfirmDeleteDialogProps) {
	const handleOpenChange = (value: boolean) => {
		if (!value && !loading) {
			onCancel();
		}
	};

	return (
		<Dialog open={open} onOpenChange={handleOpenChange}>
			<DialogContent className="min-w-[420px] max-w-[480px]">
				<DialogHeader>
					<DialogTitle>确认删除部门</DialogTitle>
					<DialogDescription>删除后会立即同步至 Keycloak，请谨慎操作。</DialogDescription>
				</DialogHeader>
				<div className="space-y-3 py-2 text-sm">
					<p>
						即将删除：<span className="font-medium text-foreground">{name ?? "未命名部门"}</span>
					</p>
					{childCount > 0 ? (
						<p className="text-xs text-destructive/80">
							该部门包含 {childCount} 个下级部门，删除后将同时移除所有下级节点。
						</p>
					) : null}
				</div>
				<DialogFooter>
					<Button type="default" onClick={onCancel} disabled={loading}>
						取消
					</Button>
					<Button danger type="primary" onClick={onConfirm} disabled={loading}>
						{loading ? "删除中..." : "确认删除"}
					</Button>
				</DialogFooter>
			</DialogContent>
		</Dialog>
	);
}
