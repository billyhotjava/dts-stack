import { Alert, Button, Card, DatePicker, Form, Input, Modal, Select, Space, Tag } from "antd";
import type { ColumnsType } from "antd/es/table";
import dayjs from "dayjs";
import { useCallback, useEffect, useMemo, useRef, useState } from "react";
import { useNavigate, useSearchParams } from "react-router";
import { toast } from "sonner";
import { listAirflowJobs } from "@/api/platformApi";
import opsService, { type OpsBackfill } from "@/api/services/opsService";
import { buildJourneyUrl, JourneyContextBar } from "@/components/journey";
import { PageHeader } from "@/components/page-header";
import { actionColumn, appendDetailAction, CompactTable, RecordDetailDrawer } from "@/components/table";
import { instanceStatusColor, instanceStatusLabel, isManagedModelDag } from "./opsRunPresentation";

const { RangePicker } = DatePicker;

type AirflowJob = { dagId: string; name?: string };

const formatDate = (value?: string) => {
	if (!value) return "-";
	const date = new Date(value);
	return Number.isNaN(date.valueOf()) ? value : date.toLocaleString();
};

export default function OpsBackfillPage() {
	const navigate = useNavigate();
	const [searchParams] = useSearchParams();
	const journeyRoute = (route: string) => buildJourneyUrl(route, searchParams);
	const [records, setRecords] = useState<OpsBackfill[]>([]);
	const [jobs, setJobs] = useState<AirflowJob[]>([]);
	const [loading, setLoading] = useState(false);
	const [modalOpen, setModalOpen] = useState(false);
	const [submitting, setSubmitting] = useState(false);
	const submittingRef = useRef(false);
	const [failure, setFailure] = useState("");
	const requestedDagId = searchParams.get("dagId") || "";
	const managedModel = isManagedModelDag(requestedDagId);
	const [detailRow, setDetailRow] = useState<OpsBackfill | null>(null);
	const [form] = Form.useForm();

	const jobOptions = useMemo(
		() =>
			jobs
				.filter((job) => !isManagedModelDag(job.dagId))
				.map((job) => ({ label: job.name || job.dagId, value: job.dagId })),
		[jobs],
	);

	const loadBackfills = useCallback(async () => {
		setLoading(true);
		setFailure("");
		try {
			const list = await opsService.backfills();
			setRecords(Array.isArray(list) ? (list as OpsBackfill[]) : []);
		} catch {
			setFailure("补数记录读取失败，请重新读取。");
		} finally {
			setLoading(false);
		}
	}, []);

	const loadJobs = useCallback(async () => {
		try {
			const list = await listAirflowJobs(200);
			setJobs(Array.isArray(list) ? (list as AirflowJob[]) : []);
		} catch {
			// handled by global interceptor
		}
	}, []);

	useEffect(() => {
		void loadBackfills();
		void loadJobs();
	}, [loadBackfills, loadJobs]);

	const openModal = () => {
		form.resetFields();
		if (requestedDagId && !managedModel) form.setFieldsValue({ dagId: requestedDagId });
		setModalOpen(true);
	};

	const saveBackfill = async () => {
		if (submittingRef.current) return;
		submittingRef.current = true;
		setSubmitting(true);
		try {
			const values = await form.validateFields();
			const [from, to] = values.range || [];
			await opsService.createBackfill({
				dagId: values.dagId,
				dateFrom: from ? dayjs(from).format("YYYY-MM-DD") : undefined,
				dateTo: to ? dayjs(to).format("YYYY-MM-DD") : undefined,
				note: values.note,
			});
			toast.success("补数任务已提交");
			setModalOpen(false);
			await loadBackfills();
		} catch (error: any) {
			if (error?.errorFields) return;
			// API errors handled by global interceptor
		} finally {
			submittingRef.current = false;
			setSubmitting(false);
		}
	};

	const baseColumns: ColumnsType<OpsBackfill> = [
		{ title: "DAG", dataIndex: "dagId", render: (v) => v || "-" },
		{
			title: "日期范围",
			dataIndex: "dateFrom",
			render: (_, record) => `${record.dateFrom || "-"} ~ ${record.dateTo || "-"}`,
		},
		{
			title: "状态",
			dataIndex: "status",
			render: (v) => <Tag color={instanceStatusColor(v)}>{instanceStatusLabel(v)}</Tag>,
		},
		{
			title: "触发时间",
			dataIndex: "triggeredAt",
			render: (v) => formatDate(v),
			sorter: (a, b) => {
				const ta = a.triggeredAt ? new Date(a.triggeredAt as any).getTime() : 0;
				const tb = b.triggeredAt ? new Date(b.triggeredAt as any).getTime() : 0;
				return ta - tb;
			},
		},
		{ title: "外部运行ID", dataIndex: "externalRunId", render: (v) => v || "-" },
		{ title: "备注", dataIndex: "message", render: (v) => v || "-" },
		actionColumn<OpsBackfill>(
			(record) => [
				{
					key: "source-task",
					label: "定位运行实例",
					onClick: () =>
						navigate(
							journeyRoute(`/ops/instances?entryKey=AIRFLOW_DAG&keyword=${encodeURIComponent(record.dagId || "")}`),
						),
				},
				{
					key: "instance",
					label: "查看实例",
					onClick: () =>
						navigate(
							journeyRoute(
								`/ops/instances?runId=${encodeURIComponent(record.externalRunId || record.id)}&dagId=${encodeURIComponent(record.dagId)}`,
							),
						),
				},
				{
					key: "log",
					label: "查看日志",
					onClick: () =>
						navigate(
							journeyRoute(
								`/ops/logs?entryKey=AIRFLOW_DAG&runId=${encodeURIComponent(record.externalRunId || record.id)}&dagId=${encodeURIComponent(record.dagId)}`,
							),
						),
				},
			],
			{ width: 260 },
		),
	];

	const columns = appendDetailAction(baseColumns, (row) => setDetailRow(row));

	return (
		<div className="space-y-6 px-6 py-6">
			<JourneyContextBar stage="evidence" />
			<PageHeader
				title="补数管理"
				actions={
					<Space wrap>
						<Button onClick={() => navigate("/ops/instances")}>查看实例</Button>
						<Button onClick={() => navigate("/ops/logs")}>查看日志</Button>
						<Button type="primary" onClick={openModal} disabled={managedModel}>
							新建补数
						</Button>
					</Space>
				}
			/>
			<Card
				extra={
					<Button type="primary" onClick={openModal} disabled={managedModel}>
						新建补数
					</Button>
				}
			>
				{managedModel ? (
					<Alert
						type="warning"
						showIcon
						message="模型加工任务请通过调度计划重新运行，当前不支持按历史日期补数。"
						action={<Button onClick={() => navigate("/ops/instances?tab=schedule")}>前往调度计划</Button>}
						style={{ marginBottom: 12 }}
					/>
				) : null}
				{failure ? (
					<Alert
						type="error"
						showIcon
						message={failure}
						action={<Button onClick={() => void loadBackfills()}>重新读取</Button>}
						style={{ marginBottom: 12 }}
					/>
				) : null}
				<Alert
					className="mb-4"
					type="info"
					showIcon
					message="影响说明"
					description="补数将提交所选任务和日期范围；具体处理范围以任务配置及运行结果为准。请确认下游资产和报表可接受重新加工。"
				/>
				<CompactTable<OpsBackfill>
					rowKey={(record) => record.id}
					columns={columns}
					dataSource={records}
					loading={loading}
				/>
			</Card>
			<RecordDetailDrawer<OpsBackfill>
				open={detailRow !== null}
				onClose={() => setDetailRow(null)}
				record={detailRow}
				columns={baseColumns}
				title="补数详情"
			/>

			<Modal
				open={modalOpen}
				title="新建补数任务"
				onCancel={() => {
					if (!submitting) setModalOpen(false);
				}}
				onOk={saveBackfill}
				okText="提交"
				confirmLoading={submitting}
				cancelButtonProps={{ disabled: submitting }}
				destroyOnClose
			>
				<Form form={form} layout="vertical">
					<Form.Item label="任务 DAG" name="dagId" rules={[{ required: true, message: "请选择任务" }]}>
						<Select options={jobOptions} showSearch optionFilterProp="label" />
					</Form.Item>
					<Form.Item label="日期范围" name="range" rules={[{ required: true, message: "请选择范围" }]}>
						<RangePicker />
					</Form.Item>
					<Form.Item label="备注" name="note">
						<Input.TextArea rows={3} />
					</Form.Item>
				</Form>
			</Modal>
		</div>
	);
}
