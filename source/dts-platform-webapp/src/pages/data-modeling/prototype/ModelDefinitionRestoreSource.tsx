import { useEffect, useRef, useState } from "react";
import {
	getModelDefinitionRestoreSource,
	type ModelDefinitionRestoreProvenance,
} from "@/api/modelDefinitionRestoreApi";
import { Button, RequestState } from "./PrototypePrimitives";
import { normalizeModelingRequestFailure } from "./services/planningProjectionService";

/** An explicit read avoids one request for every visible history row. */
export function ModelDefinitionRestoreSource({
	modelId,
	revision,
	onOpenRevision,
}: {
	modelId: string;
	revision: number;
	onOpenRevision?: (revision: number) => void;
}) {
	const [record, setRecord] = useState<ModelDefinitionRestoreProvenance | null>(null);
	const [loaded, setLoaded] = useState(false),
		[busy, setBusy] = useState(false),
		[error, setError] = useState("");
	const epoch = useRef(0);
	// biome-ignore lint/correctness/useExhaustiveDependencies: A different model or revision invalidates the previous provenance read.
	useEffect(() => {
		epoch.current++;
		setRecord(null);
		setLoaded(false);
		setError("");
		setBusy(false);
		return () => {
			epoch.current++;
		};
	}, [modelId, revision]);
	const read = async () => {
		const request = ++epoch.current;
		setBusy(true);
		setLoaded(false);
		setRecord(null);
		setError("");
		try {
			const value = await getModelDefinitionRestoreSource(modelId, revision);
			if (request === epoch.current) {
				setRecord(value ?? null);
				setLoaded(true);
			}
		} catch (cause) {
			if (request === epoch.current)
				setError(normalizeModelingRequestFailure(cause, "版本来源读取失败，请重试。").message);
		} finally {
			if (request === epoch.current) setBusy(false);
		}
	};
	return (
		<section aria-label={`V${revision}版本来源`}>
			<Button disabled={busy} onClick={() => void read()}>
				版本来源
			</Button>
			{busy ? <span>正在读取来源</span> : null}
			{error ? <RequestState kind="error" title="版本来源读取失败" description={error} /> : null}
			{loaded && !record ? <span>无独立恢复来源记录</span> : null}
			{record ? (
				<span>
					由 V{record.sourceRevision} 创建 · {record.actorId} · {new Date(record.createdAt).toLocaleString("zh-CN")}
					{record.comment ? ` · ${record.comment}` : ""}
					{onOpenRevision ? (
						<Button type="link" onClick={() => onOpenRevision(record.sourceRevision)}>
							查看来源 V{record.sourceRevision}
						</Button>
					) : null}
				</span>
			) : null}
		</section>
	);
}
