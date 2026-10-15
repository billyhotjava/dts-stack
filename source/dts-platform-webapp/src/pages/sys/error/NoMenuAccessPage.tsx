import { useState } from "react";
import type { UserInfo } from "#/entity";
import { LOGIN_ROUTE } from "@/routes/constants";
import { useRouter } from "@/routes/hooks";
import { useSignOut, useUserInfo } from "@/store/userStore";
import { Button } from "@/ui/button";

const text = (value: unknown): string => (typeof value === "string" ? value.trim() : "");

export const describeAccount = (user: Partial<UserInfo>): string => {
	const username = text(user.username);
	const name = text(user.fullName) || [text(user.lastName), text(user.firstName)].filter(Boolean).join("");
	if (name && username && name !== username) return `${name}（${username}）`;
	return name || username || "未知账号";
};

export const describeDepartment = (user: Partial<UserInfo>): string =>
	text(user.deptName) || text(user.department) || text(user.deptCode) || "未设置";

/**
 * Shown to an authenticated account that has no granted platform menu at all (no business role yet).
 * It grants nothing: it only explains the situation and offers logout, instead of a 403 loop.
 */
export default function NoMenuAccessPage() {
	const user = useUserInfo();
	const signOut = useSignOut();
	const { replace } = useRouter();
	const [leaving, setLeaving] = useState(false);

	const logout = async () => {
		setLeaving(true);
		try {
			await signOut();
		} finally {
			replace(LOGIN_ROUTE);
		}
	};

	return (
		<div className="m-auto flex h-full w-full max-w-[560px] items-center justify-center px-4 py-10">
			<section
				aria-labelledby="no-menu-access-title"
				className="flex w-full flex-col gap-4 rounded-2xl border border-border bg-card p-6 text-sm shadow-sm"
			>
				<h2 id="no-menu-access-title" className="text-lg font-semibold text-text-primary">
					当前账号尚未分配平台角色或权限
				</h2>
				<p className="text-text-secondary">
					您已成功登录，但该账号还没有被分配任何业务角色或菜单权限，因此暂时无法使用平台功能。这不是系统故障。
				</p>
				<p className="text-text-secondary">
					请联系系统管理员为您分配角色并由授权管理员审批生效；分配完成后，点击“重新检查权限”或重新登录即可进入。
				</p>
				<dl className="grid grid-cols-[auto_1fr] gap-x-4 gap-y-2 rounded-xl bg-muted/40 px-4 py-3">
					<dt className="text-text-secondary">当前账号</dt>
					<dd className="font-medium text-text-primary" data-testid="no-menu-access-account">
						{describeAccount(user)}
					</dd>
					<dt className="text-text-secondary">所属部门</dt>
					<dd className="font-medium text-text-primary" data-testid="no-menu-access-department">
						{describeDepartment(user)}
					</dd>
				</dl>
				<div className="flex flex-wrap justify-end gap-2">
					<Button variant="outline" onClick={() => window.location.reload()} disabled={leaving}>
						重新检查权限
					</Button>
					<Button onClick={logout} disabled={leaving}>
						退出登录
					</Button>
				</div>
			</section>
		</div>
	);
}
