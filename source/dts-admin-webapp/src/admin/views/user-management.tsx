import { Button, Popconfirm, Select, Table } from "antd";
import type { ColumnsType } from "antd/es/table";
import { useCallback, useEffect, useMemo, useState } from "react";
import { useQuery, useQueryClient } from "@tanstack/react-query";
import type { KeycloakUser } from "#/keycloak";
import { adminApi } from "@/admin/api/adminApi";
import { KeycloakUserService } from "@/api/services/keycloakService";
import { Icon } from "@/components/icon";
import { Badge } from "@/ui/badge";
import { Card, CardContent, CardHeader, CardTitle } from "@/ui/card";
import { Input } from "@/ui/input";
import { Text } from "@/ui/typography";
import { Tooltip, TooltipContent, TooltipProvider, TooltipTrigger } from "@/ui/tooltip";
import { toast } from "sonner";
import { useRouter } from "@/routes/hooks";
import UserModal from "./user-management.modal";

type UserSnapshotRow = {
  id?: number;
  keycloakId?: string;
  username?: string;
  personCode?: string;
  fullName?: string;
  email?: string;
  phone?: string;
  deptCode?: string;
  deptName?: string;
  personSecurityLevel?: string;
  realmRoles?: string[];
  groupPaths?: string[];
  enabled?: boolean;
  mdmEnabled?: number;
  lastSyncAt?: string;
};

type RoleChip = { code: string; label: string };

function normalizeRoleCode(value?: string): string {
  if (!value) return "";
  let upper = String(value).trim().toUpperCase();
  if (!upper) return "";
  if (upper.startsWith("ROLE_")) {
    upper = upper.slice(5);
  } else if (upper.startsWith("ROLE-")) {
    upper = upper.slice(5);
  }
  return upper.replace(/[^A-Z0-9_]/g, "_").replace(/_+/g, "_");
}

function leafOfGroupPath(path?: string): string {
  if (!path) return "";
  const idx = path.lastIndexOf("/");
  return idx >= 0 && idx + 1 < path.length ? path.substring(idx + 1) : path;
}

function toPersonnelLevelZh(raw?: string): string {
  const v = (raw || "").toString().trim();
  if (!v) return "";
  if (/^\d+$/.test(v)) {
    if (v === "0") return "一般";
    if (v === "1") return "重要";
    return "核心";
  }
  const upper = v.toUpperCase();
  if (upper === "CORE") return "核心";
  if (upper === "IMPORTANT") return "重要";
  if (upper === "GENERAL") return "一般";
  if (upper === "NON_SECRET" || upper === "NONE_SECRET") return "一般";
  return v;
}

function toKeycloakUser(row: UserSnapshotRow): KeycloakUser {
  return {
    id: row.keycloakId || row.username || "",
    username: row.username || "",
    email: row.email,
    enabled: Boolean(row.enabled),
    firstName: row.fullName || undefined,
    fullName: row.fullName || undefined,
  };
}

function normalizeUsersPage(page: unknown): { items: UserSnapshotRow[]; total: number } {
  if (!page || typeof page !== "object") {
    return { items: [], total: 0 };
  }
  const obj = page as Record<string, unknown>;
  const items = Array.isArray(obj.content) ? (obj.content as UserSnapshotRow[]).filter(Boolean) : [];
  const total = typeof obj.totalElements === "number" ? obj.totalElements : items.length;
  return { items, total };
}

type StatusFilter = "all" | "enabled" | "disabled";
type SecurityLevelFilter = "all" | "GENERAL" | "IMPORTANT" | "CORE";

const STATUS_FILTER_OPTIONS: { value: StatusFilter; label: string }[] = [
  { value: "all", label: "全部" },
  { value: "enabled", label: "可用" },
  { value: "disabled", label: "禁用" },
];

const SECURITY_LEVEL_FILTER_OPTIONS: { value: SecurityLevelFilter; label: string }[] = [
  { value: "all", label: "全部" },
  { value: "GENERAL", label: "一般" },
  { value: "IMPORTANT", label: "重要" },
  { value: "CORE", label: "核心" },
];

/** 账号状态：决定能否登录；MDM 新导入的账号默认禁用，需要在此筛出后启用。 */
function toAccountEnabledParam(filter: StatusFilter): boolean | undefined {
  return filter === "all" ? undefined : filter === "enabled";
}

/** 院级状态：MDM 同步的只读状态，后端以 0/1 表示。 */
function toMdmStatusParam(filter: StatusFilter): 0 | 1 | undefined {
  if (filter === "all") return undefined;
  return filter === "enabled" ? 1 : 0;
}

export default function UserManagementView() {
  const { push } = useRouter();
  const queryClient = useQueryClient();
  const [keywordInput, setKeywordInput] = useState("");
  const [keyword, setKeyword] = useState("");
  const [fullNameInput, setFullNameInput] = useState("");
  const [fullName, setFullName] = useState("");
  const [department, setDepartment] = useState<string>("all");
  const [personSecurityLevel, setPersonSecurityLevel] = useState<SecurityLevelFilter>("all");
  const [roleFilter, setRoleFilter] = useState<string>("all");
  const [accountStatus, setAccountStatus] = useState<StatusFilter>("all");
  const [mdmStatus, setMdmStatus] = useState<StatusFilter>("all");
  const [moreFiltersOpen, setMoreFiltersOpen] = useState(false);
  const [departmentOptions, setDepartmentOptions] = useState<{ value: string; label: string }[]>([
    { value: "all", label: "全部" },
  ]);
  const [roleFilterOptions, setRoleFilterOptions] = useState<{ value: string; label: string }[]>([
    { value: "all", label: "全部" },
  ]);
  const [pagination, setPagination] = useState<{ current: number; pageSize: number }>({
    current: 1,
    pageSize: 20,
  });
  const [roleDisplayNameMap, setRoleDisplayNameMap] = useState<Record<string, string>>({
    SYSADMIN: "系统管理员",
    SYS_ADMIN: "系统管理员",
    AUTHADMIN: "授权管理员",
    AUTH_ADMIN: "授权管理员",
    OPADMIN: "运维管理员",
    AUDITADMIN: "安全审计员",
    SECURITY_AUDITOR: "安全审计员",
  });
  const [modalState, setModalState] = useState<{
    open: boolean;
    mode: "create" | "edit";
    target?: KeycloakUser;
  }>({ open: false, mode: "create" });
  const [lockStatusMap, setLockStatusMap] = useState<
    Record<string, { disabled?: boolean; numFailures?: number; loading?: boolean }>
  >({});
  const [unlockingUserId, setUnlockingUserId] = useState<string | null>(null);

  const fetchUserLockStatus = useCallback(async (userId: string) => {
    if (!userId) return;
    setLockStatusMap((prev) => ({
      ...prev,
      [userId]: { ...prev[userId], loading: true },
    }));
    try {
      const status = await KeycloakUserService.getUserLockStatus(userId);
      setLockStatusMap((prev) => ({
        ...prev,
        [userId]: {
          disabled: Boolean(status?.disabled),
          numFailures: typeof status?.numFailures === "number" ? status.numFailures : 0,
          loading: false,
        },
      }));
    } catch {
      setLockStatusMap((prev) => ({
        ...prev,
        [userId]: { ...prev[userId], loading: false },
      }));
    }
  }, []);

  const handleUnlockUser = useCallback(
    async (record: UserSnapshotRow) => {
      const userId = record.keycloakId?.trim();
      if (!userId) {
        toast.warning("该用户缺少 Keycloak 账号标识，无法解锁");
        return;
      }
      const displayName = record.personCode || record.username || userId;
      setUnlockingUserId(userId);
      try {
        await KeycloakUserService.unlockUser(userId);
        setLockStatusMap((prev) => ({
          ...prev,
          [userId]: { disabled: false, numFailures: 0, loading: false },
        }));
        toast.success(`账号 ${displayName} 已解锁`);
        queryClient.invalidateQueries({ queryKey: ["admin", "users"] });
      } catch {
        toast.error(`解锁账号 ${displayName} 失败`);
      } finally {
        setUnlockingUserId(null);
      }
    },
    [queryClient],
  );

  const usersQueryKey = [
    "admin",
    "users",
    pagination.current,
    pagination.pageSize,
    keyword,
    fullName,
    department,
    personSecurityLevel,
    roleFilter,
    accountStatus,
    mdmStatus,
  ];
  const { data: usersPage, isLoading: loading } = useQuery({
    queryKey: usersQueryKey,
    queryFn: () => adminApi.getAdminUsers({
      page: Math.max(0, pagination.current - 1),
      size: pagination.pageSize,
      keyword: keyword.trim() ? keyword.trim() : undefined,
      fullName: fullName.trim() ? fullName.trim() : undefined,
      deptCode: department !== "all" ? department : undefined,
      personSecurityLevel: personSecurityLevel !== "all" ? personSecurityLevel : undefined,
      role: roleFilter !== "all" ? roleFilter : undefined,
      enabled: toAccountEnabledParam(accountStatus),
      status: toMdmStatusParam(mdmStatus),
    }),
    refetchInterval: 30_000,
    select: normalizeUsersPage,
  });
  const list = usersPage?.items ?? [];
  const total = usersPage?.total ?? 0;

  useEffect(() => {
    (async () => {
      try {
        const roles = await adminApi.getAdminRoles();
        const map: Record<string, string> = {};
        const roleOpts: { value: string; label: string }[] = [{ value: "all", label: "全部" }];
        const seenRoleCodes = new Set<string>();
        const register = (key?: string, value?: string) => {
          if (!key || !value) return;
          const upper = String(key).trim().toUpperCase();
          if (!upper) return;
          const label = String(value);
          if (!map[upper]) map[upper] = label;
          const canonical = normalizeRoleCode(upper);
          if (canonical && !map[canonical]) map[canonical] = label;
          if (upper.startsWith("ROLE_")) {
            const without = upper.slice(5);
            if (without && !map[without]) map[without] = label;
          }
        };
        for (const r of roles || []) {
          const display = (r as any).displayName || (r as any).name || "";
          const keys = [(r as any).name, (r as any).code, (r as any).roleId, (r as any).legacyName];
          keys.forEach((k) => register(k, display));
          const canonicalCode = normalizeRoleCode((r as any).roleId || (r as any).code || (r as any).name);
          if (canonicalCode && display && !seenRoleCodes.has(canonicalCode)) {
            seenRoleCodes.add(canonicalCode);
            roleOpts.push({ value: canonicalCode, label: String(display) });
          }
        }
        if (Object.keys(map).length > 0) {
          setRoleDisplayNameMap(map);
        }
        if (roleOpts.length > 1) {
          setRoleFilterOptions(roleOpts);
        }
      } catch {
        /* ignore */
      }
    })();
  }, []);

  useEffect(() => {
    (async () => {
      try {
        const orgTree = await adminApi.getOrganizations({ auditSilent: true });
        const opts: { value: string; label: string }[] = [{ value: "all", label: "全部" }];
        const seen = new Set<string>();
        const walk = (nodes: any[]) => {
          for (const node of nodes || []) {
            if (!node || String(node.status ?? "1") === "0") continue;
            const name = String(node.name || "").trim();
            const value = String(node.deptCode || node.name || "").trim();
            if (name && value && !seen.has(value)) {
              seen.add(value);
              opts.push({ value, label: name });
            }
            if (Array.isArray(node.children) && node.children.length > 0) {
              walk(node.children);
            }
          }
        };
        walk(orgTree || []);
        setDepartmentOptions(opts);
      } catch {
        /* ignore */
      }
    })();
  }, []);

  const getRoleChips = useCallback(
    (record: UserSnapshotRow): RoleChip[] => {
      const raw = Array.isArray(record.realmRoles) ? record.realmRoles : [];
      const seen = new Set<string>();
      const roles: RoleChip[] = [];
      for (const name of raw) {
        const normalized = normalizeRoleCode(name);
        if (!normalized || seen.has(normalized)) continue;
        seen.add(normalized);
        const label = roleDisplayNameMap[normalized] || roleDisplayNameMap[`ROLE_${normalized}`] || normalized;
        roles.push({ code: normalized, label });
      }
      return roles;
    },
    [roleDisplayNameMap],
  );

  const renderRolePreview = useCallback((roles: RoleChip[]) => {
    if (!roles.length) return <span className="text-muted-foreground">--</span>;
    const preview = roles.slice(0, 2);
    const remaining = roles.slice(2);
    return (
      <div className="flex items-center gap-1 overflow-hidden whitespace-nowrap">
        {preview.map((role) => (
          <Badge key={role.code} variant="outline" className="max-w-[120px] truncate">
            {role.label}
          </Badge>
        ))}
        {remaining.length > 0 ? (
          <Tooltip>
            <TooltipTrigger asChild>
              <Badge variant="secondary">+{remaining.length}</Badge>
            </TooltipTrigger>
            <TooltipContent className="max-w-xs">
              <div className="flex flex-wrap gap-1">
                {remaining.map((role) => (
                  <Badge key={role.code} variant="outline" className="max-w-[140px] truncate">
                    {role.label}
                  </Badge>
                ))}
              </div>
            </TooltipContent>
          </Tooltip>
        ) : null}
      </div>
    );
  }, []);

  const expandedRowRender = useCallback(
    (record: UserSnapshotRow) => {
      const roles = getRoleChips(record);
      const department =
        record.deptName ||
        (Array.isArray(record.groupPaths) && record.groupPaths.length ? leafOfGroupPath(record.groupPaths[0]) : "");
      const securityLevel = toPersonnelLevelZh(record.personSecurityLevel);
      const lockInfo = record.keycloakId ? lockStatusMap[record.keycloakId] : undefined;

      return (
        <div className="grid gap-4 border-t border-muted pt-4 text-sm md:grid-cols-3">
          <div className="space-y-2">
            <Text variant="body3" className="text-muted-foreground">
              基础信息
            </Text>
            <div className="space-y-1">
              <div>
                <span className="text-muted-foreground">用户名：</span>
                <span>{record.personCode || record.username || "-"}</span>
              </div>
              <div>
                <span className="text-muted-foreground">姓名：</span>
                <span>{record.fullName || "-"}</span>
              </div>
              <div>
                <span className="text-muted-foreground">邮箱：</span>
                <span>{record.email || "-"}</span>
              </div>
              <div>
                <span className="text-muted-foreground">部门：</span>
                <span>{department || "-"}</span>
              </div>
            </div>
          </div>
          <div className="space-y-2">
            <Text variant="body3" className="text-muted-foreground">
              联系方式
            </Text>
            <div className="space-y-1">
              <div>
                <span className="text-muted-foreground">电话：</span>
                <span>{record.phone || "-"}</span>
              </div>
              <div>
                <span className="text-muted-foreground">人员密级：</span>
                <span>{securityLevel || "-"}</span>
              </div>
              <div>
                <span className="text-muted-foreground">Keycloak 账号名：</span>
                <span>{record.username || "-"}</span>
              </div>
              <div>
                <span className="text-muted-foreground">账号状态：</span>
                <span className={record.enabled ? "text-emerald-600" : "text-red-600"}>{record.enabled ? "可用" : "禁用"}</span>
              </div>
              <div>
                <span className="text-muted-foreground">院级状态：</span>
                <span className={record.mdmEnabled === 0 ? "text-red-600" : "text-emerald-600"}>{record.mdmEnabled === 0 ? "禁用" : "可用"}</span>
              </div>
              <div>
                <span className="text-muted-foreground">登录锁定状态：</span>
                {lockInfo?.loading ? (
                  <span className="text-muted-foreground">查询中...</span>
                ) : lockInfo?.disabled ? (
                  <span className="text-red-600">
                    已锁定{typeof lockInfo.numFailures === "number" ? `（连续失败 ${lockInfo.numFailures} 次）` : ""}
                  </span>
                ) : lockInfo ? (
                  <span className={(lockInfo.numFailures ?? 0) > 0 ? "text-amber-600" : "text-emerald-600"}>
                    {(lockInfo.numFailures ?? 0) > 0 ? `未锁定（失败 ${lockInfo.numFailures} 次）` : "正常（未锁定）"}
                  </span>
                ) : (
                  <span className="text-muted-foreground">-</span>
                )}
              </div>
            </div>
          </div>
          <div className="space-y-2">
            <Text variant="body3" className="text-muted-foreground">
              角色
            </Text>
            <div className="flex flex-wrap gap-1">
              {roles.length ? (
                roles.map((role) => (
                  <Badge key={role.code} variant="outline" className="max-w-[160px] truncate">
                    {role.label}
                  </Badge>
                ))
              ) : (
                <span className="text-muted-foreground">未分配角色</span>
              )}
            </div>
            {record.lastSyncAt ? (
              <div className="rounded-md bg-muted/40 px-3 py-2 text-xs text-muted-foreground">
                最后同步：{new Date(record.lastSyncAt).toLocaleString()}
              </div>
            ) : null}
          </div>
        </div>
      );
    },
    [getRoleChips, lockStatusMap],
  );

  const columns: ColumnsType<UserSnapshotRow> = useMemo(
    () => [
      {
        title: "用户名",
        dataIndex: "username",
        key: "username",
        width: 200,
        ellipsis: true,
        onCell: () => ({ style: { verticalAlign: "middle" } }),
        // 显示院方原始人员编码（保留大小写）。仅大小写不同的编码是两个账号，
        // Keycloak 内部用户名会带后缀，这里不展示，避免与院方数据对不上。
        render: (_, record) => {
          const code = record.personCode?.trim();
          const login = record.username?.trim() ?? "";
          if (!code) return login || <span className="text-muted-foreground">-</span>;
          if (code.toLowerCase() === login.toLowerCase()) return code;
          return (
            <Tooltip>
              <TooltipTrigger asChild>
                <span className="cursor-help underline decoration-dotted">{code}</span>
              </TooltipTrigger>
              <TooltipContent>Keycloak 账号名：{login}</TooltipContent>
            </Tooltip>
          );
        },
      },
      {
        title: "姓名",
        dataIndex: "fullName",
        key: "fullName",
        width: 160,
        ellipsis: true,
        onCell: () => ({ style: { verticalAlign: "middle" } }),
        render: (val?: string) => (val ? val : <span className="text-muted-foreground">-</span>),
      },
      {
        title: "所属部门",
        key: "department",
        width: 200,
        ellipsis: true,
        onCell: () => ({ style: { verticalAlign: "middle" } }),
        render: (_, record) => {
          const deptName = record.deptName?.trim();
          if (deptName) return deptName;
          const path = Array.isArray(record.groupPaths) && record.groupPaths.length ? record.groupPaths[0] : "";
          const leaf = leafOfGroupPath(path);
          return leaf ? leaf : <span className="text-muted-foreground">-</span>;
        },
      },
      {
        title: "人员密级",
        key: "personSecurityLevel",
        width: 140,
        onCell: () => ({ style: { verticalAlign: "middle" } }),
        render: (_, record) => {
          const zh = toPersonnelLevelZh(record.personSecurityLevel);
          return zh || <span className="text-muted-foreground">-</span>;
        },
      },
      {
        title: "角色",
        key: "roles",
        onCell: () => ({ style: { verticalAlign: "middle" } }),
        render: (_, record) => renderRolePreview(getRoleChips(record)),
      },
      {
        title: "账号状态",
        dataIndex: "enabled",
        key: "enabled",
        width: 120,
        onCell: () => ({ style: { verticalAlign: "middle" } }),
        render: (val?: boolean) => (
          <div className="flex items-center gap-2">
            <span className={val ? "h-2 w-2 rounded-full bg-emerald-500" : "h-2 w-2 rounded-full bg-red-500"} />
            <span className={val ? "text-emerald-600" : "text-red-600"}>{val ? "可用" : "禁用"}</span>
          </div>
        ),
      },
      {
        title: <span className="whitespace-nowrap">院级状态</span>,
        key: "mdmEnabled",
        width: 140,
        onCell: () => ({ style: { verticalAlign: "middle" } }),
        render: (_, record) => {
          const value = record.mdmEnabled;
          if (value === 0) return <Badge variant="destructive">禁用</Badge>;
          if (value === 1) return <Badge variant="secondary">可用</Badge>;
          return <span className="text-muted-foreground">--</span>;
        },
      },
      {
        title: "操作",
        key: "actions",
        width: 250,
        fixed: "right" as const,
        align: "right" as const,
        onCell: () => ({ style: { verticalAlign: "middle" } }),
        render: (_, record) => {
          const kcId = record.keycloakId?.trim();
          const lockInfo = kcId ? lockStatusMap[kcId] : undefined;
          return (
            <div className="flex items-center gap-2 justify-end" onClick={(e) => e.stopPropagation()}>
              <Button size="small" type="default" onClick={() => setModalState({ open: true, mode: "edit", target: toKeycloakUser(record) })}>
                编辑
              </Button>
              <Popconfirm
                title={`确认解锁账号「${record.personCode || record.username || ""}」？`}
                description="将清除连续登录失败计数并解除临时锁定状态"
                okText="确认解锁"
                cancelText="取消"
                disabled={!kcId}
                onConfirm={() => void handleUnlockUser(record)}
              >
                <Button
                  size="small"
                  type="default"
                  danger={Boolean(lockInfo?.disabled)}
                  disabled={!kcId}
                  loading={Boolean(kcId && unlockingUserId === kcId)}
                >
                  解锁账号
                </Button>
              </Popconfirm>
              <Button
                size="small"
                type="text"
                onClick={() => {
                  const id = record.keycloakId || record.username;
                  if (!id) return;
                  push(`/admin/users/${id}`);
                }}
              >
                详情
              </Button>
            </div>
          );
        },
      },
    ],
    [getRoleChips, handleUnlockUser, lockStatusMap, push, renderRolePreview, unlockingUserId],
  );

  const advancedFilterSummary = [
    { label: "角色", value: roleFilter, options: roleFilterOptions },
    { label: "人员密级", value: personSecurityLevel, options: SECURITY_LEVEL_FILTER_OPTIONS },
    { label: "院级状态", value: mdmStatus, options: STATUS_FILTER_OPTIONS },
  ]
    .filter(({ value }) => value !== "all")
    .map(({ label, value, options }) => `${label}：${options.find((option) => option.value === value)?.label ?? value}`);

  const fieldClass = "flex min-w-0 flex-col gap-1.5 text-sm font-medium";
  const filterGridClass = "grid grid-cols-1 gap-x-5 gap-y-3 sm:grid-cols-2 xl:grid-cols-4";

  return (
    <TooltipProvider>
      <div className="min-w-0 w-full max-w-none space-y-4 px-3 py-6 sm:px-6">
        <div className="flex items-center justify-center gap-2 rounded-md border border-dashed border-red-200 bg-red-50 px-4 py-3 text-center text-sm font-medium text-red-700 dark:border-red-900 dark:bg-red-950/40 dark:text-red-200">
          <Icon icon="mdi:star" className="h-5 w-5 text-red-500" />
          <span className="text-center">非密模块禁止处理涉密数据</span>
        </div>

        <Card className="gap-4 py-4">
          <CardHeader className="flex flex-row items-center justify-between gap-3 px-4 sm:px-6">
            <h1 className="text-lg font-semibold">用户管理</h1>
            <Button onClick={() => setModalState({ open: true, mode: "create" })}>
              新建用户
            </Button>
          </CardHeader>
          <CardContent className="px-4 sm:px-6">
            <form
              role="search"
              aria-label="用户搜索条件"
              className="flex flex-col gap-4"
              onSubmit={(event) => {
                event.preventDefault();
                const nextKeyword = keywordInput.trim();
                if (nextKeyword.length === 1) {
                  toast.warning("关键字至少输入 2 个字符");
                  return;
                }
                setKeyword(nextKeyword);
                setFullName(fullNameInput.trim());
                setPagination((prev) => ({ ...prev, current: 1 }));
              }}
            >
              <div className={filterGridClass}>
                <label className={fieldClass}>
                  <span>姓名</span>
                  <Input
                    aria-label="按姓名过滤"
                    placeholder="按姓名搜索"
                    value={fullNameInput}
                    onChange={(event) => setFullNameInput(event.target.value)}
                    className="h-8"
                  />
                </label>
                <label className={fieldClass}>
                  <span>用户名</span>
                  <Input
                    aria-label="按用户名过滤"
                    placeholder="按用户名搜索"
                    value={keywordInput}
                    onChange={(event) => setKeywordInput(event.target.value)}
                    className="h-8"
                  />
                </label>
                <label className={fieldClass}>
                  <span>所属部门</span>
                  <Select<string>
                    aria-label="按所属部门过滤"
                    value={department}
                    options={departmentOptions}
                    showSearch
                    optionFilterProp="label"
                    onChange={(value) => {
                      setDepartment(value);
                      setPagination((prev) => ({ ...prev, current: 1 }));
                    }}
                    className="w-full"
                  />
                </label>
                <label className={fieldClass}>
                  <span>账号状态</span>
                  <Select<StatusFilter>
                    aria-label="按账号状态过滤"
                    value={accountStatus}
                    options={STATUS_FILTER_OPTIONS}
                    onChange={(value) => {
                      setAccountStatus(value);
                      setPagination((prev) => ({ ...prev, current: 1 }));
                    }}
                    className="w-full"
                  />
                </label>
              </div>
              <div id="user-advanced-filters" hidden={!moreFiltersOpen}>
                <div className={filterGridClass}>
                  <label className={fieldClass}>
                    <span>角色</span>
                    <Select<string>
                      aria-label="按角色过滤"
                      value={roleFilter}
                      options={roleFilterOptions}
                      showSearch
                      optionFilterProp="label"
                      onChange={(value) => {
                        setRoleFilter(value);
                        setPagination((prev) => ({ ...prev, current: 1 }));
                      }}
                      className="w-full"
                    />
                  </label>
                  <label className={fieldClass}>
                    <span>人员密级</span>
                    <Select<SecurityLevelFilter>
                      aria-label="按人员密级过滤"
                      value={personSecurityLevel}
                      options={SECURITY_LEVEL_FILTER_OPTIONS}
                      onChange={(value) => {
                        setPersonSecurityLevel(value);
                        setPagination((prev) => ({ ...prev, current: 1 }));
                      }}
                      className="w-full"
                    />
                  </label>
                  <label className={fieldClass}>
                    <span>院级状态</span>
                    <Select<StatusFilter>
                      aria-label="按院级状态过滤"
                      value={mdmStatus}
                      options={STATUS_FILTER_OPTIONS}
                      onChange={(value) => {
                        setMdmStatus(value);
                        setPagination((prev) => ({ ...prev, current: 1 }));
                      }}
                      className="w-full"
                    />
                  </label>
                </div>
              </div>
              <div className="flex flex-wrap items-center gap-x-3 gap-y-2">
                <Button
                  type="link"
                  className="!px-0"
                  aria-expanded={moreFiltersOpen}
                  aria-controls="user-advanced-filters"
                  onClick={() => setMoreFiltersOpen((open) => !open)}
                >
                  {moreFiltersOpen ? "收起搜索条件" : "更多搜索条件"}
                </Button>
                {!moreFiltersOpen && advancedFilterSummary.length > 0 && (
                  <span className="min-w-0 break-words text-sm text-muted-foreground">
                    {advancedFilterSummary.join(" · ")}
                  </span>
                )}
                <div className="ml-auto flex gap-2">
                  <Button
                    onClick={() => {
                      setFullNameInput("");
                      setFullName("");
                      setKeywordInput("");
                      setKeyword("");
                      setDepartment("all");
                      setAccountStatus("all");
                      setRoleFilter("all");
                      setPersonSecurityLevel("all");
                      setMdmStatus("all");
                      setPagination((prev) => ({ ...prev, current: 1 }));
                    }}
                  >
                    重置
                  </Button>
                  <Button type="primary" htmlType="submit">
                    搜索
                  </Button>
                </div>
              </div>
            </form>
          </CardContent>
        </Card>

        <Card>
          <CardHeader className="pb-2">
            <CardTitle>用户列表</CardTitle>
          </CardHeader>
          <CardContent>
            <Table
              rowKey={(r) => String(r.keycloakId || r.username || r.id)}
              columns={columns}
              dataSource={list}
              loading={loading}
              pagination={{
                current: pagination.current,
                pageSize: pagination.pageSize,
                onChange: (page, pageSize) => setPagination({ current: page, pageSize }),
                showSizeChanger: true,
                pageSizeOptions: [10, 20, 50, 100, 200],
                showQuickJumper: true,
                showTotal: (total, range) => `第 ${range[0]}-${range[1]} 条，共 ${total} 条`,
                total,
              }}
              size="small"
              className="user-management-table text-sm"
              rowClassName={() => "text-sm"}
              tableLayout="fixed"
              scroll={{ x: 1360 }}
              expandable={{
                expandedRowRender,
                expandRowByClick: true,
                columnWidth: 48,
                fixed: false,
                onExpand: (expanded, record) => {
                  if (expanded && record.keycloakId) {
                    void fetchUserLockStatus(record.keycloakId);
                  }
                },
              }}
            />
          </CardContent>
        </Card>

        <UserModal
          open={modalState.open}
          mode={modalState.mode}
          user={modalState.target}
          onCancel={() => setModalState((s) => ({ ...s, open: false, target: undefined }))}
          onSuccess={() => {
            setModalState((s) => ({ ...s, open: false, target: undefined }));
            queryClient.invalidateQueries({ queryKey: ["admin", "users"] });
          }}
        />
      </div>
    </TooltipProvider>
  );
}
