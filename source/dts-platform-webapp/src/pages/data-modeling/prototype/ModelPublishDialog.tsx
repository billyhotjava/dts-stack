import type { ModelSpecView } from "@/features/modeling/contracts/modelSpecV2Contract";
import { DeliveryContainer } from "./DeliveryContainer";
import { ModelReleaseProgressDialog } from "./ModelReleaseProgressDialog";
import { RequestState } from "./PrototypePrimitives";
import { useModelingAuthorization } from "./useModelingAccess";

type Props = {
	models: ModelSpecView[];
	step?: "verification" | "delivery";
	canMaintain: boolean;
	initialEnvironment?: string;
	onEnvironmentChange?: (environment: string) => void;
	onChanged?: () => void;
	onClose: () => void;
};

/** The wizard, list and batch entry use the same build and release-candidate flow. */
export function ModelPublishDialog(props: Props) {
	const authorization = useModelingAuthorization();
	const embedded = Boolean(props.step);
	const title = "构建";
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
	return <ModelReleaseProgressDialog {...props} embedded={embedded} />;
}
