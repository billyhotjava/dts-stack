import { OdsColumnComparison } from "./OdsColumnComparison";
import { Link } from "react-router";
import { useEffect, useRef, useState } from "react";
import { confirmOdsData, type OdsPreparation } from "@/api/odsPreparationApi";
import { Button, Modal } from "./PrototypePrimitives";
import { normalizeModelingRequestFailure } from "./services/planningProjectionService";

const ACTION = { CREATE: "创建结构", REUSE: "复用结构", MIGRATE: "保留数据迁移", BLOCKED: "待处理" };
const DATA: Record<string, string> = {
	WAITING_INGESTION: "等待接入数据",
	EXISTING_UNVERIFIED: "历史数据待确认",
	READY_CONFIRMED: "历史数据已确认",
	READY_INGESTED: "接入已完成",
	READY_EMPTY: "接入完成（零行）",
};
export function OdsPreparationPanel({
	preparations,
	canMaintain,
	busy,
	onChanged,
}: {
	preparations: OdsPreparation[];
	canMaintain: boolean;
	busy: boolean;
	onChanged: () => Promise<unknown>;
}) {
	const [page, setPage] = useState(0);
	const [dialog, setDialog] = useState<OdsPreparation | null>(null);
	const [confirmed, setConfirmed] = useState(false);
	const [working, setWorking] = useState(false);
	const [error, setError] = useState("");
	const request = useRef(0);
	useEffect(
		() => () => {
			request.current++;
		},
		[],
	);
	const open = (p: OdsPreparation) => {
		setDialog(p);
		setConfirmed(false);
		setError("");
	};
	const submit = async () => {
		if (!dialog || !confirmed || working || busy || !canMaintain) return;
		const sequence = ++request.current;
		setWorking(true);
		setError("");
		try {
			await confirmOdsData(dialog.modelSpecId, dialog.fingerprint);
			if (sequence !== request.current) return;
			setDialog(null);
			await onChanged();
		} catch (e) {
			if (sequence === request.current)
				setError(normalizeModelingRequestFailure(e, "贴源表确认失败，请重新检查。").message);
		} finally {
			if (sequence === request.current) setWorking(false);
		}
	};
	if (!preparations.length) return null;
	const current = Math.min(page, Math.max(0, Math.ceil(preparations.length / 10) - 1));
	return (
		<section aria-label="贴源表结构与数据检查" className="dmx-ods-preparation">
			<h4>贴源表结构与数据检查</h4>
			{preparations.slice(current * 10, current * 10 + 10).map((p) => (
				<article key={p.modelSpecId}>
					<strong>
						{p.modelName} · {ACTION[p.action]}
					</strong>
					<p>
						<Link to={`/data-modeling/dimensions/workbench?modelSpecId=${encodeURIComponent(p.modelSpecId)}`}>
							打开此贴源表模型
						</Link>
					</p>
					<p>
						{p.databaseName}.{p.schemaName}.{p.tableName} · {DATA[p.dataState] || "数据状态待核对"}
					</p>
					{p.changes.length ? (
						<ul>
							{p.changes.map((c) =>
								c.kind === "REBUILD_VIEW" ? (
									<li key={`view:${c.field}`}>
										视图 {c.field}：改字段时先删除，再按原定义、权限和注释重建
									</li>
								) : (
									<li key={c.field}>
										{c.field}：{c.kind === "ADD_NULLABLE" ? "新增可空字段" : `扩大类型容量 ${c.beforeType}`} →{" "}
										{c.afterType}；历史数据保留
									</li>
								),
							)}
						</ul>
					) : null}
					{p.blockers.length ? (
						<ul>
							{p.blockers.map((code, i) => (
								<li key={code}>
									{p.reasons?.[i] || "字段结构不兼容，请核对下方声明与实际结构"}
									<small>（{code}）</small>
								</li>
							))}
						</ul>
					) : null}
					<OdsColumnComparison key={p.fingerprint} preparation={p} />
					{p.managed &&
					p.action === "REUSE" &&
					!p.blockers.length &&
					p.dataState === "EXISTING_UNVERIFIED" ? (
						<Button disabled={!canMaintain || busy || working} onClick={() => open(p)}>
							确认现有数据可用于分析
						</Button>
					) : null}
				</article>
			))}
			{preparations.length > 10 ? (
				<nav aria-label="贴源表分页">
					<Button disabled={current === 0} onClick={() => setPage(current - 1)}>
						上一页表
					</Button>
					<span>
						{current + 1}/{Math.ceil(preparations.length / 10)}
					</span>
					<Button disabled={(current + 1) * 10 >= preparations.length} onClick={() => setPage(current + 1)}>
						下一页表
					</Button>
				</nav>
			) : null}
			{dialog ? (
				<Modal
					title="确认现有数据"
					onClose={() => {
						if (!working) setDialog(null);
					}}
					footer={
						<>
							<Button disabled={working} onClick={() => setDialog(null)}>
								取消
							</Button>
							<Button
								primary
								disabled={working || !canMaintain || busy || !confirmed}
								onClick={() => void submit()}
							>
								{working ? "提交中…" : "确认并重新检查"}
							</Button>
						</>
					}
				>
					<div className="dmx-ods-dialog">
						<p>
							请核对数据来源、范围和更新时点。此操作是人工业务确认，不代表系统已完成全量核验。空表需由已完成接入提供有效零行证据。
						</p>
						<label className="dmx-ods-dialog__check">
							<input type="checkbox" checked={confirmed} onChange={(e) => setConfirmed(e.target.checked)} />
							<span>我已核对现有数据满足本次分析范围</span>
						</label>
						{error ? (
							<p className="dmx-ods-dialog__alert" role="alert">
								{error}
							</p>
						) : null}
					</div>
				</Modal>
			) : null}
		</section>
	);
}
