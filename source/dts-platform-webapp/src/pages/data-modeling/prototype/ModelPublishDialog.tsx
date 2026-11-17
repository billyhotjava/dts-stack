import type { ModelSpecView } from "@/features/modeling/contracts/modelSpecV2Contract";
import { DeliveryContainer } from "./DeliveryContainer";
import { ModelDefinitionPublicationPanel } from "./ModelDefinitionPublicationPanel";
import { ModelReleaseProgressDialog } from "./ModelReleaseProgressDialog";
import { RequestState } from "./PrototypePrimitives";
import { useModelingAuthorization } from "./useModelingAccess";

type Props = {
	models: ModelSpecView[];
	mode?: "build" | "release";
	step?: "verification" | "delivery";
	canMaintain: boolean;
	initialEnvironment?: string;
	onEnvironmentChange?: (environment: string) => void;
	onChanged?: () => void;
	onClose: () => void;
};

/** The wizard, list and batch entry use the same structure command. Publication owns its own version checks. */
export function ModelPublishDialog(props: Props) {
	const authorization = useModelingAuthorization();
	const embedded = Boolean(props.step);
	const title = props.mode === "release" ? "版本发布" : "构建";
	if (authorization.data?.canReleaseModels !== true) {
		return (
			<DeliveryContainer embedded={embedded} onClose={props.onClose} title={title}>
				{authorization.data ? (
					<RequestState kind="permission" title="当前账号没有模型构建发布权限" description="" />
				) : authorization.isError ? (
					<RequestState
						kind="error"
						title="构建发布权限读取失败"
						description="请稍后重试。"
						onRetry={() => void authorization.refetch()}
					/>
				) : (
					<RequestState kind="loading" title="正在读取构建发布权限" description="" />
				)}
			</DeliveryContainer>
		);
	}
	if (props.mode === "release") {
		return (
			<DeliveryContainer embedded={embedded} onClose={props.onClose} title={title}>
				<p>发布模型定义版本。表结构和数据运行分别管理。</p>
				{props.models.map((model) => (
					<section key={model.id} aria-label={`${model.name}版本发布`}>
						<h3>{model.name}</h3>
						<ModelDefinitionPublicationPanel modelId={model.id} readOnly={!props.canMaintain} />
					</section>
				))}
			</DeliveryContainer>
		);
	}
	return <ModelReleaseProgressDialog {...props} embedded={embedded} />;
}
