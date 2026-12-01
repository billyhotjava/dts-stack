import { Badge, Button, Empty, Popover, Space, Spin, Switch, Tag, Typography } from "antd";
import { Bell, CheckCheck } from "lucide-react";
import { useCallback, useEffect, useState } from "react";
import { useNavigate } from "react-router";
import apiClient from "@/api/apiClient";
import { formatTime } from "@/utils/textUtils";

type UnreadCountResponse = {
	unreadCount?: number;
	byType?: Record<string, number>;
};

type NotificationItem = {
	sourceType: string;
	sourceId: string;
	title: string;
	summary?: string;
	severity?: string;
	route?: string;
	occurredAt?: string;
	read?: boolean;
};

const POLL_INTERVAL_MS = 60_000;

const SOURCE_TYPE_META: Record<string, { label: string; color: string }> = {
	NEW_REPORT: { label: "新报表", color: "blue" },
	QUALITY_ALERT: { label: "质量告警", color: "orange" },
	OPS_ALERT: { label: "运维告警", color: "red" },
	FILL_TASK: { label: "待填报", color: "cyan" },
	REQUIREMENT_REPLY: { label: "需求反馈", color: "purple" },
	APPROVAL_PENDING: { label: "待审批", color: "gold" },
};

function isSafeRelativeRoute(route?: string | null): route is string {
	if (!route) return false;
	const trimmed = route.trim();
	return trimmed.startsWith("/") && !trimmed.startsWith("//");
}

export default function NotificationBell() {
	const navigate = useNavigate();
	const [open, setOpen] = useState(false);
	const [unreadCount, setUnreadCount] = useState(0);
	const [items, setItems] = useState<NotificationItem[]>([]);
	const [loading, setLoading] = useState(false);
	const [markingAll, setMarkingAll] = useState(false);
	const [unreadOnly, setUnreadOnly] = useState(false);

	const fetchUnreadCount = useCallback(async () => {
		try {
			const res = await apiClient.get<UnreadCountResponse>({
				url: "/notifications/unread-count",
				_skipErrorToast: true,
			} as any);
			const next = Number(res?.unreadCount ?? 0);
			setUnreadCount(Number.isFinite(next) && next > 0 ? next : 0);
		} catch {
			// Silent background poll failure
		}
	}, []);

	const fetchNotifications = useCallback(async (onlyUnread: boolean) => {
		setLoading(true);
		try {
			const list = await apiClient.get<NotificationItem[]>({
				url: "/notifications",
				params: { unreadOnly: onlyUnread, limit: 30 },
				_skipErrorToast: true,
			} as any);
			setItems(Array.isArray(list) ? list : []);
		} catch {
			setItems([]);
		} finally {
			setLoading(false);
		}
	}, []);

	useEffect(() => {
		let cancelled = false;
		const run = async () => {
			try {
				const res = await apiClient.get<UnreadCountResponse>({
					url: "/notifications/unread-count",
					_skipErrorToast: true,
				} as any);
				if (cancelled) return;
				const next = Number(res?.unreadCount ?? 0);
				setUnreadCount(Number.isFinite(next) && next > 0 ? next : 0);
			} catch {
				// Silent background poll failure
			}
		};
		void run();
		const timer = window.setInterval(() => {
			void run();
		}, POLL_INTERVAL_MS);
		return () => {
			cancelled = true;
			window.clearInterval(timer);
		};
	}, []);

	useEffect(() => {
		if (open) {
			void fetchNotifications(unreadOnly);
			void fetchUnreadCount();
		}
	}, [fetchNotifications, fetchUnreadCount, open, unreadOnly]);

	const handleMarkAllRead = async () => {
		setMarkingAll(true);
		try {
			await apiClient.post({ url: "/notifications/read", data: { all: true } });
			setUnreadCount(0);
			setItems((prev) => (unreadOnly ? [] : prev.map((item) => ({ ...item, read: true }))));
		} catch {
			// handled by interceptor
		} finally {
			setMarkingAll(false);
		}
	};

	const handleItemClick = async (item: NotificationItem) => {
		if (!item.read) {
			setItems((prev) =>
				prev
					.map((entry) =>
						entry.sourceType === item.sourceType && entry.sourceId === item.sourceId
							? { ...entry, read: true }
							: entry,
					)
					.filter((entry) => !(unreadOnly && entry.read)),
			);
			setUnreadCount((prev) => Math.max(0, prev - 1));
			try {
				await apiClient.post({
					url: "/notifications/read",
					data: { sourceType: item.sourceType, sourceId: item.sourceId },
					_skipErrorToast: true,
				} as any);
			} catch {
				// Keep optimistic state; next poll will reconcile
			}
		}
		setOpen(false);
		if (isSafeRelativeRoute(item.route)) {
			navigate(item.route.trim());
		}
	};

	const popoverContent = (
		<div style={{ width: 380 }}>
			<div className="mb-3 flex items-center justify-between border-b border-border/60 pb-2">
				<Space size={8}>
					<Typography.Text strong>消息通知</Typography.Text>
					{unreadCount > 0 ? <Tag color="error">{unreadCount} 条未读</Tag> : null}
				</Space>
				<Space size={8}>
					<Space size={4}>
						<Typography.Text type="secondary" style={{ fontSize: 12 }}>
							仅未读
						</Typography.Text>
						<Switch size="small" checked={unreadOnly} onChange={(checked) => setUnreadOnly(checked)} />
					</Space>
					<Button
						type="link"
						size="small"
						style={{ padding: 0 }}
						disabled={unreadCount === 0}
						loading={markingAll}
						onClick={() => void handleMarkAllRead()}
					>
						<span className="inline-flex items-center gap-1">
							<CheckCheck size={14} aria-hidden="true" />
							全部已读
						</span>
					</Button>
				</Space>
			</div>

			<div style={{ maxHeight: 400, overflowY: "auto" }}>
				{loading ? (
					<div className="flex items-center justify-center py-8">
						<Spin size="small" />
					</div>
				) : items.length === 0 ? (
					<Empty
						image={Empty.PRESENTED_IMAGE_SIMPLE}
						description={unreadOnly ? "暂无未读通知" : "暂无系统通知"}
					/>
				) : (
					<div className="space-y-1">
						{items.map((item) => {
							const meta = SOURCE_TYPE_META[String(item.sourceType || "").toUpperCase()] ?? {
								label: item.sourceType || "通知",
								color: "default",
							};
							const isUnread = !item.read;
							return (
								<button
									key={`${item.sourceType}:${item.sourceId}`}
									type="button"
									onClick={() => void handleItemClick(item)}
									className="w-full rounded-lg border border-transparent px-3 py-2 text-left transition-colors hover:border-border/70 hover:bg-accent/60"
									style={{
										background: isUnread ? "rgba(22, 119, 255, 0.04)" : "transparent",
									}}
								>
									<div className="mb-1 flex items-center justify-between gap-2">
										<Space size={6}>
											<Tag color={meta.color} style={{ marginRight: 0 }}>
												{meta.label}
											</Tag>
											{isUnread ? (
												<span
													aria-label="未读"
													style={{
														display: "inline-block",
														width: 7,
														height: 7,
														borderRadius: "50%",
														backgroundColor: "#ff4d4f",
													}}
												/>
											) : null}
										</Space>
										<Typography.Text type="secondary" style={{ fontSize: 11 }}>
											{formatTime(item.occurredAt)}
										</Typography.Text>
									</div>
									<div className="truncate text-sm font-medium text-text-primary">{item.title}</div>
									{item.summary ? (
										<div className="mt-0.5 line-clamp-2 text-xs text-text-secondary">{item.summary}</div>
									) : null}
								</button>
							);
						})}
					</div>
				)}
			</div>
		</div>
	);

	return (
		<Popover
			content={popoverContent}
			trigger="click"
			placement="bottomRight"
			open={open}
			onOpenChange={setOpen}
		>
			<Badge count={unreadCount} size="small" overflowCount={99} offset={[-4, 4]}>
				<button
					type="button"
					aria-label="消息通知"
					title="消息通知"
					data-testid="topbar-notification-bell"
					className="inline-flex h-10 w-10 items-center justify-center rounded-2xl border border-border/70 bg-background text-text-primary shadow-[0_10px_24px_rgba(15,23,42,0.06)] transition-colors hover:bg-accent"
				>
					<Bell aria-hidden="true" className="h-5 w-5" />
				</button>
			</Badge>
		</Popover>
	);
}
