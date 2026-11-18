import { Result } from "antd";
import { useMemo } from "react";
import { PageHeader } from "@/components/page-header";
import { useUserRoles } from "@/store/userStore";
import { ExternalAppsPanel } from "./external-apps/ExternalAppsPanel";
import { hasInstituteAdminRole } from "./external-apps/labels";

/**
 * 数据服务中心 → 共享交换. Sprint110 F6 D2: third-party systems are registered as external applications by an
 * institute-level administrator; personal tokens can no longer call data APIs, so the 我的令牌 tab is gone.
 */
export default function Page() {
	const roles = useUserRoles();
	const isInstituteAdmin = useMemo(() => hasInstituteAdminRole(roles as unknown[]), [roles]);

	return (
		<div className="space-y-6">
			<PageHeader title="数据服务中心 / 共享交换" />
			{isInstituteAdmin ? (
				<ExternalAppsPanel />
			) : (
				<Result
					status="403"
					title="无权限"
					subTitle="外部应用由所级管理员登记、发放令牌和授权接口；第三方系统需要对接时，请联系所级管理员。"
				/>
			)}
		</div>
	);
}
