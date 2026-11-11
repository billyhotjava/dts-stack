import { Button, Card, Empty, Space } from "antd";
import { Link, useNavigate } from "react-router";

const MODEL_WORKBENCH_PATH = "/data-modeling/dimensions/workbench";

type Props = {
	title?: string;
	compact?: boolean;
};

export default function SemanticModelingEmptyState({
	title = "还没有可用于可视化建模的语义模型",
	compact = false,
}: Props) {
	const navigate = useNavigate();

	return (
		<Card title={title}>
			<div className="space-y-4">
				<Empty description="暂无可用的已发布语义模型" />
				<Space wrap>
					<Button type="primary" onClick={() => navigate(MODEL_WORKBENCH_PATH, { flushSync: true })}>
						去模型工作台
					</Button>
					{!compact && (
						<Link to="/bi/explore">
							<Button>刷新语义探索</Button>
						</Link>
					)}
				</Space>
			</div>
		</Card>
	);
}
