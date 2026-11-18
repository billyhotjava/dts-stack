import { Tag } from "antd";
import type { DataProductStatus } from "@/api/platformApi";
import { classificationLabel } from "@/utils/customerDisplayLabels";

const STATUS: Record<DataProductStatus, { label: string; color: string }> = {
	DRAFT: { label: "草稿", color: "default" },
	PUBLISHED: { label: "已发布", color: "green" },
	OFFLINE: { label: "已下线", color: "orange" },
};

export const PRODUCT_STATUS_OPTIONS = (Object.keys(STATUS) as DataProductStatus[]).map((value) => ({
	value,
	label: STATUS[value].label,
}));

export function productStatusTag(status?: string | null) {
	const item = STATUS[status as DataProductStatus] ?? STATUS.DRAFT;
	return <Tag color={item.color}>{item.label}</Tag>;
}

/** The four standard data levels; the level of a data product is optional. */
export const PRODUCT_LEVEL_OPTIONS = ["PUBLIC", "INTERNAL", "SECRET", "CONFIDENTIAL"].map((value) => ({
	value,
	label: classificationLabel(value),
}));

export const levelText = (level?: string | null) => classificationLabel(level, "未设置");
