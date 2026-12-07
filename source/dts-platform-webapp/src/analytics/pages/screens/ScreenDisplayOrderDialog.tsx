import { Input, Modal } from "antd";
import { useState } from "react";
import { analyticsApi, type ScreenListItem } from "../../api/analyticsApi";

export function ScreenDisplayOrderDialog({
	screen,
	onClose,
	onSaved,
}: {
	screen: ScreenListItem;
	onClose: () => void;
	onSaved: (value: number | null) => void;
}) {
	const [text, setText] = useState(String(screen.displayOrder ?? ""));
	const [saving, setSaving] = useState(false);
	const [error, setError] = useState("");
	async function save() {
		if (saving) return;
		const order = text.trim() === "" ? null : Number(text);
		if (order != null && (!/^\d+$/.test(text.trim()) || order < 1 || order > 2147483647)) {
			setError("请输入 1 至 2147483647 之间的整数，或清空序号");
			return;
		}
		setError("");
		setSaving(true);
		try {
			await analyticsApi.updateScreenDisplayOrder(screen.id, order);
		} catch (err) {
			setError(err instanceof Error ? err.message : "保存显示顺序失败");
			setSaving(false);
			return;
		}
		onSaved(order);
	}
	return (
		<Modal
			open
			title="设置显示顺序"
			okText="保存"
			cancelText="取消"
			confirmLoading={saving}
			onCancel={() => {
				if (!saving) onClose();
			}}
			onOk={save}
		>
			<label className="block space-y-1.5 text-sm text-text-primary">
				<span>{screen.name || "未命名大屏"} · 显示顺序</span>
				<Input
					value={text}
					inputMode="numeric"
					placeholder="请输入正整数，留空按更新时间排列"
					onChange={(e) => {
						setText(e.target.value);
						if (error) setError("");
					}}
					onPressEnter={() => void save()}
				/>
			</label>
			<p className="mt-2 mb-0 text-xs text-text-secondary">数字越小越靠前。清空后按更新时间排列。</p>
			{error && (
				<p role="alert" className="mt-2 mb-0 text-xs text-danger">
					{error}
				</p>
			)}
		</Modal>
	);
}
