import { Alert, Button, Space, Col, Form, Input, Modal, Row, Select } from "antd";
import { useEffect, useRef, useState } from "react";
import { toast } from "sonner";
import {
	createDataProduct,
	type DataProductDetail,
	type DataProductInput,
	type MemberSharing,
	type SharedField,
	type CatalogAssetV2Query,
	getMemberFields,
	listDomains,
	listCatalogAssetsV2,
	listIndicators,
	updateDataProduct,
} from "@/api/platformApi";
import type { DeptDto } from "@/api/services/deptService";
import { AssetTagFilter } from "@/components/catalog/tags/AssetTagFilter";
import { levelText, PRODUCT_LEVEL_OPTIONS } from "./labels";

const CODE_PATTERN = /^[A-Za-z0-9][A-Za-z0-9_.-]{1,63}$/;
const SEARCH_SIZE = 20;

type Option = { value: string; label: string };

type FormValues = {
	name: string;
	code?: string;
	ownerDept?: string;
	classification?: string;
	freshnessSla?: string;
	description?: string;
	assetIds: string[];
	indicatorIds: string[];
};

type Props = {
	open: boolean;
	/** Null when creating; the current detail when editing (its members seed the selects). */
	editing: DataProductDetail | null;
	departments: DeptDto[] | null;
	onClose: () => void;
	onSaved: (detail: DataProductDetail, created: boolean) => void;
};

const assetOption = (asset: Record<string, unknown>): Option | null => {
	const id = String(asset.id ?? "").trim();
	if (!id) return null;
	const name = String(asset.displayName || asset.table || asset.fqn || id);
	const meta = [asset.warehouseLayer, asset.classification ? levelText(String(asset.classification)) : null]
		.filter(Boolean)
		.join(" · ");
	return { value: id, label: meta ? `${name}（${meta}）` : name };
};

const indicatorOption = (indicator: Record<string, unknown>): Option | null => {
	const id = String(indicator.id ?? "").trim();
	if (!id) return null;
	const code = String(indicator.code ?? "");
	const name = String(indicator.name || code || id);
	return { value: id, label: code ? `${name}（${code}）` : name };
};

/** Remote search for a member select; keeps the options of already chosen members so their names stay visible. */
function useRemoteOptions(fetch: (keyword: string) => Promise<Option[]>, seed: Option[]) {
	const [options, setOptions] = useState<Option[]>(seed);
	const [loading, setLoading] = useState(false);
	const timer = useRef<ReturnType<typeof setTimeout>>();
	const seedRef = useRef(seed);
	seedRef.current = seed;

	const search = (keyword: string) => {
		if (timer.current) clearTimeout(timer.current);
		timer.current = setTimeout(async () => {
			setLoading(true);
			try {
				const found = await fetch(keyword.trim());
				const merged = new Map(seedRef.current.map((o) => [o.value, o]));
				for (const o of found) merged.set(o.value, o);
				setOptions([...merged.values()]);
			} catch {
				// the shared request client shows the error; the current options stay usable
			} finally {
				setLoading(false);
			}
		}, 300);
	};

	useEffect(() => {
		setOptions(seed);
	}, [seed]);

	return { options, loading, search };
}

export function DataProductFormModal({ open, editing, departments, onClose, onSaved }: Props) {
	const [form] = Form.useForm<FormValues>();
	const [saving, setSaving] = useState(false);
	const [assetSeed, setAssetSeed] = useState<Option[]>([]);
	const [indicatorSeed, setIndicatorSeed] = useState<Option[]>([]);

	const [filters, setFilters] = useState<CatalogAssetV2Query>({});
	const [domains, setDomains] = useState<Option[]>([]);
	const [selecting, setSelecting] = useState(false);
	const selectionVersion = useRef(0);
	useEffect(() => {
		setSelecting(false);
		return () => {
			selectionVersion.current++;
		};
	}, [open, editing]);
	const [sharing, setSharing] = useState<Record<string, MemberSharing>>({});
	const [fieldAsset, setFieldAsset] = useState<string>();
	const [fields, setFields] = useState<SharedField[]>([]);
	const selectedMembers: string[] = Form.useWatch("assetIds", form) ?? [];
	const productLevel: string | undefined = Form.useWatch("classification", form);
	useEffect(() => {
		if (!open) return;
		let active = true;
		listDomains(0, 200)
			.then((page: any) => {
				if (active)
					setDomains((page?.content ?? []).map((d: { id: string; name: string }) => ({ value: d.id, label: d.name })));
			})
			.catch((e) => toast.error(String(e)));
		return () => {
			active = false;
		};
	}, [open]);
	useEffect(() => {
		let active = true;
		setFields([]);
		if (open && fieldAsset)
			getMemberFields(fieldAsset)
				.then((rows) => {
					if (active) setFields(rows);
				})
				.catch((e) => {
					if (active) toast.error(String(e));
				});
		return () => {
			active = false;
		};
	}, [open, fieldAsset]);
	const selectAll = async () => {
		const version = ++selectionVersion.current;
		setSelecting(true);
		try {
			const found: Option[] = [];
			for (let page = 0; ; page++) {
				const result = await listCatalogAssetsV2({ ...filters, page, size: 100 });
				if (version !== selectionVersion.current) return;
				if (result.total == null || !result.content) throw new Error("资产目录未返回完整分页信息");
				if (result.total > 500) throw new Error("筛选结果超过 500 个，请缩小筛选范围");
				const batch = result.content.map(assetOption).filter((o): o is Option => o !== null);
				found.push(...batch);
				if (found.length >= result.total) break;
				if (!batch.length || page >= 499) throw new Error("资产目录已变化，请重新选择");
			}
			const ids = [...new Set([...(form.getFieldValue("assetIds") ?? []), ...found.map((o) => o.value)])];
			if (ids.length + (form.getFieldValue("indicatorIds")?.length ?? 0) > 500)
				throw new Error("成员和指标合计不能超过 500 个");
			setAssetSeed([...new Map([...assets.options, ...found].map((o) => [o.value, o])).values()]);
			form.setFieldValue("assetIds", ids);
			toast.success(`已选中 ${ids.length} 个成员资产`);
		} catch (error) {
			if (version === selectionVersion.current) toast.error(error instanceof Error ? error.message : "选择资产失败");
		} finally {
			if (version === selectionVersion.current) setSelecting(false);
		}
	};
	const config = fieldAsset ? sharing[fieldAsset] : undefined;
	const originalCode = editing?.assets.find((a) => a.id === fieldAsset)?.apiCode;
	const codeLockedForMember =
		!!originalCode && editing?.apis.some((api) => api.sharedByProduct && api.code === originalCode);
	const selectedFields = config?.fields ?? fields.map((f) => f.name);
	const updateConfig = (change: MemberSharing) => {
		if (fieldAsset) setSharing((prev) => ({ ...prev, [fieldAsset]: { ...prev[fieldAsset], ...change } }));
	};

	const assets = useRemoteOptions(async (keyword) => {
		const page = await listCatalogAssetsV2({
			...filters,
			keyword: keyword || filters.keyword,
			page: 0,
			size: SEARCH_SIZE,
		});
		return (page?.content ?? []).map(assetOption).filter((o): o is Option => o !== null);
	}, assetSeed);
	const indicators = useRemoteOptions(async (keyword) => {
		const page: any = await listIndicators({ keyword: keyword || undefined, page: 0, size: SEARCH_SIZE });
		const content: Record<string, unknown>[] = Array.isArray(page?.content) ? page.content : [];
		return content.map(indicatorOption).filter((o): o is Option => o !== null);
	}, indicatorSeed);

	// biome-ignore lint/correctness/useExhaustiveDependencies: the form is reset only when the modal opens or the edited product changes.
	useEffect(() => {
		if (!open) return;
		const product = editing?.product;
		setFilters({});
		setFieldAsset(undefined);
		setSharing(
			Object.fromEntries(
				(editing?.assets ?? [])
					.filter((a) => a.available)
					.map((a) => [a.id, { fields: a.sharedFields, sortColumn: a.sortColumn, apiCode: a.apiCode }]),
			),
		);
		setAssetSeed(
			(editing?.assets ?? []).map((a) => ({
				value: a.id,
				label: a.available ? a.name || a.id : "已删除或无权查看的资产",
			})),
		);
		setIndicatorSeed(
			(editing?.indicators ?? []).map((i) => ({
				value: i.id,
				label: i.available ? `${i.name || i.code}（${i.code}）` : "已删除的指标",
			})),
		);
		form.resetFields();
		form.setFieldsValue({
			name: product?.name ?? "",
			code: product?.code ?? undefined,
			ownerDept: product?.ownerDept ?? undefined,
			classification: product?.classification ?? undefined,
			freshnessSla: product?.freshnessSla ?? undefined,
			description: product?.description ?? undefined,
			assetIds: (editing?.assets ?? []).map((a) => a.id),
			indicatorIds: (editing?.indicators ?? []).map((i) => i.id),
		});
		assets.search("");
		indicators.search("");
	}, [open, editing]);

	const codeLocked = Boolean(editing?.product.code);
	const deptOptions = (departments ?? []).map((d) => ({ value: d.code, label: d.nameZh || d.code }));

	const submit = async () => {
		const values = await form.validateFields();
		const payload: DataProductInput = {
			name: values.name.trim(),
			code: values.code?.trim() || undefined,
			ownerDept: values.ownerDept ?? null,
			classification: values.classification ?? null,
			freshnessSla: values.freshnessSla?.trim() || null,
			description: values.description?.trim() || null,
			assetIds: values.assetIds ?? [],
			indicatorIds: values.indicatorIds ?? [],
			sharing: Object.fromEntries(Object.entries(sharing).filter(([id]) => values.assetIds?.includes(id))),
		};
		setSaving(true);
		try {
			const saved = editing ? await updateDataProduct(editing.product.id, payload) : await createDataProduct(payload);
			toast.success(editing ? "数据产品已保存" : "数据产品已创建");
			onSaved(saved, !editing);
		} catch {
			// the shared request client shows the server message
		} finally {
			setSaving(false);
		}
	};

	return (
		<Modal
			open={open}
			title={editing ? "编辑数据产品" : "新建数据产品"}
			onCancel={onClose}
			onOk={() => void submit()}
			okText="保存"
			confirmLoading={saving}
			okButtonProps={{ disabled: selecting }}
			destroyOnClose
			width={760}
		>
			<Form form={form} layout="vertical" preserve={false}>
				<Row gutter={16}>
					<Col span={12}>
						<Form.Item
							name="name"
							label="产品名称"
							rules={[{ required: true, whitespace: true, message: "请输入产品名称" }]}
						>
							<Input maxLength={128} placeholder="例如 合同数据产品" />
						</Form.Item>
					</Col>
					<Col span={12}>
						<Form.Item
							name="code"
							label="产品编码"
							tooltip="字母或数字开头，可含下划线、点和短横线，2～64 位；创建后不能修改"
							rules={[
								{ required: true, message: "请输入产品编码" },
								{ pattern: CODE_PATTERN, message: "格式不正确：字母或数字开头，2～64 位" },
							]}
						>
							<Input maxLength={64} disabled={codeLocked} placeholder="例如 contract_product" />
						</Form.Item>
					</Col>
					<Col span={12}>
						<Form.Item name="ownerDept" label="负责部门">
							<Select
								allowClear
								showSearch
								optionFilterProp="label"
								options={deptOptions}
								placeholder={departments === null ? "部门目录暂不可用" : "不填表示未指定"}
								status={departments === null ? "warning" : undefined}
							/>
						</Form.Item>
					</Col>
					<Col span={12}>
						<Form.Item name="classification" label="产品密级">
							<Select allowClear options={PRODUCT_LEVEL_OPTIONS} placeholder="不填表示未设置" />
						</Form.Item>
					</Col>
					<Col span={12}>
						<Form.Item name="freshnessSla" label="刷新 SLA">
							<Input maxLength={64} placeholder="例如 T+1 09:00 前" />
						</Form.Item>
					</Col>
					<Col span={24}>
						<Space wrap className="mb-2">
							<Input
								placeholder="筛选关键字"
								value={filters.keyword}
								onChange={(e) => setFilters({ ...filters, keyword: e.target.value })}
							/>
							<Select
								placeholder="业务域"
								allowClear
								options={domains}
								value={filters.domainId}
								onChange={(domainId) => setFilters({ ...filters, domainId })}
								style={{ minWidth: 120 }}
							/>
							<Select
								placeholder="数仓分层"
								allowClear
								options={["SOURCE", "STG", "ODS", "DWD", "DWS", "ADS", "DIM"].map((value) => ({ value }))}
								value={filters.warehouseLayer}
								onChange={(warehouseLayer) => setFilters({ ...filters, warehouseLayer })}
								style={{ minWidth: 120 }}
							/>
							<AssetTagFilter
								compact
								value={filters.tagIds ?? []}
								onChange={(tagIds) => setFilters({ ...filters, tagIds })}
							/>
							<Button onClick={() => assets.search(filters.keyword ?? "")}>筛选成员</Button>
							<Button loading={selecting} onClick={() => void selectAll()}>
								全选当前筛选结果
							</Button>
						</Space>
						<Form.Item name="assetIds" label="成员资产" tooltip="发布前至少需要一个成员资产">
							<Select
								mode="multiple"
								allowClear
								showSearch
								filterOption={false}
								onSearch={assets.search}
								loading={assets.loading}
								options={assets.options}
								placeholder="输入名称搜索资产目录"
							/>
						</Form.Item>
					</Col>
					<Col span={24}>
						<Form.Item label="对外字段">
							<Select
								allowClear
								placeholder="选择成员以配置对外字段"
								value={fieldAsset}
								onChange={setFieldAsset}
								options={selectedMembers.map(
									(id) => assets.options.find((o) => o.value === id) ?? { value: id, label: id },
								)}
							/>
							{fieldAsset && selectedMembers.includes(fieldAsset) && fields.length > 0 && (
								<Space direction="vertical" className="w-full mt-2">
									<Input
										disabled={codeLockedForMember}
										placeholder="接口编码（默认按产品编码和表名生成）"
										maxLength={64}
										value={config?.apiCode ?? ""}
										onChange={(e) => updateConfig({ apiCode: e.target.value.trim() || null })}
									/>
									<Select
										className="w-full"
										mode="multiple"
										value={selectedFields}
										options={fields.map((f) => ({
											value: f.name,
											label: f.classification ? `${f.name}（${levelText(f.classification)}）` : f.name,
										}))}
										onChange={(values) => updateConfig({ fields: values })}
									/>
									<Button
										disabled={!productLevel}
										onClick={() => {
											const rank = (level?: string) => PRODUCT_LEVEL_OPTIONS.findIndex((o) => o.value === level);
											updateConfig({
												fields: fields
													.filter(
														(f) => selectedFields.includes(f.name) && rank(f.classification) <= rank(productLevel),
													)
													.map((f) => f.name),
											});
										}}
									>
										移除超出产品密级的字段
									</Button>
									<Select
										className="w-full"
										allowClear
										placeholder="自动选择唯一翻页字段"
										value={config?.sortColumn ?? undefined}
										options={fields
											.filter((f) => f.sortable && selectedFields.includes(f.name))
											.map((f) => ({ value: f.name }))}
										onChange={(sortColumn) => updateConfig({ sortColumn })}
									/>
								</Space>
							)}
						</Form.Item>
						{editing?.product.status === "PUBLISHED" && <Alert type="info" message="审批系统未接入，操作直接生效" />}
						<Form.Item name="indicatorIds" label="核心指标">
							<Select
								mode="multiple"
								allowClear
								showSearch
								filterOption={false}
								onSearch={indicators.search}
								loading={indicators.loading}
								options={indicators.options}
								placeholder="输入名称或编码搜索指标"
							/>
						</Form.Item>
					</Col>
					<Col span={24}>
						<Form.Item name="description" label="描述">
							<Input.TextArea rows={3} maxLength={2048} />
						</Form.Item>
					</Col>
				</Row>
			</Form>
		</Modal>
	);
}
