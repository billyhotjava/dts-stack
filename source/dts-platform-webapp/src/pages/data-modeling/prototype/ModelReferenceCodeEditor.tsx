import { useEffect, useRef, useState } from "react";
import {
	listModelReferenceCodes,
	readModelReferenceCodeRule,
	selectModelReferenceCodeSnapshot,
	type ModelReferenceCodeRule,
	type ReferenceCodeOption,
} from "@/api/modelReferenceCodeApi";
import { CompactTable } from "@/components/table";
import { Button } from "./PrototypePrimitives";
import { normalizeModelingRequestFailure } from "./services/planningProjectionService";

export function ModelReferenceCodeEditor({
	modelId,
	value,
	onChange,
}: {
	modelId?: string;
	value?: string;
	onChange: (value: string) => void;
}) {
	const rule = readModelReferenceCodeRule(value);
	const [codeTypeId, setCodeTypeId] = useState(rule?.snapshot.codeTypeId || "");
	const [sourceSystem, setSourceSystem] = useState(rule?.snapshot.sourceSystem || "");
	const [keyword, setKeyword] = useState("");
	const [options, setOptions] = useState<ReferenceCodeOption[]>([]);
	const [page, setPage] = useState(0),
		[total, setTotal] = useState(0);
	const [loading, setLoading] = useState(false),
		[pinning, setPinning] = useState(false);
	const [failure, setFailure] = useState("");
	const listEpoch = useRef(0),
		pinEpoch = useRef(0),
		change = useRef(onChange);
	change.current = onChange;
	useEffect(
		() => () => {
			listEpoch.current++;
			pinEpoch.current++;
		},
		[],
	);
	const search = async (nextPage: number) => {
		const request = ++listEpoch.current;
		setLoading(true);
		setFailure("");
		try {
			const result = await listModelReferenceCodes(keyword, nextPage);
			if (request === listEpoch.current) {
				setOptions(result.content);
				setPage(result.page);
				setTotal(result.total);
			}
		} catch (error) {
			if (request === listEpoch.current) {
				setOptions([]);
				setFailure(normalizeModelingRequestFailure(error, "参考码表读取失败。").message);
			}
		} finally {
			if (request === listEpoch.current) setLoading(false);
		}
	};
	const pin = async () => {
		if (!modelId) return;
		const request = ++pinEpoch.current;
		setPinning(true);
		setFailure("");
		try {
			const snapshot = await selectModelReferenceCodeSnapshot(modelId, codeTypeId, sourceSystem);
			if (request === pinEpoch.current)
				change.current(
					JSON.stringify({ snapshot, unmatched: "FAIL", missing: "NULL" } satisfies ModelReferenceCodeRule),
				);
		} catch (error) {
			if (request === pinEpoch.current)
				setFailure(
					normalizeModelingRequestFailure(error, "无法固定码表映射，请核对版本、来源系统和访问权限。").message,
				);
		} finally {
			if (request === pinEpoch.current) setPinning(false);
		}
	};
	const policy = (name: "unmatched" | "missing", next: string) => {
		if (rule && (next === "FAIL" || next === "NULL")) onChange(JSON.stringify({ ...rule, [name]: next }));
	};
	return (
		<div className="dmx-reference-code-editor">
			{!modelId ? (
				<p role="status">请先保存模型设计，再选取参考码表。</p>
			) : (
				<>
					<label>
						查找码表{" "}
						<input
							value={keyword}
							maxLength={100}
							disabled={loading || pinning}
							onChange={(event) => setKeyword(event.target.value)}
						/>
					</label>
					<Button disabled={loading || pinning} onClick={() => void search(0)}>
						{loading ? "查找中…" : "查找码表"}
					</Button>
					<label>
						参考码表{" "}
						<select value={codeTypeId} disabled={pinning} onChange={(event) => setCodeTypeId(event.target.value)}>
							<option value="">请选择已发布码表</option>
							{codeTypeId && !options.some((option) => option.codeTypeId === codeTypeId) ? (
								<option value={codeTypeId}>{rule?.snapshot.codeTypeCode || codeTypeId}（已选）</option>
							) : null}
							{options.map((option) => (
								<option
									key={option.codeTypeId}
									value={option.codeTypeId}
									disabled={option.status !== 1 || !option.version}
								>
									{option.codeTypeName} · {option.version || "未设置版本"}
									{option.status !== 1 ? " · 未发布" : ""}
								</option>
							))}
						</select>
					</label>
					{total > 10 ? (
						<div>
							<Button disabled={loading || pinning || page === 0} onClick={() => void search(page - 1)}>
								上一页码表
							</Button>
							<span>第 {page + 1} 页</span>
							<Button disabled={loading || pinning || (page + 1) * 10 >= total} onClick={() => void search(page + 1)}>
								下一页码表
							</Button>
						</div>
					) : null}
					<label>
						来源系统编码{" "}
						<input
							value={sourceSystem}
							maxLength={64}
							disabled={pinning}
							onChange={(event) => setSourceSystem(event.target.value)}
						/>
					</label>
					<Button disabled={pinning || !codeTypeId || !sourceSystem.trim()} onClick={() => void pin()}>
						{pinning ? "固定中…" : "固定所选映射"}
					</Button>
				</>
			)}
			{failure ? <p role="alert">{failure}</p> : null}
			{rule ? (
				<>
					<p>
						已固定：{rule.snapshot.codeTypeCode} · {rule.snapshot.version} · {rule.snapshot.sourceSystem} ·{" "}
						{rule.snapshot.values.length} 条映射 · {rule.snapshot.checksum.slice(0, 12)}
					</p>
					<label>
						未匹配编码{" "}
						<select
							value={rule.unmatched}
							disabled={pinning}
							onChange={(event) => policy("unmatched", event.target.value)}
						>
							<option value="FAIL">本次模型运行失败</option>
							<option value="NULL">保留该行，结果置空</option>
						</select>
					</label>
					<label>
						来源为空{" "}
						<select value={rule.missing} disabled={pinning} onChange={(event) => policy("missing", event.target.value)}>
							<option value="NULL">保留空值</option>
							<option value="FAIL">本次模型运行失败</option>
						</select>
					</label>
					<details>
						<summary>查看已固定映射</summary>
						<CompactTable
							rowKey="sourceCode"
							dataSource={rule.snapshot.values}
							pagination={{ defaultPageSize: 10 }}
							columns={[
								{ title: "来源编码", dataIndex: "sourceCode" },
								{ title: "标准编码", dataIndex: "standardCode" },
							]}
						/>
					</details>
				</>
			) : (
				<p role="status">尚未固定映射，当前规则不能提交。</p>
			)}
		</div>
	);
}
