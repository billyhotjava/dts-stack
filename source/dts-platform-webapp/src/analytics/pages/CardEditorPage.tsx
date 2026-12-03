import { useEffect, useMemo, useState } from "react";
import { Link, useLocation, useNavigate, useParams } from "react-router";
import {
	analyticsApi,
	type CardDetail,
	type CardExportFormat,
	type CardQueryResponse,
	type CollectionListItem,
	type DatabaseListItem,
	type ExplainabilityResponse,
} from "../api/analyticsApi";
import { resolveAnalyticsErrorCodeMessage } from "../api/errorCodeMessages";
import { ChartRenderer, type VisualizationType } from "../components/charts";
import { EmptyState } from "@/components/empty-state";
import { ErrorNotice } from "../components/ErrorNotice";
import { PageHeader } from "@/components/page-header";
import { writeTextToClipboard } from "@/utils/clipboard";
import { NotebookEditor } from "../components/query/NotebookEditor";
import { Input, Spin, Button, Card, Tag, Select, Breadcrumb } from "antd";
import { getEffectiveLocale, t, type Locale } from "../i18n";
const VISUALIZATION_TYPES: { value: VisualizationType; label: string }[] = [
	{ value: "table", label: "Table" }, // Will translate in render
	{ value: "line", label: "Line" },
	{ value: "bar", label: "Bar" },
	{ value: "row", label: "Horizontal Bar" },
	{ value: "area", label: "Area" },
	{ value: "pie", label: "Pie" },
	{ value: "scalar", label: "Number" },
];

type LoadState<T> =
	| { state: "loading" }
	| { state: "loaded"; value: T }
	| { state: "error"; error: unknown };

type EditorMode = "builder" | "sql";

function extractDatasetQuery(card: CardDetail): Record<string, unknown> | null {
	const dq: any = card.dataset_query;
	return dq && typeof dq === "object" ? (dq as Record<string, unknown>) : null;
}

function extractNativeSql(card: CardDetail): string {
	const dq: any = card.dataset_query;
	const q = dq?.native?.query;
	return typeof q === "string" ? q : "";
}

function extractDatabaseIdFromDatasetQuery(datasetQuery: Record<string, unknown> | null): number | null {
	const v: any = datasetQuery?.database;
	return typeof v === "number" && v > 0 ? v : null;
}

function resolveCardQueryErrorMessage(result: CardQueryResponse): string {
	const code = typeof result.code === "string" && result.code.trim() ? result.code.trim() : undefined;
	const codeHint = resolveAnalyticsErrorCodeMessage(code);
	const requestId = typeof result.requestId === "string" && result.requestId.trim() ? result.requestId.trim() : undefined;
	const rawError = result.error;
	const rawMessage =
		typeof rawError === "string"
			? rawError.trim()
			: rawError && typeof rawError === "object" && "message" in (rawError as Record<string, unknown>)
				? String((rawError as Record<string, unknown>).message ?? "").trim()
				: rawError == null
					? ""
					: JSON.stringify(rawError);
	const base = codeHint
		? rawMessage && rawMessage !== codeHint
			? `${codeHint}：${rawMessage}`
			: codeHint
		: rawMessage || "查询失败";
	const codeTag = code ? ` (${code})` : "";
	const requestTag = requestId ? ` [requestId=${requestId}]` : "";
	return `${base}${codeTag}${requestTag}`;
}

export default function CardEditorPage() {
	const locale: Locale = useMemo(() => getEffectiveLocale(), []);
	const navigate = useNavigate();
	const location = useLocation();
	const params = useParams();
	const cardId = params.id ? String(params.id) : null;

	const [databases, setDatabases] = useState<LoadState<DatabaseListItem[]>>({ state: "loading" });
	const [collections, setCollections] = useState<LoadState<CollectionListItem[]>>({ state: "loading" });
	const [card, setCard] = useState<LoadState<CardDetail> | null>(cardId ? { state: "loading" } : null);
	const [name, setName] = useState("");
	const [databaseId, setDatabaseId] = useState<number | null>(null);
	const [collectionId, setCollectionId] = useState<number | null>(null);
	const [mode, setMode] = useState<EditorMode>("builder");
	const [sql, setSql] = useState("");
	const [builderInitialDatasetQuery, setBuilderInitialDatasetQuery] = useState<Record<string, unknown> | null>(null);
	const [builderDatasetQuery, setBuilderDatasetQuery] = useState<Record<string, unknown> | null>(null);
	const [runState, setRunState] = useState<LoadState<CardQueryResponse> | null>(null);
	const [explainState, setExplainState] = useState<LoadState<ExplainabilityResponse> | null>(null);
	const [saveState, setSaveState] = useState<LoadState<CardDetail> | null>(null);
	const [displayType, setDisplayType] = useState<VisualizationType>("table");
	const [showSql, setShowSql] = useState(false);
	const [exportingFormat, setExportingFormat] = useState<CardExportFormat | null>(null);
	const [exportError, setExportError] = useState<unknown | null>(null);

	useEffect(() => {
		let cancelled = false;
		analyticsApi
			.listDatabases()
			.then((r) => {
				if (cancelled) return;
				setDatabases({ state: "loaded", value: r.data ?? [] });
			})
			.catch((e) => {
				if (cancelled) return;
				setDatabases({ state: "error", error: e });
			});
		return () => {
			cancelled = true;
		};
	}, []);

	useEffect(() => {
		let cancelled = false;
		analyticsApi
			.listCollections()
			.then((r) => {
				if (cancelled) return;
				setCollections({ state: "loaded", value: r });
			})
			.catch((e) => {
				if (cancelled) return;
				setCollections({ state: "error", error: e });
			});
		return () => {
			cancelled = true;
		};
	}, []);

	useEffect(() => {
		let cancelled = false;
		if (!cardId) return;
		analyticsApi
			.getCard(cardId)
			.then((v) => {
				if (cancelled) return;
				setCard({ state: "loaded", value: v });
				setName(v.name ?? "");
				setDisplayType((v.display as VisualizationType) || "table");
				const dq = extractDatasetQuery(v);
				setDatabaseId(extractDatabaseIdFromDatasetQuery(dq));
				setCollectionId(typeof v.collection_id === "number" ? v.collection_id : null);

				if (dq?.type === "query") {
					setMode("builder");
					setBuilderInitialDatasetQuery(dq);
					setBuilderDatasetQuery(dq);
					setSql("");
				} else {
					setMode("sql");
					setSql(extractNativeSql(v));
					setBuilderInitialDatasetQuery(null);
					setBuilderDatasetQuery(null);
				}
			})
			.catch((e) => {
				if (cancelled) return;
				setCard({ state: "error", error: e });
			});
		return () => {
			cancelled = true;
		};
	}, [cardId]);

	useEffect(() => {
		if (databaseId) return;
		if (databases.state !== "loaded") return;
		if (databases.value.length > 0) {
			setDatabaseId(databases.value[0].id);
		}
	}, [databaseId, databases]);

	useEffect(() => {
		setRunState(null);
		if (mode === "builder") {
			setSql("");
		}
	}, [mode]);

	useEffect(() => {
		if (mode !== "builder") return;
		setBuilderInitialDatasetQuery(null);
		setBuilderDatasetQuery(null);
	}, [databaseId, mode]);

	useEffect(() => {
		if (cardId) return;
		const sp = new URLSearchParams(location.search);
		const preDb = Number.parseInt(sp.get("db") ?? "", 10);
		const preTable = Number.parseInt(sp.get("table") ?? "", 10);
		if (!Number.isFinite(preDb) || preDb <= 0) return;
		if (!Number.isFinite(preTable) || preTable <= 0) return;
		if (databases.state !== "loaded") return;
		const exists = databases.value.some((db) => db.id === preDb);
		if (!exists) return;
		setMode("builder");
		if (databaseId !== preDb) {
			setDatabaseId(preDb);
		}
		const init = { database: preDb, type: "query", query: { "source-table": preTable } } as Record<string, unknown>;
		setBuilderInitialDatasetQuery(init);
		setBuilderDatasetQuery(init);
	}, [cardId, location.search, databases, databaseId]);

	const canRun = mode === "sql" ? Boolean(databaseId && sql.trim()) : Boolean(builderDatasetQuery);
	const canSave =
		mode === "sql"
			? Boolean(name.trim() && databaseId && sql.trim())
			: Boolean(name.trim() && databaseId && builderDatasetQuery);
	const dbEmpty = databases.state === "loaded" && databases.value.length === 0;

	const run = async () => {
		if (!databaseId) return;
		const trimmedSql = sql.trim();
		if (mode === "sql" && !trimmedSql) return;
		if (mode === "builder" && !builderDatasetQuery) return;

		setRunState({ state: "loading" });
		try {
			const datasetQuery =
				mode === "builder"
					? { ...(builderDatasetQuery as Record<string, unknown>), context: "ad-hoc" }
					: { database: databaseId, type: "native", native: { query: trimmedSql }, context: "ad-hoc" };

			const res = await analyticsApi.runDatasetQuery(datasetQuery);
			setRunState({ state: "loaded", value: res });
		} catch (e) {
			setRunState({ state: "error", error: e });
		}
	};

	const save = async () => {
		if (!databaseId) return;
		const trimmedName = name.trim();
		const trimmedSql = sql.trim();
		if (!trimmedName) return;
		if (mode === "sql" && !trimmedSql) return;
		if (mode === "builder" && !builderDatasetQuery) return;

		setSaveState({ state: "loading" });
		try {
			const datasetQuery =
				mode === "builder"
					? builderDatasetQuery
					: {
						database: databaseId,
						type: "native",
						native: { query: trimmedSql },
					};
			const body = {
				name: trimmedName,
				collection_id: collectionId,
				display: displayType,
				dataset_query: datasetQuery,
				visualization_settings: {},
			};

			const saved = cardId ? await analyticsApi.updateCard(cardId, body) : await analyticsApi.createCard(body);
			setSaveState({ state: "loaded", value: saved });
			navigate(`/bi/questions/${saved.id}`, { replace: true });
		} catch (e) {
			setSaveState({ state: "error", error: e });
		}
	};

	const explain = async () => {
		if (!cardId) return;
		setExplainState({ state: "loading" });
		try {
			const value = await analyticsApi.explainCard(cardId, {});
			setExplainState({ state: "loaded", value });
		} catch (e) {
			setExplainState({ state: "error", error: e });
		}
	};

	const handleExportCard = async (format: "csv" | "xlsx" | "docx" | "pdf") => {
		if (!cardId) return;
		setExportingFormat(format);
		setExportError(null);
		try {
			const exported = format === "pdf"
				? await analyticsApi.exportCardPdf(cardId)
				: await analyticsApi.exportCard(cardId, format);
			const url = URL.createObjectURL(exported.blob);
			const anchor = document.createElement("a");
			anchor.href = url;
			anchor.download = exported.filename;
			document.body.appendChild(anchor);
			anchor.click();
			anchor.remove();
			window.setTimeout(() => URL.revokeObjectURL(url), 0);
		} catch (e) {
			setExportError(e);
		} finally {
			setExportingFormat(null);
		}
	};

	const databaseOptions = databases.state === "loaded"
		? databases.value.map((db) => ({ value: String(db.id), label: db.name ?? `db:${db.id}` }))
		: [{ value: "", label: t(locale, "loading") }];

	const collectionOptions = [
		{ value: "", label: `${t(locale, "collections.title")} (root)` },
		...(collections.state === "loaded"
			? collections.value
				.filter((c) => c.id !== "root")
				.map((c) => ({ value: String(c.id), label: c.name ?? String(c.id) }))
			: [])
	];

	return (
		<div className="space-y-4">
			<Breadcrumb items={[
				{ title: <Link to="/bi/questions">{t(locale, "nav.questions")}</Link> },
				{ title: cardId ? `#${cardId}` : t(locale, "questions.unsaved") },
			]} />
			<PageHeader
				title={cardId ? `${t(locale, "questions.edit")} #${cardId}` : t(locale, "questions.new")}
			/>

			{card?.state === "error" && <ErrorNotice locale={locale} error={card.error} />}
			{databases.state === "error" && <ErrorNotice locale={locale} error={databases.error} />}
			{collections.state === "error" && <ErrorNotice locale={locale} error={collections.error} />}
			{saveState?.state === "error" && <ErrorNotice locale={locale} error={saveState.error} />}

			{dbEmpty ? (
				<Card style={{ marginBottom: "var(--spacing-lg)" }}>
						<EmptyState
							title={t(locale, "questions.noDb")}
							actions={
								<Link to="/bi/data/new">
									<Button type="primary">{t(locale, "data.add")}</Button>
								</Link>
							}
						/>
				</Card>
			) : null}

			<Card style={{ marginBottom: "var(--spacing-lg)" }} title={t(locale, "questions.settings")}>
					<div className="form-grid" style={{ gridTemplateColumns: "1fr 260px 260px" }}>
						<div>
							<label style={{ display: "block", marginBottom: 4, fontWeight: 500 }}>{t(locale, "common.name")}</label>
							<Input
								value={name}
								onChange={(e) => setName(e.target.value)}
								placeholder="我的问题"
							/>
						</div>

						<div>
							<label style={{ display: "block", marginBottom: 4, fontWeight: 500 }}>{t(locale, "questions.database")}</label>
							<Select
								value={databaseId ? String(databaseId) : ""}
								onChange={(value) => setDatabaseId(Number.parseInt(value, 10) || null)}
								options={databaseOptions}
								disabled={databases.state !== "loaded"}
								style={{ width: "100%" }}
							/>
						</div>

						<div>
							<label style={{ display: "block", marginBottom: 4, fontWeight: 500 }}>{t(locale, "questions.collection")}</label>
							<Select
								value={collectionId ? String(collectionId) : ""}
								onChange={(value) => setCollectionId(value ? Number.parseInt(value, 10) || null : null)}
								options={collectionOptions}
								disabled={collections.state !== "loaded"}
								style={{ width: "100%" }}
							/>
						</div>
					</div>

					<div style={{ marginTop: "var(--spacing-md)", display: "flex", alignItems: "center", gap: "var(--spacing-sm)" }}>
						<Button
							type={mode === "builder" ? "primary" : "default"}
							size="small"
							onClick={() => setMode("builder")}
							disabled={dbEmpty}
						>
							{t(locale, "questions.mode.builder")}
						</Button>
						<Button
							type={mode === "sql" ? "primary" : "default"}
							size="small"
							onClick={() => setMode("sql")}
							disabled={dbEmpty}
						>
							{t(locale, "questions.mode.sql")}
						</Button>
						<span className="text-secondary" style={{ marginLeft: "var(--spacing-sm)" }}>
							{mode === "builder" ? t(locale, "questions.builder") : t(locale, "questions.sql")}
						</span>
					</div>
			</Card>

			<Card style={{ marginBottom: "var(--spacing-lg)" }} title={mode === "builder" ? t(locale, "questions.mode.builder") : t(locale, "questions.mode.sql")}>
					{mode === "builder" ? (
						<NotebookEditor
							databaseId={databaseId}
							initialDatasetQuery={builderInitialDatasetQuery}
							onDatasetQueryChange={(dq) => setBuilderDatasetQuery(dq)}
						/>
					) : (
						<div>
							<label style={{ display: "block", marginBottom: 4, fontWeight: 500 }}>{t(locale, "questions.sql")}</label>
							<Input.TextArea
								value={sql}
								onChange={(e) => setSql(e.target.value)}
								placeholder="SELECT * FROM table"
								rows={10}
								style={{ fontFamily: "ui-monospace, SFMono-Regular, Menlo, Monaco, Consolas, monospace" }}
							/>
						</div>
					)}
				<div style={{ display: "flex", justifyContent: "space-between", paddingTop: "var(--spacing-md)", marginTop: "var(--spacing-md)", borderTop: "1px solid var(--color-border)" }}>
					<div style={{ display: "flex", gap: "var(--spacing-sm)", alignItems: "center" }}>
						<Button
							type="primary"
							onClick={run}
							disabled={dbEmpty || !canRun || runState?.state === "loading"}
							loading={runState?.state === "loading"}
						>
							{t(locale, "questions.run")}
						</Button>
						<Button
							type="default"
							onClick={save}
							disabled={dbEmpty || !canSave || saveState?.state === "loading"}
							loading={saveState?.state === "loading"}
						>
							{t(locale, "questions.save")}
						</Button>
						<Button
							type="text"
							onClick={explain}
							disabled={!cardId || explainState?.state === "loading"}
							loading={explainState?.state === "loading"}
						>
							Explain
						</Button>
						{cardId ? (
							<>
								<Button
									size="small"
									loading={exportingFormat === "csv"}
									disabled={exportingFormat !== null}
									onClick={() => void handleExportCard("csv")}
								>
									导出 CSV
								</Button>
								<Button
									size="small"
									loading={exportingFormat === "xlsx"}
									disabled={exportingFormat !== null}
									onClick={() => void handleExportCard("xlsx")}
								>
									导出 Excel
								</Button>
								<Button
									size="small"
									loading={exportingFormat === "docx"}
									disabled={exportingFormat !== null}
									onClick={() => void handleExportCard("docx")}
								>
									导出 Word
								</Button>
								<Button
									size="small"
									loading={exportingFormat === "pdf"}
									disabled={exportingFormat !== null}
									onClick={() => void handleExportCard("pdf")}
								>
									导出 PDF
								</Button>
							</>
						) : null}
					</div>
					<div />
				</div>
				{exportError ? (
					<div style={{ marginTop: "var(--spacing-sm)" }}>
						<ErrorNotice locale={locale} error={exportError} />
					</div>
				) : null}
			</Card>

			<Card
				title={t(locale, "questions.queryResult")}
				extra={
					<div style={{ display: "flex", gap: "var(--spacing-xs)", alignItems: "center" }}>
						{runState?.state === "loaded" && (
							<Tag style={{ marginRight: "var(--spacing-sm)" }}>
								{runState.value.row_count ?? (runState.value.data?.rows as any[] | undefined)?.length ?? 0} {t(locale, "questions.resultRows")}
								{runState.value.running_time != null && (
									<> &middot; {runState.value.running_time}ms</>
								)}
							</Tag>
						)}
						{VISUALIZATION_TYPES.map((vt) => (
							<Button
								key={vt.value}
								type={displayType === vt.value ? "primary" : "text"}
								size="small"
								onClick={() => setDisplayType(vt.value)}
							>
								{t(locale, `vis.${vt.value}`)}
							</Button>
						))}
					</div>
				}
			>
					{runState === null && (
						<EmptyState title={t(locale, "questions.runFirst")} />
					)}
					{runState?.state === "loading" && (
						<div className="loading-container" style={{ padding: "var(--spacing-xl)" }}>
							<Spin size="large" />
						</div>
					)}
					{runState?.state === "error" && <ErrorNotice locale={locale} error={runState.error} />}
					{explainState?.state === "error" && <ErrorNotice locale={locale} error={explainState.error} />}
					{explainState?.state === "loaded" && (
						<div style={{ marginBottom: "var(--spacing-md)" }}>
							<div style={{
								display: "flex",
								alignItems: "center",
								justifyContent: "space-between",
								marginBottom: "var(--spacing-xs)",
							}}>
								<strong>结果解释</strong>
								<Button
									type="text"
									size="small"
									onClick={() => {
										const text = explainState.value.copyJson ?? JSON.stringify(explainState.value.explainCard ?? {}, null, 2);
										void writeTextToClipboard(text);
									}}
								>
									Copy JSON
								</Button>
							</div>
							<pre
								style={{
									whiteSpace: "pre-wrap",
									margin: 0,
									padding: "var(--spacing-sm)",
									background: "var(--color-bg-tertiary)",
									borderRadius: "var(--radius-sm)",
									fontSize: "var(--font-size-sm)",
								}}
							>
								{JSON.stringify(explainState.value.explainCard ?? {}, null, 2)}
							</pre>
						</div>
					)}
					{runState?.state === "loaded" && (
						<>
							{/* Result summary bar */}
							<div style={{
								display: "flex",
								alignItems: "center",
								gap: "var(--spacing-sm)",
								padding: "var(--spacing-sm) var(--spacing-md)",
								marginBottom: "var(--spacing-md)",
								background: "var(--color-bg-tertiary)",
								borderRadius: "var(--radius-sm)",
								fontSize: "var(--font-size-sm)",
								color: "var(--color-text-secondary)",
							}}>
								<Tag color={runState.value.error ? "error" : "success"}>
									{runState.value.error ? t(locale, "questions.status.failed") : t(locale, "questions.status.completed")}
								</Tag>
								<span>
									{runState.value.row_count ?? (runState.value.data?.rows as any[] | undefined)?.length ?? 0} {t(locale, "questions.resultRows")}
								</span>
								{runState.value.running_time != null && (
									<span>&middot; {t(locale, "questions.resultTime")} {runState.value.running_time}ms</span>
								)}
								{runState.value?.data?.native_form?.query && (
									<Button
										type="text"
										size="small"
										onClick={() => setShowSql((v) => !v)}
										style={{ marginLeft: "auto" }}
									>
										{showSql ? t(locale, "questions.hideSql") : t(locale, "questions.showSql")}
									</Button>
								)}
							</div>

							{/* Collapsible SQL block */}
							{showSql && runState.value?.data?.native_form?.query && (
								<div style={{ marginBottom: "var(--spacing-md)" }}>
									<div className="text-secondary" style={{ marginBottom: "var(--spacing-xs)" }}>{t(locale, "questions.querySql")}</div>
									<pre style={{ whiteSpace: "pre-wrap", fontSize: "var(--font-size-sm)", margin: 0, padding: "var(--spacing-sm)", background: "var(--color-bg-tertiary)", borderRadius: "var(--radius-sm)" }}>
										{String(runState.value.data.native_form.query)}
									</pre>
								</div>
							)}

							{/* Error from response body (e.g. SQL error returned as 202) */}
							{runState.value.error && (
								<div style={{
									padding: "var(--spacing-md)",
									marginBottom: "var(--spacing-md)",
									background: "var(--color-error-bg, #FFF0F0)",
									border: "1px solid var(--color-error, #ED6E6E)",
									borderRadius: "var(--radius-sm)",
									color: "var(--color-error, #ED6E6E)",
									fontSize: "var(--font-size-sm)",
								}}>
									{resolveCardQueryErrorMessage(runState.value)}
								</div>
							)}

							{/* 0-row hint */}
							{!runState.value.error &&
								((runState.value.row_count ?? (runState.value.data?.rows as any[] | undefined)?.length ?? 0) === 0) && (
									<div style={{
										padding: "var(--spacing-lg)",
										textAlign: "center",
										color: "var(--color-text-tertiary)",
										fontSize: "var(--font-size-sm)",
									}}>
										{t(locale, "questions.noRows")}
									</div>
								)}

							{/* Chart/Table renderer */}
							<ChartRenderer
								data={{
									cols: (runState.value.data?.cols as any[]) ?? [],
									rows: (runState.value.data?.rows as any[]) ?? []
								}}
								display={displayType}
							/>
						</>
					)}
			</Card>

			<style>{`
				.form-grid {
					display: grid;
					gap: var(--spacing-md);
				}

				@media (max-width: 900px) {
					.form-grid {
						grid-template-columns: 1fr !important;
					}
				}
			`}</style>
		</div>
	);
}
