import { useQuery } from "@tanstack/react-query";
import { Alert, Button, Form, Input, Modal, Radio, Select, Spin } from "antd";
import { useState } from "react";
import { type ModelingAuthorization, selectedModelingDepartment } from "@/api/modelingAccessApi";
import { type CreateResModelCommand, createResModel } from "@/api/resModelApi";
import type { CatalogDomain } from "@/api/services/catalogDomainService";
import dataSourcesService from "@/api/services/dataSourcesService";
import { useUserInfo } from "@/store/userStore";

type Props = {
	authorization: ModelingAuthorization;
	domains: CatalogDomain[];
	domainId?: string;
	planId?: string;
	onCancel: () => void;
	onCreated: () => void;
};

async function loadTargets() {
	const selection = await dataSourcesService.selections({ capability: "DBT_TARGET" });
	const targets = selection.items.filter(
		(t) =>
			t.selectable !== false &&
			/postgres|^pg\b/i.test([t.type, t.connectorKey, t.connectorName, t.defaultEngine].join(" ")),
	);
	return {
		options: targets.map((item) => ({ value: item.id, label: item.name })),
		defaultId:
			targets.length === 1 ? targets[0].id : targets.find((item) => item.id === selection.defaultDataSourceId)?.id,
	};
}

function saveFailure(error: unknown) {
	const response = (error as { response?: { status?: number; data?: { message?: string; detail?: string } } })
		?.response;
	const reason = response?.data?.detail || response?.data?.message;
	if (typeof reason === "string" && reason.includes("资产同步状态"))
		return "专用表已就绪，请核对资产同步状态后重新保存模型。";
	switch (response?.status) {
		case 400:
			return "请检查目标表是否存在且符合 RES-01 模板。新建表时请选择「按 RES-01 模板新建表」。";
		case 422:
			return "请核对模型信息和专用表结构。若专用表已有数据，请核对表资产或选择空表。";
		case 403:
			return "请核对所属部门的建模权限、数据源访问权限及表资产编辑和导入权限。";
		case 409:
			return "模型或专用表已存在。请检查模型列表，或选择未被占用的专用表。";
		case 502:
			return "请核对数仓连接与建表权限。若源模型已经保存，请按原配置重新提交以完成关联。";
		default:
			return "未能确认保存结果，请刷新模型列表并核对专用表后再试。";
	}
}

export function ResModelDialog({ authorization, domains, domainId, planId, onCancel, onCreated }: Props) {
	const [form] = Form.useForm<CreateResModelCommand>();
	const [saving, setSaving] = useState(false);
	const [failure, setFailure] = useState("");
	const createTable = Form.useWatch("createTable", form);
	const user = useUserInfo();
	const targets = useQuery({
		queryKey: ["res-model-targets", user?.id],
		queryFn: loadTargets,
		retry: false,
		gcTime: 0,
		refetchOnWindowFocus: false,
	});
	const { departments, canSelectDepartment } = authorization;
	const departmentCode = canSelectDepartment
		? selectedModelingDepartment() || (departments.length === 1 ? departments[0].code : undefined)
		: authorization.departmentCode;
	const noDepartment = !planId && (canSelectDepartment ? !departments.length : !departmentCode);
	const submit = async (values: CreateResModelCommand) => {
		setSaving(true);
		setFailure("");
		try {
			await createResModel({
				...values,
				planId,
				departmentCode: values.departmentCode || departmentCode,
				name: values.name.trim(),
				targetTable: values.targetTable.trim(),
			});
		} catch (error) {
			setFailure(saveFailure(error));
			return;
		} finally {
			setSaving(false);
		}
		onCreated();
	};

	return (
		<Modal
			open
			title="创建 RES-01 源模型"
			onCancel={onCancel}
			onOk={() => form.submit()}
			confirmLoading={saving}
			closable={!saving}
			keyboard={!saving}
			maskClosable={false}
			cancelButtonProps={{ disabled: saving }}
			okButtonProps={{ disabled: noDepartment || targets.isError || !targets.data?.options.length }}
			okText={createTable ? "建表并保存模型" : "关联并保存模型"}
			cancelText="取消"
		>
			{noDepartment ? (
				<Alert type="warning" showIcon message="当前账号没有可用于新建模型的部门，请联系管理员。" />
			) : targets.isPending ? (
				<Spin size="small" />
			) : targets.isError ? (
				<Alert
					type="error"
					message="目标数据源加载失败。"
					action={<Button onClick={() => void targets.refetch()}>重新加载</Button>}
				/>
			) : !targets.data.options.length ? (
				<Alert type="warning" showIcon message="没有可用的 PostgreSQL 目标数据源，请检查数据源配置和账号权限。" />
			) : (
				<Form
					form={form}
					labelCol={{ sm: { span: 5 } }}
					wrapperCol={{ sm: { span: 19 } }}
					disabled={saving}
					onValuesChange={() => setFailure("")}
					onFinish={submit}
					initialValues={{
						departmentCode,
						domainId:
							domainId ||
							(domains.length === 1 ? domains[0].id : domains.find((item) => item.code === "OFFSHORE_WIND")?.id),
						targetDataSourceId: targets.data.defaultId,
						createTable: false,
						targetTable: "public.ods_wind_res_series",
					}}
				>
					<p className="mb-4 text-secondary">
						每个源模型独占一张专用表。保存后即可在文件接入中选择该模型导入 RES 数据。
					</p>
					<Form.Item
						name="name"
						label="模型名称"
						rules={[{ required: true, whitespace: true, message: "请输入模型名称" }]}
					>
						<Input placeholder="例如，海上风机仿真时序" maxLength={200} />
					</Form.Item>
					{canSelectDepartment && !planId && (
						<Form.Item name="departmentCode" label="所属部门" rules={[{ required: true, message: "请选择所属部门" }]}>
							<Select
								placeholder="请选择模型所属部门"
								options={departments.map((item) => ({ label: item.name, value: item.code }))}
							/>
						</Form.Item>
					)}
					{domains.length ? (
						<Form.Item name="domainId" label="数据域" rules={[{ required: true, message: "请选择数据域" }]}>
							<Select
								placeholder="请选择数据域"
								options={domains.map((item) => ({ label: item.name, value: item.id }))}
							/>
						</Form.Item>
					) : (
						<Form.Item label="数据域" extra="首次保存时自动创建，需要架构字典维护权限。">
							海上风电
						</Form.Item>
					)}
					<Form.Item
						name="targetDataSourceId"
						label="目标数据源"
						rules={[{ required: true, message: "请选择目标数据源" }]}
					>
						<Select placeholder="请选择 PostgreSQL 数据源" options={targets.data.options} />
					</Form.Item>
					<Form.Item name="createTable" label="专用表配置">
						<Radio.Group>
							<Radio value={false}>关联已有表</Radio>
							<Radio value={true}>按 RES-01 模板新建表</Radio>
						</Radio.Group>
					</Form.Item>
					<Form.Item
						name="targetTable"
						label="专用表"
						extra={createTable ? "将在指定模式下建表，不覆盖已有表。" : "将校验已有表的 RES-01 结构，保留原表数据。"}
						rules={[
							{
								required: true,
								transform: (value: string) => value?.trim(),
								pattern: /^[a-z][a-z0-9_]{0,62}\.[a-z][a-z0-9_]{0,62}$/,
								message: "请按「模式名.表名」填写，两段均以小写字母开头，仅含小写字母、数字或下划线，各最多 63 字符。",
							},
						]}
					>
						<Input placeholder="public.ods_wind_res_series" />
					</Form.Item>
					{failure && <Alert type="error" showIcon message={failure} />}
				</Form>
			)}
		</Modal>
	);
}
