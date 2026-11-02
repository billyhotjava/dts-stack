import { OdsColumnComparison } from "./OdsColumnComparison";
import { Link } from "react-router";
import { useEffect, useRef, useState } from "react";
import { adoptOdsTarget, confirmOdsData, type OdsPreparation } from "@/api/odsPreparationApi";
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
const REASONS: Record<string, string> = {
	ODS_TARGET_OWNERSHIP_REQUIRED: "该表尚未确认管理归属，请由数仓管理员核对后接管",
	ODS_PHYSICAL_OBJECT_CHANGED: "实际表已被替换，请重新核对管理归属和数据",
	ODS_TARGET_REQUIRES_ORDINARY_TABLE: "目标不是普通表，需人工处理",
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
	const [dialog, setDialog] = useState<{ p: OdsPreparation; mode: "adopt" | "data" } | null>(null);
	const [target, setTarget] = useState("");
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
	const open = (p: OdsPreparation, mode: "adopt" | "data") => {
		setDialog({ p, mode });
		setTarget("");
		setConfirmed(false);
		setError("");
	};
	const submit = async () => {
		if (!dialog || !confirmed || working || busy || !canMaintain) return;
		const sequence = ++request.current;
		setWorking(true);
		setError("");
		try {
			if (dialog.mode === "adopt") await adoptOdsTarget(dialog.p.modelSpecId, dialog.p.fingerprint, target);
			else await confirmOdsData(dialog.p.modelSpecId, dialog.p.fingerprint);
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
			<p>检查、保存和导入均不修改表。确认构建后仅执行已列明的创建或兼容迁移；结构完成后仍需接入或确认数据。</p>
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
							{p.changes.map((c) => (
								<li key={c.field}>
									{c.field}：{c.kind === "ADD_NULLABLE" ? "新增可空字段" : `扩大类型容量 ${c.beforeType}`} →{" "}
									{c.afterType}；历史数据保留
								</li>
							))}
						</ul>
					) : null}
					{p.blockers.length ? (
						<ul>
							{p.blockers.map((code) => (
								<li key={code}>
									{REASONS[code] || "字段结构不兼容，请核对下方声明与实际结构"}
									<small>（{code}）</small>
								</li>
							))}
						</ul>
					) : null}
					<OdsColumnComparison key={p.fingerprint} preparation={p} />
					{!p.managed && p.action === "BLOCKED" && p.blockers.includes("ODS_TARGET_OWNERSHIP_REQUIRED") ? (
						<Button disabled={!canMaintain || busy || working} onClick={() => open(p, "adopt")}>
							确认旧表归属（需数仓管理权限）
						</Button>
					) : null}
					{p.managed &&
					p.action === "REUSE" &&
					!p.blockers.length &&
					["EXISTING_UNVERIFIED", "WAITING_INGESTION"].includes(p.dataState) ? (
						<Button disabled={!canMaintain || busy || working} onClick={() => open(p, "data")}>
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
					title={dialog.mode === "adopt" ? "确认旧表管理归属" : "确认现有数据"}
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
								disabled={
									working ||
									!canMaintain ||
									busy ||
									!confirmed ||
									(dialog.mode === "adopt" &&
										target !== `${dialog.p.databaseName}.${dialog.p.schemaName}.${dialog.p.tableName}`)
								}
								onClick={() => void submit()}
							>
								{working ? "提交中…" : "确认并重新检查"}
							</Button>
						</>
					}
				>
					<p>
						{dialog.mode === "adopt"
							? "此操作仅登记管理归属，不修改表或数据，也不自动确认数据完整。"
							: "请核对数据来源、范围和更新时点。此操作是人工业务确认，不代表系统已完成全量核验。零行也必须有有效的业务依据。"}
					</p>
					{dialog.mode === "adopt" ? (
						<label>
							完整目标表名
							<input
								value={target}
								maxLength={321}
								onChange={(e) => setTarget(e.target.value)}
								placeholder={`${dialog.p.databaseName}.${dialog.p.schemaName}.${dialog.p.tableName}`}
							/>
						</label>
					) : null}
					<label>
						<input type="checkbox" checked={confirmed} onChange={(e) => setConfirmed(e.target.checked)} />
						{dialog.mode === "adopt"
							? "我已核对数仓、模型和接入任务，确认该表由此模型管理"
							: "我已核对现有数据满足本次分析范围"}
					</label>
					{error ? <p role="alert">{error}</p> : null}
				</Modal>
			) : null}
		</section>
	);
}
