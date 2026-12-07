import type { ColumnsType } from "antd/es/table";
import type { ReactNode } from "react";
import type { ScreenListItem } from "../../api/analyticsApi";
import { ClassificationTag } from "./components/ClassificationTag";

function renderClassificationCell(screen: ScreenListItem) {
	return (
		<div
			title={[
				"有效密级取所有展示数据的最高密级",
				screen.manualClassificationFloor ? `人工下限：${screen.manualClassificationFloor}` : "未设置人工下限",
				screen.classificationSnapshotVersion != null
					? `快照版本：${screen.classificationSnapshotVersion}`
					: "密级快照待生成",
			].join("；")}
		>
			<ClassificationTag value={screen.classification ?? null} style={{ fontSize: "inherit" }} />
		</div>
	);
}

export function screenListColumns(
	renderName: (screen: ScreenListItem) => ReactNode,
	creatorDirectoryMap: Record<string, string> = {},
	canEditDescription?: (screen: ScreenListItem) => boolean,
	onEditDescription?: (screen: ScreenListItem) => void,
): ColumnsType<ScreenListItem> {
	const formatDate = (dateStr?: string) => {
		if (!dateStr) return "-";
		const date = new Date(dateStr);
		return date.toLocaleDateString("zh-CN", {
			year: "numeric",
			month: "2-digit",
			day: "2-digit",
			hour: "2-digit",
			minute: "2-digit",
		});
	};

	const resolveCreatorFullName = (screen: ScreenListItem): string => {
		const creator = screen.creatorName || (screen.creatorId == null ? "—" : `用户 ${screen.creatorId}`);
		const rawKey = String(screen.creatorName || "")
			.trim()
			.toLowerCase();
		const idKey = screen.creatorId == null ? "" : String(screen.creatorId).trim().toLowerCase();
		return (
			(rawKey ? creatorDirectoryMap[rawKey] : undefined) ||
			(idKey ? creatorDirectoryMap[idKey] : undefined) ||
			(screen.creatorDisplayName && screen.creatorDisplayName.trim() ? screen.creatorDisplayName.trim() : undefined) ||
			creator
		);
	};

	return [
		{
			title: "名称",
			dataIndex: "name",
			key: "name",
			ellipsis: { showTitle: false },
			sorter: (left, right) => String(left.name || "").localeCompare(String(right.name || ""), "zh-CN"),
			render: (_value, screen) => renderName(screen),
		},
		{
			title: "有效密级",
			dataIndex: "classification",
			key: "classification",
			width: "10%",
			responsive: ["lg"],
			sorter: (left, right) => String(left.classification || "").localeCompare(String(right.classification || "")),
			render: (_value, screen) => renderClassificationCell(screen),
		},
		{
			title: "状态",
			dataIndex: "publishedVersionNo",
			key: "published",
			width: "10%",
			responsive: ["lg"],
			sorter: (left, right) => Number(left.publishedVersionNo || 0) - Number(right.publishedVersionNo || 0),
			render: (_value, screen) => (
				<span className="font-semibold text-text-primary">
					{screen.publishedVersionNo ? `已发布 v${screen.publishedVersionNo}` : "未发布"}
				</span>
			),
		},
		{
			title: "描述",
			dataIndex: "description",
			key: "description",
			ellipsis: { showTitle: false },
			responsive: ["xl"],
			sorter: (left, right) => String(left.description || "").localeCompare(String(right.description || ""), "zh-CN"),
			render: (_value, screen) => {
				const edit = canEditDescription?.(screen);
				return (
					<span
						className={`text-text-secondary ${edit ? "cursor-pointer hover:text-brand" : ""}`}
						title={screen.description || "无描述"}
						onClick={edit ? () => onEditDescription?.(screen) : undefined}
					>
						{screen.description || "无描述"}
					</span>
				);
			},
		},
		{
			title: "创建者",
			dataIndex: "creatorName",
			key: "creatorName",
			width: "12%",
			sorter: (left, right) => resolveCreatorFullName(left).localeCompare(resolveCreatorFullName(right), "zh-CN"),
			render: (_value, screen) => {
				const creator = resolveCreatorFullName(screen);
				return <span title={creator}>{creator}</span>;
			},
		},
		{
			title: "更新时间",
			dataIndex: "updatedAt",
			key: "updatedAt",
			width: "15%",
			responsive: ["xl"],
			sorter: (left, right) => new Date(left.updatedAt || 0).getTime() - new Date(right.updatedAt || 0).getTime(),
			render: (value?: string) => <span className="text-text-secondary">{formatDate(value)}</span>,
		},
	];
}

export function portalScreenColumns(renderName: (screen: ScreenListItem) => ReactNode): ColumnsType<ScreenListItem> {
	return [
		{
			title: "名称",
			dataIndex: "name",
			key: "name",
			ellipsis: { showTitle: false },
			sorter: (left, right) => String(left.name || "").localeCompare(String(right.name || ""), "zh-CN"),
			render: (_value, screen) => renderName(screen),
		},
		{
			title: "有效密级",
			dataIndex: "classification",
			key: "classification",
			width: 140,
			sorter: (left, right) => String(left.classification || "").localeCompare(String(right.classification || "")),
			render: (_value, screen) => renderClassificationCell(screen),
		},
	];
}
