import "@/polyfills/legacy-browser";
import "@/global.css";
import "@/pages/data-modeling/prototype/modeling-workbench.css";
import { QueryClient, QueryClientProvider } from "@tanstack/react-query";
import { ConfigProvider } from "antd";
import { createRoot } from "react-dom/client";
import { MemoryRouter } from "react-router";
import { ModelPublishDialog } from "@/pages/data-modeling/prototype/ModelPublishDialog";
import { model } from "../f3-closeout/data";
const current = {
	...model,
	name: "项目付款明细",
	modelType: "DETAIL",
	layer: "DWD",
	compatibilityMode: "CANONICAL",
	contractVersion: 2,
} as typeof model;
const client = new QueryClient({ defaultOptions: { queries: { retry: false } } });
createRoot(document.getElementById("root")!).render(
	<QueryClientProvider client={client}>
		<MemoryRouter>
			<ConfigProvider>
				<main style={{ maxWidth: 1200, padding: 16, margin: "auto", minWidth: 0 }}>
					<h1>建模入口组件回归</h1>
					<p>固定示例数据，仅验证组件及请求，不代表整栈业务验收。</p>
					<ModelPublishDialog models={[current]} step="verification" canMaintain onClose={() => {}} />
				</main>
			</ConfigProvider>
		</MemoryRouter>
	</QueryClientProvider>,
);
