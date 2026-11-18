import { Col, Form, Input, Modal, Row, Select } from "antd";
import { useEffect, useRef, useState } from "react";
import { toast } from "sonner";
import {
	createDataProduct,
	type DataProductDetail,
	type DataProductInput,
	listCatalogAssetsV2,
	listIndicators,
	updateDataProduct,
} from "@/api/platformApi";
import type { DeptDto } from "@/api/services/deptService";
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

	const assets = useRemoteOptions(async (keyword) => {
		const page = await listCatalogAssetsV2({ keyword: keyword || undefined, page: 0, size: SEARCH_SIZE });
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
