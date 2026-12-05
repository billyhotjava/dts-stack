import {
	Alert,
	Button,
	Checkbox,
	Col,
	DatePicker,
	Descriptions,
	Form,
	Input,
	InputNumber,
	Modal,
	Row,
	Select,
	Space,
	Spin,
	Tabs,
	Tag,
	Typography,
} from "antd";
import type { ColumnsType } from "antd/es/table";
import type { TableRowSelection } from "antd/es/table/interface";
import type { Dayjs } from "dayjs";
import { type ReactNode, useCallback, useEffect, useState } from "react";
import { toast } from "sonner";
import { actionColumn, CompactTable } from "@/components/table";
import { writeTextToClipboard } from "@/utils/clipboard";
import { formatDateTime } from "@/utils/format";
import { parseCidrLines } from "./cidr";
import {
	type ApiOption,
	type AppUpdateInput,
	type DailyStat,
	type ExternalAppDetail,
	type ExternalAppsApiError,
	type ExternalAppToken,
	externalAppsApi,
	type IssuedToken,
} from "./externalAppsApi";
import { apiLabel, DATA_LEVEL_OPTIONS, levelAbove, levelLabel, statusTag } from "./labels";

const { Text, Paragraph } = Typography;

const TTL_OPTIONS = [30, 90, 180, 365, 730].map((days) => ({ value: days, label: `${days} 天` }));

const formatTime = (value?: string | null) => formatDateTime(value) || "-";

const TOKEN_STATE: Record<string, { color: string; label: string }> = {
	ACTIVE: { color: "green", label: "有效" },
	EXPIRED: { color: "orange", label: "已过期" },
	REVOKED: { color: "default", label: "已作废" },
};

type Props = { appId: string | null; onClose: () => void; onChanged: () => void };

export function ExternalAppDetailDrawer({ appId, onClose, onChanged }: Props) {
	const [detail, setDetail] = useState<ExternalAppDetail | null>(null);
	const [error, setError] = useState<ExternalAppsApiError | null>(null);
	const [loading, setLoading] = useState(false);

	const load = useCallback(async () => {
		if (!appId) return;
		setLoading(true);
		setError(null);
		try {
			setDetail(await externalAppsApi.detail(appId));
		} catch (e) {
			setError(e as ExternalAppsApiError);
		} finally {
			setLoading(false);
		}
	}, [appId]);

	useEffect(() => {
		setDetail(null);
		void load();
	}, [load]);

	/** Every write returns the fresh detail; keep the drawer and the list in step. */
	const applied = (next: ExternalAppDetail, message: string) => {
		setDetail(next);
		toast.success(message);
		onChanged();
	};

	if (appId == null) return null;

	return (
		<section
			className="mt-4 rounded-xl border border-border bg-card p-5 shadow-xs"
			data-testid="external-app-detail-panel"
		>
			<div className="mb-4 flex flex-wrap items-center justify-between gap-2 border-b border-border pb-3">
				<h3 className="m-0 text-base font-semibold">
					{detail ? `${detail.appName}（${detail.appCode}）` : "外部应用详情"}
				</h3>
				<Space>
					{detail ? statusTag(detail.status) : null}
					<Button onClick={onClose}>返回应用列表</Button>
				</Space>
			</div>
			{error ? (
				<Alert
					type="error"
					showIcon
					message="详情加载失败"
					description={error.message}
					action={
						<Button size="small" onClick={() => void load()}>
							重试
						</Button>
					}
				/>
			) : !detail ? (
				<div className="flex justify-center py-12">
					<Spin spinning={loading} />
				</div>
			) : (
				<Tabs
					items={[
						{ key: "basic", label: "基本信息", children: <BasicTab detail={detail} onSaved={applied} /> },
						{ key: "tokens", label: "令牌", children: <TokensTab detail={detail} onSaved={applied} onIssued={load} /> },
						{ key: "grants", label: "接口授权", children: <GrantsTab detail={detail} onSaved={applied} /> },
						{ key: "ips", label: "IP 白名单", children: <IpsTab detail={detail} onSaved={applied} /> },
						{ key: "stats", label: "调用统计", children: <StatsTab appId={detail.id} catalog={detail.apiCatalog} /> },
					]}
				/>
			)}
		</section>
	);
}

type TabProps = { detail: ExternalAppDetail; onSaved: (next: ExternalAppDetail, message: string) => void };

function BasicTab({ detail, onSaved }: TabProps) {
	const [form] = Form.useForm<AppUpdateInput>();
	const [saving, setSaving] = useState(false);

	useEffect(() => {
		form.setFieldsValue({
			appName: detail.appName,
			ownerUnit: detail.ownerUnit ?? undefined,
			contact: detail.contact ?? undefined,
			status: detail.status,
			qpsLimit: detail.qpsLimit ?? null,
			maxLevel: detail.maxLevel ?? undefined,
			remark: detail.remark ?? undefined,
		});
	}, [detail, form]);

	const save = async () => {
		const values = await form.validateFields();
		setSaving(true);
		try {
			onSaved(
				await externalAppsApi.update(detail.id, {
					...values,
					qpsLimit: values.qpsLimit ?? null,
					maxLevel: values.maxLevel ?? null,
				}),
				"已保存",
			);
		} catch (e) {
			toast.error((e as ExternalAppsApiError).message);
		} finally {
			setSaving(false);
		}
	};

	return (
		<div className="space-y-4">
			<Descriptions size="small" column={2} bordered>
				<Descriptions.Item label="应用编码">{detail.appCode}</Descriptions.Item>
				<Descriptions.Item label="创建人">{detail.createdBy || "-"}</Descriptions.Item>
				<Descriptions.Item label="创建时间">{formatTime(detail.createdAt)}</Descriptions.Item>
				<Descriptions.Item label="最后修改">{`${detail.updatedBy || "-"} ${formatTime(detail.updatedAt)}`}</Descriptions.Item>
			</Descriptions>
			<Form form={form} layout="vertical">
				<Row gutter={16}>
					<Col span={12}>
						<Form.Item
							name="appName"
							label="应用名称"
							rules={[{ required: true, whitespace: true, message: "请输入应用名称" }]}
						>
							<Input maxLength={128} />
						</Form.Item>
					</Col>
					<Col span={12}>
						<Form.Item name="status" label="状态">
							<Select
								options={[
									{ value: "ACTIVE", label: "启用" },
									{ value: "DISABLED", label: "停用" },
								]}
							/>
						</Form.Item>
					</Col>
					<Col span={12}>
						<Form.Item name="ownerUnit" label="所属单位">
							<Input maxLength={128} />
						</Form.Item>
					</Col>
					<Col span={12}>
						<Form.Item name="contact" label="联系人">
							<Input maxLength={128} />
						</Form.Item>
					</Col>
					<Col span={12}>
						<Form.Item name="qpsLimit" label="每秒调用上限">
							<InputNumber min={1} max={10000} precision={0} placeholder="不填表示不限制" style={{ width: "100%" }} />
						</Form.Item>
					</Col>
					<Col span={12}>
						<Form.Item
							name="maxLevel"
							label="最高密级"
							tooltip="设置后，密级高于此级别的数据接口不能授权，调用时只返回不高于此级别的数据"
						>
							<Select allowClear placeholder="不填表示不限制" options={DATA_LEVEL_OPTIONS} />
						</Form.Item>
					</Col>
					<Col span={24}>
						<Form.Item name="remark" label="备注">
							<Input.TextArea rows={2} maxLength={500} />
						</Form.Item>
					</Col>
				</Row>
				<Button type="primary" loading={saving} onClick={() => void save()}>
					保存
				</Button>
			</Form>
		</div>
	);
}

function TokensTab({ detail, onSaved, onIssued }: TabProps & { onIssued: () => Promise<void> }) {
	const [ttlDays, setTtlDays] = useState(365);
	const [issuing, setIssuing] = useState(false);
	const [issued, setIssued] = useState<IssuedToken | null>(null);

	const issue = async () => {
		setIssuing(true);
		try {
			setIssued(await externalAppsApi.issueToken(detail.id, ttlDays));
			await onIssued();
		} catch (e) {
			toast.error((e as ExternalAppsApiError).message);
		} finally {
			setIssuing(false);
		}
	};

	const revoke = (token: ExternalAppToken) => {
		Modal.confirm({
			title: `作废令牌 …${token.tokenHint}？`,
			content: "作废后使用该令牌的调用约 1 分钟内全部被拒绝，且不能恢复。",
			okText: "作废",
			okButtonProps: { danger: true },
			onOk: async () => {
				try {
					onSaved(await externalAppsApi.revokeToken(detail.id, token.id), "令牌已作废");
				} catch (e) {
					toast.error((e as ExternalAppsApiError).message);
				}
			},
		});
	};

	const copy = async () => {
		if (!issued) return;
		if (await writeTextToClipboard(issued.token)) {
			toast.success("令牌已复制");
		} else {
			toast.error("复制失败，请手动选中复制");
		}
	};

	const columns: ColumnsType<ExternalAppToken> = [
		{ title: "令牌尾号", dataIndex: "tokenHint", render: (v) => `…${v}` },
		{
			title: "状态",
			dataIndex: "state",
			render: (v: string) => <Tag color={TOKEN_STATE[v]?.color}>{TOKEN_STATE[v]?.label ?? v}</Tag>,
		},
		{ title: "到期时间", dataIndex: "expiresAt", render: formatTime },
		{ title: "发放人", dataIndex: "createdBy", render: (v) => v || "-" },
		{ title: "发放时间", dataIndex: "createdAt", render: formatTime },
		{ title: "作废人", dataIndex: "revokedBy", render: (v) => v || "-" },
		actionColumn<ExternalAppToken>((record) => [
			{
				key: "revoke",
				label: "作废",
				danger: true,
				disabled: record.state !== "ACTIVE",
				tooltip: record.state === "REVOKED" ? "令牌已作废" : record.state === "EXPIRED" ? "令牌已过期" : undefined,
				onClick: () => revoke(record),
			},
		]),
	];

	return (
		<div className="space-y-4">
			<Space wrap>
				<Text>有效期</Text>
				<Select value={ttlDays} options={TTL_OPTIONS} onChange={setTtlDays} style={{ width: 110 }} />
				<Button type="primary" loading={issuing} onClick={() => void issue()}>
					发放令牌
				</Button>
				<Text type="secondary">令牌只在发放时显示一次，DTS 不保存明文。</Text>
			</Space>
			<CompactTable
				rowKey={(r) => r.id}
				columns={columns}
				dataSource={detail.tokens}
				locale={{ emptyText: "尚未发放令牌" }}
			/>
			<Modal
				open={issued != null}
				title="新令牌（只显示这一次）"
				onCancel={() => setIssued(null)}
				maskClosable={false}
				footer={[
					<Button key="copy" type="primary" onClick={() => void copy()}>
						复制令牌
					</Button>,
					<Button key="close" onClick={() => setIssued(null)}>
						我已妥善保存
					</Button>,
				]}
			>
				<Alert type="warning" showIcon message="关闭后无法再次查看，请立即复制并通过安全渠道交给对方系统管理员。" />
				<Paragraph className="mt-3" copyable={false}>
					<pre className="whitespace-pre-wrap break-all rounded bg-muted p-3 text-xs" data-testid="issued-token">
						{issued?.token}
					</pre>
				</Paragraph>
				<Text type="secondary">到期时间：{formatTime(issued?.expiresAt)}</Text>
			</Modal>
		</div>
	);
}

type ProductGrant = NonNullable<ExternalAppDetail["productGrants"]>[number];

function SectionTitle({ title, extra }: { title: string; extra?: ReactNode }) {
	return (
		<div className="mb-2 flex items-center justify-between gap-2">
			<Text strong>{title}</Text>
			{extra}
		</div>
	);
}

function inferApiOptionGroup(code: string): ApiOption["group"] {
	if (code.startsWith("metadata.")) return "METADATA";
	if (code.startsWith("dict.")) return "DICT";
	if (code.startsWith("data.")) return "DATA";
	return "MDM";
}

function GrantsTab({ detail, onSaved }: TabProps) {
	const [selected, setSelected] = useState<string[]>(detail.grants);
	const [writeSelected, setWriteSelected] = useState<string[]>(detail.writeGrants ?? []);
	const [saving, setSaving] = useState(false);
	const [product, setProduct] = useState<string>();
	const [expiry, setExpiry] = useState<Dayjs | null>(null);
	useEffect(() => setSelected(detail.grants), [detail.grants]);
	useEffect(() => setWriteSelected(detail.writeGrants ?? []), [detail.writeGrants]);

	const options: ApiOption[] = detail.apiOptions?.length
		? detail.apiOptions
		: Object.entries(detail.apiCatalog ?? {}).map(([code, name]) => ({
				code,
				name,
				group: inferApiOptionGroup(code),
				available: true,
			}));
	const mdm = options.filter((option) => option.group === "MDM");
	const metadata = options.filter((option) => option.group === "METADATA");
	const dict = options.filter((option) => option.group === "DICT");
	const data = options.filter((option) => option.group === "DATA");
	const products = Object.entries(detail.productOptions ?? {}).map(([value, label]) => ({ value, label }));
	const catalogAvailable = detail.dataCatalogAvailable === true;
	const canChooseProduct = catalogAvailable && products.length > 0;
	const selectedSet = new Set(selected);
	const effectiveWriteCodes = writeSelected.filter((code) => selectedSet.has(code));

	const save = async () => {
		setSaving(true);
		try {
			onSaved(await externalAppsApi.replaceGrants(detail.id, selected, effectiveWriteCodes), "接口授权已保存");
		} catch (e) {
			toast.error((e as ExternalAppsApiError).message);
		} finally {
			setSaving(false);
		}
	};

	const toggleWrite = (code: string, checked: boolean) => {
		setWriteSelected((current) => {
			if (checked) {
				return current.includes(code) ? current : [...current, code];
			}
			return current.filter((item) => item !== code);
		});
	};

	const changeGrant = async (id: string, revoke = false) => {
		setSaving(true);
		try {
			const updated = revoke
				? await externalAppsApi.revokeProduct(detail.id, id)
				: await externalAppsApi.grantProduct(detail.id, id, expiry?.toISOString());
			onSaved(updated, revoke ? "已取消产品授权" : "产品授权已保存");
			if (!revoke) {
				setProduct(undefined);
				setExpiry(null);
			}
		} catch (error) {
			toast.error((error as Error).message);
		} finally {
			setSaving(false);
		}
	};

	// Granted items stay selectable so they can be removed; new ones must be published and within the level.
	const selectable = (option: ApiOption) =>
		detail.grants.includes(option.code) ||
		(option.available &&
			!levelAbove(option.level, detail.maxLevel) &&
			!(option.group === "DATA" && detail.dataCatalogAvailable === false));

	const selection = (group: ApiOption[]): TableRowSelection<ApiOption> => {
		const codes = new Set(group.map((option) => option.code));
		return {
			selectedRowKeys: selected,
			preserveSelectedRowKeys: true,
			getCheckboxProps: (option) => ({ disabled: !selectable(option) }),
			// Each table only changes its own rows; grants from the other tables (or no longer listed) are kept.
			onChange: (keys) => {
				const nextGroupKeys = new Set(keys.map(String).filter((code) => codes.has(code)));
				setSelected((current) => [
					...current.filter((code) => !codes.has(code)),
					...Array.from(nextGroupKeys),
				]);
				setWriteSelected((current) =>
					current.filter((code) => !codes.has(code) || nextGroupKeys.has(code)),
				);
			},
		};
	};

	const stateTags = (option: ApiOption) => {
		const tags = [
			!option.available ? (
				<Tag key="offline" color="orange">
					已下线
				</Tag>
			) : null,
			levelAbove(option.level, detail.maxLevel) ? (
				<Tag key="level" color="red">
					高于应用最高密级
				</Tag>
			) : null,
		].filter(Boolean);
		return tags.length ? <Space size={4}>{tags}</Space> : <Text type="secondary">可授权</Text>;
	};

	const apiColumns = (withLevel: boolean, withWrite = false): ColumnsType<ApiOption> => [
		{ title: "接口名称", dataIndex: "name", width: 180 },
		{ title: "编码", dataIndex: "code", render: (v: string) => <Text type="secondary">{v}</Text> },
		...(withLevel
			? [{ title: "密级", dataIndex: "level", width: 84, render: (v: string | null) => <Tag>{levelLabel(v)}</Tag> }]
			: []),
		{
			title: "状态",
			key: "state",
			width: 150,
			sorter: false,
			render: (_: unknown, option: ApiOption) => stateTags(option),
		},
		...(withWrite
			? [
					{
						title: "写入权限",
						key: "allowWrite",
						width: 120,
						sorter: false,
						render: (_: unknown, option: ApiOption) => {
							const isSelected = selectedSet.has(option.code);
							const isWriteChecked = isSelected && writeSelected.includes(option.code);
							const wasWriteGranted = (detail.writeGrants ?? []).includes(option.code);
							if (!option.allowWrite && !wasWriteGranted) {
								return <Text type="secondary">仅只读</Text>;
							}
							const canToggleWrite =
								isSelected &&
								(wasWriteGranted ||
									(option.available &&
										!levelAbove(option.level, detail.maxLevel) &&
										detail.dataCatalogAvailable !== false));
							return (
								<Checkbox
									data-testid={`write-grant-${option.code}`}
									checked={isWriteChecked}
									disabled={!canToggleWrite}
									onChange={(event) => toggleWrite(option.code, event.target.checked)}
								>
									允许写入
								</Checkbox>
							);
						},
					},
				]
			: []),
	];

	const productColumns: ColumnsType<ProductGrant> = [
		{
			title: "数据产品",
			dataIndex: "productCode",
			render: (code: string, grant) => (
				<Space size={6}>
					<span>{detail.productOptions?.[grant.productId] ?? code}</span>
					<Text type="secondary">{code}</Text>
				</Space>
			),
		},
		{
			title: "到期时间",
			dataIndex: "expiresAt",
			width: 180,
			render: (v?: string) => (v ? formatDateTime(v) : "长期有效"),
		},
		actionColumn<ProductGrant>((grant) => [
			{
				key: "revoke",
				label: "取消授权",
				danger: true,
				disabled: saving,
				onClick: () => void changeGrant(grant.productId, true),
			},
		]),
	];

	return (
		<div className="space-y-6">
			<section>
				<SectionTitle title="主数据" />
				<CompactTable<ApiOption>
					rowKey="code"
					columns={apiColumns(false)}
					dataSource={mdm}
					rowSelection={selection(mdm)}
					pagination={false}
					locale={{ emptyText: "没有可授权的主数据接口" }}
				/>
			</section>
			<section>
				<SectionTitle title="元数据服务" />
				<CompactTable<ApiOption>
					rowKey="code"
					columns={apiColumns(false)}
					dataSource={metadata}
					rowSelection={selection(metadata)}
					pagination={false}
					locale={{ emptyText: "没有可授权的元数据服务接口" }}
				/>
			</section>
			<section>
				<SectionTitle title="数据字典服务" />
				<CompactTable<ApiOption>
					rowKey="code"
					columns={apiColumns(false)}
					dataSource={dict}
					rowSelection={selection(dict)}
					pagination={false}
					locale={{ emptyText: "没有可授权的数据字典服务接口" }}
				/>
			</section>
			<section>
				<SectionTitle title="数据 API" />
				{detail.dataCatalogAvailable === false ? (
					<Alert
						className="mb-2"
						type="warning"
						showIcon
						message="数据 API 目录暂不可用，暂时不能新增数据接口授权；已有授权可以保留或取消。"
					/>
				) : null}
				<CompactTable<ApiOption>
					rowKey="code"
					columns={apiColumns(true, true)}
					dataSource={data}
					rowSelection={selection(data)}
					locale={{ emptyText: catalogAvailable ? "没有已发布的数据 API" : "暂无数据" }}
				/>
			</section>
			<div className="flex items-center gap-3">
				<Button type="primary" loading={saving} onClick={() => void save()}>
					保存授权
				</Button>
				<Text type="secondary">
					已选 {selected.length} 个接口
					{effectiveWriteCodes.length > 0 ? `（含 ${effectiveWriteCodes.length} 个写入授权）` : ""}
					；勾选或取消后需保存才生效。
				</Text>
			</div>
			<section>
				<SectionTitle title="数据产品" />
				{!catalogAvailable ? (
					<Alert
						className="mb-3"
						type="warning"
						showIcon
						message="产品目录暂不可用，暂时无法新增产品授权。已有授权仍可取消。"
					/>
				) : products.length === 0 ? (
					<Alert
						className="mb-3"
						type="info"
						showIcon
						message="暂无可授权的数据产品，请先在「数据产品」中发布成员接口。"
					/>
				) : (
					<Alert className="mb-3" type="info" showIcon message="审批系统未接入，授予和取消直接生效。" />
				)}
				<div className="mb-3 flex flex-wrap items-center gap-2">
					<Select
						placeholder="选择数据产品"
						style={{ width: 240 }}
						value={product}
						onChange={setProduct}
						options={products}
						disabled={!canChooseProduct || saving}
					/>
					<DatePicker
						showTime
						format="YYYY-MM-DD HH:mm"
						placeholder="到期时间（不填为长期有效）"
						style={{ width: 240 }}
						value={expiry}
						onChange={setExpiry}
						disabled={!canChooseProduct || saving}
					/>
					<Button
						type="primary"
						ghost
						disabled={!products.some((option) => option.value === product) || !catalogAvailable || saving}
						onClick={() => product && void changeGrant(product)}
					>
						授予产品
					</Button>
				</div>
				<CompactTable<ProductGrant>
					rowKey="productId"
					columns={productColumns}
					dataSource={detail.productGrants ?? []}
					pagination={false}
					locale={{ emptyText: "尚未授予数据产品" }}
				/>
			</section>
		</div>
	);
}

function IpsTab({ detail, onSaved }: TabProps) {
	const [text, setText] = useState(detail.cidrs.join("\n"));
	const [saving, setSaving] = useState(false);
	useEffect(() => setText(detail.cidrs.join("\n")), [detail.cidrs]);
	const parsed = parseCidrLines(text);

	const save = async () => {
		if (parsed.errors.length) return;
		setSaving(true);
		try {
			onSaved(await externalAppsApi.replaceIps(detail.id, parsed.values), "IP 白名单已保存");
		} catch (e) {
			toast.error((e as ExternalAppsApiError).message);
		} finally {
			setSaving(false);
		}
	};

	return (
		<div className="space-y-3">
			{detail.cidrs.length === 0 ? (
				<Alert type="warning" showIcon message="未配置 IP 白名单时，该应用的所有调用都会被拒绝。" />
			) : null}
			<Text type="secondary">每行一个 IP 或网段，例如 10.1.2.3 或 10.1.2.0/24；不允许 0.0.0.0/0。</Text>
			<Input.TextArea
				rows={8}
				value={text}
				onChange={(e) => setText(e.target.value)}
				placeholder={"10.1.2.3\n10.1.3.0/24"}
			/>
			{parsed.errors.length ? (
				<Alert
					type="error"
					showIcon
					message="以下条目格式不正确"
					description={
						<ul className="m-0 pl-4" data-testid="cidr-errors">
							{parsed.errors.map((e) => (
								<li key={`${e.line}-${e.value}`}>
									第 {e.line} 项「{e.value}」：{e.reason}
								</li>
							))}
						</ul>
					}
				/>
			) : null}
			<Button type="primary" loading={saving} disabled={parsed.errors.length > 0} onClick={() => void save()}>
				保存白名单
			</Button>
		</div>
	);
}

function StatsTab({ appId, catalog }: { appId: string; catalog?: Record<string, string> }) {
	const [days, setDays] = useState(7);
	const [items, setItems] = useState<DailyStat[] | null>(null);
	const [error, setError] = useState<ExternalAppsApiError | null>(null);

	useEffect(() => {
		let cancelled = false;
		setItems(null);
		setError(null);
		externalAppsApi
			.stats(appId, days)
			.then((view) => !cancelled && setItems(view.items))
			.catch((e) => !cancelled && setError(e as ExternalAppsApiError));
		return () => {
			cancelled = true;
		};
	}, [appId, days]);

	const columns: ColumnsType<DailyStat> = [
		{ title: "日期", dataIndex: "day", width: 120 },
		{ title: "接口", dataIndex: "apiCode", render: (v: string) => apiLabel(v, catalog) },
		{ title: "调用次数", dataIndex: "calls", width: 100 },
		{ title: "其中被拒绝", dataIndex: "denied", width: 110 },
	];

	return (
		<div className="space-y-3">
			<Space>
				<Text>最近</Text>
				<Select
					value={days}
					onChange={setDays}
					style={{ width: 100 }}
					options={[7, 30, 90].map((d) => ({ value: d, label: `${d} 天` }))}
				/>
				<Text type="secondary">统计约每 10 秒写入一次，被拒绝包括令牌、IP、授权、限流和参数错误。</Text>
			</Space>
			{error ? (
				<Alert type="error" showIcon message={error.message} />
			) : (
				<CompactTable
					rowKey={(r) => `${r.day}-${r.apiCode}`}
					columns={columns}
					dataSource={items ?? []}
					loading={items == null}
					locale={{ emptyText: "所选时间内没有调用" }}
				/>
			)}
		</div>
	);
}
