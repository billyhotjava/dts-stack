import { useState } from "react";
import { } from "@ant-design/icons";
import { Button, Card, Space, Upload } from "antd";
import type { UploadProps } from "antd";
import { toast } from "sonner";
import { importDbtManifest, syncAddaxLineage } from "@/api/platformApi";
import { LineageSectionNav } from "./lineageShared";

export default function LineageImportPage() {
	const [syncingAddax, setSyncingAddax] = useState(false);

	const dbtUploadProps: UploadProps = {
		accept: ".json",
		showUploadList: false,
		beforeUpload: async (file) => {
			try {
				const result = await importDbtManifest(file as File);
				toast.success(`dbt 血缘导入成功：新建 ${result.created} 条，跳过 ${result.skipped} 条`);
			} catch {
				// global interceptor handles toast
			}
			return false;
		},
	};

	const handleSyncAddaxLineage = async () => {
		setSyncingAddax(true);
		try {
			const result: any = await syncAddaxLineage();
			toast.success(`Addax 血缘同步完成：新增 ${result?.created ?? 0}，更新 ${result?.updated ?? 0}，跳过 ${result?.skipped ?? 0}`);
		} catch {
			// global interceptor handles toast
		} finally {
			setSyncingAddax(false);
		}
	};

	return (
		<div className="space-y-4">
			<Card title="血缘与影响分析 / 血缘导入">
				<div className="mb-3"><LineageSectionNav section="import" /></div>
			</Card>
			<Card title="血缘来源同步">
				<div className="mb-3 flex items-center justify-center gap-2 rounded-md border border-dashed border-red-200 bg-red-50 px-4 py-2.5 text-center text-sm font-medium text-red-700">
					<span className="text-red-500">★</span>
					<span className="text-center">非密模块禁止处理涉密数据</span>
				</div>
				<Space wrap>
					<Button loading={syncingAddax} onClick={handleSyncAddaxLineage}>
						同步 Addax 血缘
					</Button>
					<Upload {...dbtUploadProps}>
						<Button>导入 dbt manifest</Button>
					</Upload>
				</Space>
			</Card>
		</div>
	);
}
