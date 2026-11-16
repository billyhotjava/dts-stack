import { Alert, Button, Modal, Spin, Tooltip } from "antd";
import type { ColumnsType } from "antd/es/table";
import { useEffect, useState } from "react";
import { getFixedTaskScope, type FixedTaskScopeEntry } from "@/api/modelDefinitionJobDeploymentApi";
import { CompactTable } from "@/components/table";
import { normalizeModelingRequestFailure } from "@/pages/data-modeling/prototype/services/planningProjectionService";

const columns: ColumnsType<FixedTaskScopeEntry> = [
    { title: "模型", dataIndex: "modelName", key: "model", ellipsis: true },
    { title: "定义修订", key: "definition", width: 100, render: (_, row) => "r" + row.modelRevision },
    { title: "加工修订", key: "implementation", width: 100, render: (_, row) => "r" + row.implementationRevision },
    { title: "产出表", dataIndex: "targetIdentifier", key: "target", ellipsis: true },
    { title: "版本来源", key: "origin", width: 110, render: (_, row) =>
        row.publicationKind === "DEFINITION_PUBLICATION" ? "定义发布" : "数据发布" },
    { title: "版本校验", key: "checksum", width: 100, render: (_, row) =>
        <Tooltip title={<><div>定义：{row.modelChecksum}</div><div>加工：{row.implementationChecksum}</div></>}>
            <span>固定引用</span>
        </Tooltip> },
];

export function PlanExecutionScopeDialog({ planId, planName, bindingId, onClose }: {
    planId: string; planName: string; bindingId: string; onClose: () => void;
}) {
    const [rows, setRows] = useState<FixedTaskScopeEntry[]>([]);
    const [loading, setLoading] = useState(true);
    const [failure, setFailure] = useState("");
    useEffect(() => {
        let current = true;
        setRows([]); setFailure(""); setLoading(true);
        void getFixedTaskScope(planId, bindingId).then((scope) => {
            if (current) setRows(scope);
        }).catch((error) => {
            if (current) setFailure(normalizeModelingRequestFailure(error, "固定任务范围读取失败。").message);
        }).finally(() => { if (current) setLoading(false); });
        return () => { current = false; };
    }, [planId, bindingId]);
    return <Modal open title={planName + " · 任务固定版本"} width={960} onCancel={onClose}
        footer={<Button onClick={onClose}>关闭</Button>}>
        <p>当前任务固定的模型与加工修订。后续编辑或发布不会替换这里的引用。</p>
        {loading ? <Spin /> : failure ? <Alert type="error" showIcon message={failure} /> :
            <div style={{maxHeight: "60vh", overflowY: "auto"}}>
                <CompactTable<FixedTaskScopeEntry> columns={columns} dataSource={rows} rowKey="modelSpecId"
                    pagination={false} scroll={{x: 760}} />
            </div>}
    </Modal>;
}
