import "@/polyfills/legacy-browser";
import "@/global.css";
import "@/pages/data-modeling/prototype/modeling-workbench.css";
import { QueryClient, QueryClientProvider } from "@tanstack/react-query";
import { ConfigProvider } from "antd";
import { useMemo, useState } from "react";
import { createRoot } from "react-dom/client";
import { MemoryRouter } from "react-router";
import { ModelVersionGraphPanel } from "@/pages/data-modeling/prototype/ModelVersionGraphPanel";
import { ModelOdsConsumptionPanel } from "@/pages/data-modeling/prototype/ModelOdsConsumptionPanel";
import { ModelStructureOwnershipAction } from "@/pages/data-modeling/prototype/ModelStructureOwnershipAction";
import { ModelChangeIntentFields, emptyModelChangeDraft } from "@/pages/ops/ModelChangeIntentFields";
import { model, request, structurePlan } from "./data";

const client = new QueryClient({ defaultOptions: { queries: { retry: false } } });
function Review() {
	const plan = useMemo(structurePlan, []);
	const [confirmed, setConfirmed] = useState("");
	const [change, setChange] = useState(emptyModelChangeDraft);
	return (
		<main className="dmx-workbench-page" style={{ maxWidth: 1280, padding: 16, margin: "0 auto" }}>
			<h1>F3组件浏览器回归</h1>
			<p>固定示例数据；仅验证真实组件的布局与消费行为，不代表业务验收。</p>
			<section aria-label="版本回归">
				<ModelVersionGraphPanel planId={model.planId} />
			</section>
			<section style={{ marginTop: 24 }}>
				<ModelOdsConsumptionPanel model={model} />
			</section>
			<section aria-label="归属回归" style={{ marginTop: 24 }}>
				<ModelStructureOwnershipAction
					plan={plan}
					entry={plan.entries[0]}
					request={request}
					onConfirmed={setConfirmed}
				/>
				<output>{confirmed}</output>
			</section>
			<section aria-label="更正回归" style={{ marginTop: 24 }}>
				<ModelChangeIntentFields mode="BACKFILL" value={change} disabled={false} onChange={setChange} />
			</section>
		</main>
	);
}
createRoot(document.getElementById("root")!).render(
	<QueryClientProvider client={client}>
		<MemoryRouter>
			<ConfigProvider>
				<Review />
			</ConfigProvider>
		</MemoryRouter>
	</QueryClientProvider>,
);
