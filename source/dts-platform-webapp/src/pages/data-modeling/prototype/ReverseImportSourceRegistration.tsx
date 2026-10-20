import { lazy, Suspense, useState } from "react";
import type { WarehousePlanSourceBindingView } from "@/api/warehousePlanApi";
const ModelSourceInventoryDialog = lazy(() => import("./ModelSourceInventoryDialog").then(module => ({ default: module.ModelSourceInventoryDialog })));
import { Button } from "./PrototypePrimitives";
export function ReverseImportSourceRegistration({
	planId,
	onSourcesChanged,
}: {
	planId: string;
	onSourcesChanged: (sources: WarehousePlanSourceBindingView[], planId: string) => void;
}) {
	const [open, setOpen] = useState(false);
	return (
		<section className="dmx-import-source-registration">
			<Button
				disabled={!planId}
				onClick={() => setOpen(true)}
				title={planId ? "从资产目录逐个登记并确认 ODS 来源" : "请先选择数仓规划"}
			>
				登记并确认来源
			</Button>
			{open ? (
				<Suspense fallback={<p>正在加载来源登记…</p>}><ModelSourceInventoryDialog
					key={planId}
					planId={planId}
					onClose={() => setOpen(false)}
					onSourcesChanged={onSourcesChanged}
				/></Suspense>
			) : null}
		</section>
	);
}
