import { Alert, Button, ConfigProvider, Form, Input, Modal } from "antd";
import { useEffect, useState } from "react";
import dataSourcesService, { type YonbipOpmCredentialResult } from "@/api/services/dataSourcesService";

interface YonbipOpmCredentialModalProps {
	open: boolean;
	onClose: () => void;
	onApply: (result: YonbipOpmCredentialResult) => void;
}

const IDENTIFIER_PATTERN = /^[a-zA-Z0-9._~-]+$/;

export const normalizeSingleLinePublicKeyInput = (raw: string) => {
	return raw
		.replace(/^\uFEFF/, "")
		.replace(/-----BEGIN[^-]*-----/g, "")
		.replace(/-----END[^-]*-----/g, "")
		.replace(/\s+/g, "");
};

export default function YonbipOpmCredentialModal({ open, onClose, onApply }: YonbipOpmCredentialModalProps) {
	const [form] = Form.useForm();
	const [submitting, setSubmitting] = useState(false);
	const [errorText, setErrorText] = useState<string | null>(null);

	useEffect(() => {
		if (!open) {
			form.resetFields();
			setErrorText(null);
			setSubmitting(false);
		}
	}, [open, form]);

	const handleCancel = () => {
		form.resetFields();
		setErrorText(null);
		onClose();
	};

	const handleNormalizePublicKey = () => {
		const current = String(form.getFieldValue("publicKey") || "");
		if (!current.trim()) return;
		form.setFieldsValue({ publicKey: normalizeSingleLinePublicKeyInput(current) });
		setErrorText(null);
	};

	const handleGenerate = async () => {
		try {
			const values = await form.validateFields();
			setSubmitting(true);
			setErrorText(null);
			const result = await dataSourcesService.generateYonbipOpmCredentials({
				bizCenter: String(values.bizCenter || "").trim(),
				clientId: String(values.clientId || "").trim(),
				clientSecret: String(values.clientSecret || ""),
				publicKey: String(values.publicKey || ""),
				requestBody: String(values.requestBody || "").trim() ? String(values.requestBody) : "{}",
			});
			form.resetFields();
			onApply(result);
			onClose();
		} catch (error: any) {
			if (error?.errorFields) return;
			const detail =
				error?.response?.data?.detail ||
				error?.response?.data?.message ||
				error?.message ||
				"用友 OPM 凭据计算失败，请检查输入参数";
			setErrorText(String(detail));
		} finally {
			setSubmitting(false);
		}
	};

	return (
		<Modal
			title="用友 OPM 凭据向导"
			open={open}
			width={620}
			centered
			styles={{ body: { maxHeight: "calc(100vh - 200px)", overflowY: "auto", paddingRight: 4 } }}
			onCancel={handleCancel}
			onOk={() => void handleGenerate()}
			okText="生成并回填配置"
			cancelText="取消"
			confirmLoading={submitting}
			destroyOnClose
		>
			<ConfigProvider
				theme={{
					components: {
						Form: { itemMarginBottom: 12, verticalLabelPadding: "0 0 4px" },
					},
				}}
			>
				<Alert
					type="info"
					showIcon
					className="mb-3"
					message="明文应用密钥仅在后端内存参与 RSA-OAEP-SHA256 加密与签名计算，不落盘、不入库、不写入审计日志"
					description="生成后将自动切换为「JWT 登录（用户名密码）」并回填登录地址、托管密码、Token 提取/注入参数及高级配置中的默认请求头，同时立即清空向导内的明文输入。"
				/>
				{errorText ? (
					<Alert type="error" showIcon className="mb-3" message="凭据计算未通过" description={errorText} />
				) : null}
				<Form layout="vertical" form={form} preserve={false} initialValues={{ requestBody: "{}" }}>
					<div className="grid gap-x-4 md:grid-cols-2">
						<Form.Item
							name="bizCenter"
							label="账套编码（biz_center）"
							rules={[
								{ required: true, message: "请输入账套编码" },
								{ pattern: IDENTIFIER_PATTERN, message: "仅允许字母、数字及 . _ ~ -" },
							]}
						>
							<Input placeholder="例如：SIM_BC01 或生产账套编码" autoComplete="off" />
						</Form.Item>
						<Form.Item
							name="clientId"
							label="应用编码（client_id）"
							rules={[
								{ required: true, message: "请输入应用编码" },
								{ pattern: IDENTIFIER_PATTERN, message: "仅允许字母、数字及 . _ ~ -" },
							]}
						>
							<Input placeholder="例如：SIM_DTS_APP" autoComplete="off" />
						</Form.Item>
					</div>
					<Form.Item
						name="clientSecret"
						label="应用密钥明文（client_secret）"
						rules={[{ required: true, message: "请输入应用密钥明文" }]}
					>
						<Input.Password placeholder="输入用友 OPM 颁发的应用密钥明文" autoComplete="new-password" />
					</Form.Item>
					<Form.Item
						name="publicKey"
						label={
							<div className="flex w-full items-center justify-between gap-2">
								<span>RSA 公钥（单行纯 Base64）</span>
								<Button type="link" size="small" className="h-auto p-0 text-xs" onClick={handleNormalizePublicKey}>
									去除 PEM 头尾与换行
								</Button>
							</div>
						}
						extra="请粘贴用友提供的 2048 位单行纯 Base64 X.509 公钥；如包含 -----BEGIN PUBLIC KEY----- 或换行，可点击右上角一键整理。"
						rules={[{ required: true, message: "请输入用友 RSA 公钥" }]}
					>
						<Input.TextArea rows={3} placeholder="MIIBIjANBgkqhkiG9w0BAQEFAAOCAQ8A..." />
					</Form.Item>
					<Form.Item
						name="requestBody"
						label="业务请求体原文（默认 {}）"
						tooltip="首期全量明细接口固定使用 {}；若目标业务接口使用其他固定请求体，请按实际发送原文填写以便匹配业务签名。"
					>
						<Input.TextArea rows={2} placeholder="{}" />
					</Form.Item>
				</Form>
			</ConfigProvider>
		</Modal>
	);
}
