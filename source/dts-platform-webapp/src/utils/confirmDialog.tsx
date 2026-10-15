import { Modal } from "antd";
import type { ReactNode } from "react";

export type ConfirmDialogOptions = {
	title: ReactNode;
	content?: ReactNode;
	okText?: string;
	cancelText?: string;
	danger?: boolean;
};

/**
 * 系统统一确认弹窗（antd Modal.confirm）的 Promise 形式，用于替换浏览器原生 window.confirm（S10DC-172）。
 * 确认返回 true，取消/关闭返回 false。
 */
export function confirmDialog({
	title,
	content,
	okText = "确认",
	cancelText = "取消",
	danger = false,
}: ConfirmDialogOptions): Promise<boolean> {
	return new Promise((resolve) => {
		Modal.confirm({
			title,
			content,
			okText,
			cancelText,
			okButtonProps: danger ? { danger: true } : undefined,
			onOk: () => resolve(true),
			onCancel: () => resolve(false),
		});
	});
}
