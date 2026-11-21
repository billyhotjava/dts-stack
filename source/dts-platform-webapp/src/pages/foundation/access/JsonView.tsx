import { Button, Typography } from "antd";
import { useMemo, useState } from "react";
import { useCopyToClipboard } from "@/hooks";
import styles from "./JsonView.module.css";

const { Text } = Typography;

export type JsonTokenKind = "key" | "string" | "number" | "boolean" | "null" | "punct";
export type JsonToken = { kind: JsonTokenKind; text: string };
export type JsonLine = { depth: number; tokens: JsonToken[] };

const INDENT = "  ";
/** 超过这个行数默认折叠为固定高度，可展开查看全部。 */
const COLLAPSE_LINES = 18;

const isPlainObject = (value: unknown): value is Record<string, unknown> =>
	Boolean(value) && typeof value === "object" && !Array.isArray(value);

const primitiveToken = (value: unknown): JsonToken => {
	if (value === null || value === undefined) return { kind: "null", text: "null" };
	if (typeof value === "string") return { kind: "string", text: JSON.stringify(value) };
	if (typeof value === "number") return { kind: "number", text: Number.isFinite(value) ? String(value) : "null" };
	if (typeof value === "boolean") return { kind: "boolean", text: String(value) };
	return { kind: "string", text: JSON.stringify(String(value)) };
};

/**
 * 把对象拆成带缩进层级的着色行；行文本拼起来与 JSON.stringify(value, null, 2) 一致。
 * 直接渲染 span，不用 innerHTML，也不额外引入高亮库。
 */
export const toJsonLines = (value: unknown): JsonLine[] => {
	const lines: JsonLine[] = [];

	const emit = (node: unknown, depth: number, prefix: JsonToken[], comma: boolean) => {
		const tail: JsonToken[] = comma ? [{ kind: "punct", text: "," }] : [];
		const entries: [JsonToken[], unknown][] = Array.isArray(node)
			? node.map((item) => [[], item])
			: isPlainObject(node)
				? Object.entries(node)
						.filter(([, child]) => child !== undefined)
						.map(([key, child]) => [
							[
								{ kind: "key", text: JSON.stringify(key) },
								{ kind: "punct", text: ": " },
							],
							child,
						])
				: [];
		if (!Array.isArray(node) && !isPlainObject(node)) {
			lines.push({ depth, tokens: [...prefix, primitiveToken(node), ...tail] });
			return;
		}
		const [open, close] = Array.isArray(node) ? ["[", "]"] : ["{", "}"];
		if (!entries.length) {
			lines.push({ depth, tokens: [...prefix, { kind: "punct", text: `${open}${close}` }, ...tail] });
			return;
		}
		lines.push({ depth, tokens: [...prefix, { kind: "punct", text: open }] });
		entries.forEach(([keyTokens, child], index) => {
			emit(child, depth + 1, keyTokens, index < entries.length - 1);
		});
		lines.push({ depth, tokens: [{ kind: "punct", text: close }, ...tail] });
	};

	emit(value, 0, [], false);
	return lines;
};

export const jsonLineText = (line: JsonLine) =>
	INDENT.repeat(line.depth) + line.tokens.map((token) => token.text).join("");

type JsonViewProps = {
	value: unknown;
	title?: string;
	/** 值为空对象 / 空数组 / 空值时显示的文字 */
	emptyText?: string;
};

export function JsonView({ value, title = "JSON", emptyText = "未声明" }: JsonViewProps) {
	const { copyFn } = useCopyToClipboard();
	const [expanded, setExpanded] = useState(false);
	const lines = useMemo(() => toJsonLines(value), [value]);
	const empty =
		value === null ||
		value === undefined ||
		(Array.isArray(value) && value.length === 0) ||
		(isPlainObject(value) && Object.keys(value).length === 0);

	if (empty) return <Text type="secondary">{emptyText}</Text>;

	const collapsible = lines.length > COLLAPSE_LINES;
	return (
		<div className={styles.panel}>
			<div className={styles.toolbar}>
				<span className={styles.title}>{title}</span>
				<span className={styles.meta}>{lines.length} 行</span>
				<span className={styles.spacer} />
				{collapsible ? (
					<Button size="small" type="text" onClick={() => setExpanded((previous) => !previous)}>
						{expanded ? "收起" : "展开全部"}
					</Button>
				) : null}
				<Button size="small" type="text" onClick={() => void copyFn(JSON.stringify(value, null, 2))}>
					复制
				</Button>
			</div>
			<pre className={`${styles.code} ${collapsible && !expanded ? styles.collapsed : ""}`}>
				{lines.map((line, index) => (
					// biome-ignore lint/suspicious/noArrayIndexKey: 行号就是稳定位置，内容只读不重排。
					<span key={index} className={styles.line}>
						<span className={styles.lineNo}>{index + 1}</span>
						<span className={styles.lineText}>
							{INDENT.repeat(line.depth)}
							{line.tokens.map((token, tokenIndex) => (
								// biome-ignore lint/suspicious/noArrayIndexKey: 同一行内的着色片段按位置渲染。
								<span key={tokenIndex} className={styles[token.kind]}>
									{token.text}
								</span>
							))}
						</span>
					</span>
				))}
			</pre>
		</div>
	);
}

export default JsonView;
