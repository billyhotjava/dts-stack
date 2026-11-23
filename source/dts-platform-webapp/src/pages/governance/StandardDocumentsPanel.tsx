import { Alert, Button, Card, Form, Input, Modal, Space } from "antd";
import { useEffect, useState } from "react";
import { actionColumn, CompactTable } from "@/components/table";
import { StandardDocumentFiles } from "./StandardDocumentFiles";
import {
	createDocumentGroup,
	type DocumentGroup,
	type DocumentGroups,
	listDocumentGroups,
} from "./standardDocumentsApi";

export function StandardDocumentsPanel({
	canManage,
	hideHeader = false,
	createSignal = 0,
}: {
	canManage: boolean;
	hideHeader?: boolean;
	createSignal?: number;
}) {
	const [request, setRequest] = useState({ keyword: "", page: 0, size: 10 });
	const { page, size } = request;
	const [data, setData] = useState<DocumentGroups>({ content: [], total: 0 });
	const [loading, setLoading] = useState(false);
	const [error, setError] = useState("");
	const [creating, setCreating] = useState(false);
	const [saving, setSaving] = useState(false);
	const [saveError, setSaveError] = useState("");
	const [selected, setSelected] = useState<DocumentGroup | null>(null);
	const [form] = Form.useForm<{ code: string; name: string; domain?: string; version: string }>();

	useEffect(() => {
		if (createSignal > 0 && canManage) {
			form.resetFields();
			setSaveError("");
			setCreating(true);
		}
	}, [canManage, createSignal, form]);
	useEffect(() => {
		let active = true;
		setLoading(true);
		setError("");
		void listDocumentGroups(request.keyword, request.page, request.size)
			.then((next) => {
				if (active) setData(next);
			})
			.catch((cause) => {
				if (active) setError(cause instanceof Error ? cause.message : "标准文件分组读取失败");
			})
			.finally(() => {
				if (active) setLoading(false);
			});
		return () => {
			active = false;
		};
	}, [request]);
	const save = async (values: { code: string; name: string; domain?: string; version: string }) => {
		setSaving(true);
		setSaveError("");
		try {
			await createDocumentGroup(values);
		} catch (cause) {
			setSaveError(cause instanceof Error ? cause.message : "标准分组保存失败");
			setSaving(false);
			return;
		}
		setSaving(false);
		setCreating(false);
		form.resetFields();
		setRequest((current) => ({ ...current }));
	};
	const columns = [
		{ title: "标准编码", dataIndex: "code" },
		{ title: "标准名称", dataIndex: "name" },
		{ title: "分类", dataIndex: "domain", render: (value?: string) => value || "—" },
		{ title: "当前版本", dataIndex: "currentVersion", render: (value?: string) => value || "—" },
		actionColumn<DocumentGroup>((row) => [{ key: "files", label: "文件管理", onClick: () => setSelected(row) }]),
	];
	return (
		<Card
			title={hideHeader ? undefined : "标准文件"}
			extra={
				hideHeader ? undefined : (
					<Button
						type="primary"
						disabled={!canManage}
						onClick={() => {
							form.resetFields();
							setSaveError("");
							setCreating(true);
						}}
					>
						新建分组
					</Button>
				)
			}
		>
			<p className="mb-4 text-sm text-text-secondary">按对应标准管理制度、规范和说明文件，保留上传版本与历史文件。</p>
			<Space wrap style={{ marginBottom: 16 }}>
				<Input.Search
					aria-label="搜索标准文件分组"
					placeholder="搜索标准编码或名称"
					allowClear
					style={{ width: 260, maxWidth: "100%" }}
					onSearch={(value) => {
						setRequest((current) => ({ ...current, keyword: value, page: 0 }));
					}}
				/>
				<Button onClick={() => setRequest((current) => ({ ...current }))} disabled={loading}>
					刷新
				</Button>
			</Space>
			{error ? (
				<Alert
					type="error"
					showIcon
					message="标准文件分组读取失败"
					description={error}
					action={<Button onClick={() => setRequest((current) => ({ ...current }))}>重试</Button>}
				/>
			) : (
				<CompactTable<DocumentGroup>
					rowKey="id"
					columns={columns}
					dataSource={data.content}
					loading={loading}
					scroll={{ x: 640 }}
					locale={{ emptyText: "暂无标准文件分组" }}
					pagination={{
						current: page + 1,
						pageSize: size,
						total: data.total,
						showSizeChanger: true,
						pageSizeOptions: [10, 20, 50],
						onChange: (next, nextSize) => {
							setRequest((current) => ({ ...current, page: nextSize !== size ? 0 : next - 1, size: nextSize }));
						},
					}}
				/>
			)}
			<Modal
				title="新建标准文件分组"
				okText="保存"
				cancelText="取消"
				open={creating}
				confirmLoading={saving}
				okButtonProps={{ disabled: !canManage }}
				onCancel={() => setCreating(false)}
				onOk={() => form.submit()}
			>
				<Form form={form} layout="vertical" initialValues={{ version: "v1" }} onFinish={(values) => void save(values)}>
					<Form.Item
						name="code"
						label="标准编码"
						rules={[
							{ required: true, message: "请填写标准编码" },
							{ pattern: /^[A-Za-z][A-Za-z0-9_-]{0,63}$/, message: "使用字母开头的字母、数字、下划线或短横线" },
						]}
					>
						<Input />
					</Form.Item>
					<Form.Item name="name" label="标准名称" rules={[{ required: true, message: "请填写标准名称" }]}>
						<Input />
					</Form.Item>
					<Form.Item name="domain" label="分类">
						<Input />
					</Form.Item>
					<Form.Item name="version" label="标准版本" rules={[{ required: true, message: "请填写标准版本" }]}>
						<Input />
					</Form.Item>
				</Form>
				{saveError ? <Alert type="error" message={saveError} /> : null}
			</Modal>
			{selected ? (
				<StandardDocumentFiles
					key={selected.id}
					group={selected}
					canManage={canManage}
					onClose={() => setSelected(null)}
				/>
			) : null}
		</Card>
	);
}
