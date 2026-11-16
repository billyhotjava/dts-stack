import { DiffEditor } from "@monaco-editor/react";
import { configureMonacoLoader } from "@/components/monaco/configureMonaco";
import { dbtEditorLanguage } from "./dbtCodeEditorContract";

export function DbtCodeDiff({
	path,
	before,
	after,
	scopeId,
}: {
	path: string;
	before: string;
	after: string;
	scopeId: string;
}) {
	configureMonacoLoader();
	const scope = encodeURIComponent(scopeId);
	return (
		<DiffEditor
			height="420px"
			language={dbtEditorLanguage(path)}
			original={before}
			modified={after}
			originalModelPath={`dbt-saved://${scope}/${path}`}
			modifiedModelPath={`dbt-comparison://${scope}/${path}`}
			keepCurrentOriginalModel={false}
			keepCurrentModifiedModel={false}
			options={{
				automaticLayout: true,
				readOnly: true,
				originalEditable: false,
				renderSideBySide: true,
				minimap: { enabled: false },
				scrollBeyondLastLine: false,
			}}
		/>
	);
}
