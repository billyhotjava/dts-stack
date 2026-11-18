import { lazy, Suspense, useState } from "react";
import { createPortal } from "react-dom";
import { downloadModelMetadataTemplate, exportModelMetadata, saveModelMetadataDownload } from "@/api/modelMetadataApi";
import type { ModelSpecField, ModelSpecView } from "@/features/modeling/contracts/modelSpecV2Contract";
import { Button } from "./PrototypePrimitives";
import { normalizeModelingRequestFailure } from "./services/planningProjectionService";

const ImportDialog = lazy(() =>
	import("./ModelMetadataImportDialog").then((m) => ({ default: m.ModelMetadataImportDialog })),
);

export function ModelMetadataActions({
	portalDialogs = false,
	mode = "FIELDS",
	canMaintain,
	canExport = canMaintain,
	showImportFields = true,
	showExport = true,
	menuStyle = false,
	model,
	onFields,
}: {
	portalDialogs?: boolean;
	mode?: "FIELDS" | "MODELS";
	canMaintain: boolean;
	canExport?: boolean;
	showImportFields?: boolean;
	showExport?: boolean;
	menuStyle?: boolean;
	model?: ModelSpecView | null;
	onFields?: (fields: ModelSpecField[]) => void;
}) {
	const [open, setOpen] = useState(false),
		[working, setWorking] = useState(false),
		[error, setError] = useState("");
	const download = async (template: boolean) => {
		if (working) return;
		setWorking(true);
		setError("");
		try {
			if (template) saveModelMetadataDownload(await downloadModelMetadataTemplate(), "model-metadata-v1.xlsx");
			else if (model)
				saveModelMetadataDownload(
					await exportModelMetadata([{ modelSpecId: model.id, revision: model.revision, checksum: model.checksum }]),
					`model-metadata-r${model.revision}.zip`,
				);
		} catch (e) {
			setError(normalizeModelingRequestFailure(e, "模型元数据下载失败，请重试").message);
		} finally {
			setWorking(false);
		}
	};
	const dialog = open ? (
		<Suspense fallback={<p>正在打开模型文件工具…</p>}>
			<ImportDialog mode={mode} onFields={onFields} onClose={() => setOpen(false)} />
		</Suspense>
	) : null;
	const itemClass = menuStyle ? "dmx-more-menu__item" : undefined;
	return (
		<section aria-label="模型Excel与数据字典">
			{showImportFields ? (
				<Button
					className={itemClass}
					data-model-menu-close={menuStyle || undefined}
					disabled={!canMaintain || working}
					onClick={() => setOpen(true)}
				>
					{mode === "FIELDS" ? "从Excel识别字段" : "导入Excel模型定义"}
				</Button>
			) : null}
			{mode === "MODELS" ? (
				<Button disabled={!canMaintain || working} onClick={() => void download(true)}>
					下载Excel模型模板
				</Button>
			) : null}
			{showExport && model ? (
				<Button
					className={itemClass}
					data-model-menu-close={menuStyle || undefined}
					disabled={!canExport || working || model.compatibilityMode !== "CANONICAL"}
					onClick={() => void download(false)}
				>
					{menuStyle ? (
						<svg aria-hidden="true" viewBox="0 0 16 16" width="14" height="14" fill="none">
							<path
								d="M8 2.5v7.2M5.4 7.3L8 9.9l2.6-2.6M3 11.2v1.6c0 .5.4.9.9.9h8.2c.5 0 .9-.4.9-.9v-1.6"
								stroke="currentColor"
								strokeWidth="1.3"
								strokeLinecap="round"
								strokeLinejoin="round"
							/>
						</svg>
					) : null}
					<span>导出当前修订与字典</span>
				</Button>
			) : null}
			{error ? <p role="alert">{error}</p> : null}
			{portalDialogs && dialog ? createPortal(dialog, document.body) : dialog}
		</section>
	);
}
