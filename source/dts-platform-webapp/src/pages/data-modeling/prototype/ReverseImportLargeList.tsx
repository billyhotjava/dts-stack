import { Input } from "antd";
import { useEffect, useRef, useState } from "react";

/**
 * S106 F4-T04: the import wizard's model tables must stay responsive at ~2,000 rows.
 *
 * Small imports keep the full, unpaged table. Above PAGED_FROM rows the table is filtered by keyword and
 * paged, so only one page of rows (each with several selects in the settings table) is ever mounted.
 * Paging rather than row virtualisation: rows hold dropdowns and multi-line issue text, which virtual
 * rows re-measure and unmount while scrolling, and paging behaves the same on Chrome 95.
 * Totals shown above the tables stay the server's (preview summary) or the whole package's, not the page's.
 */
export const PAGED_FROM = 100;
const PAGE_SIZES = [50, 100, 200];

export function matchesImportKeyword(keyword: string, values: Array<string | null | undefined>): boolean {
	const terms = keyword.trim().toLowerCase().split(/\s+/).filter(Boolean);
	if (!terms.length) return true;
	const text = values.filter(Boolean).join(" ").toLowerCase();
	return terms.every((term) => text.includes(term));
}

export function useImportListPaging<T>(
	rows: T[],
	text: (row: T) => Array<string | null | undefined>,
	options: { alwaysFilter?: boolean; resetKey?: string } = {},
) {
	const [keyword, setKeyword] = useState("");
	const previousFilter = useRef(options.resetKey);
	const [page, setPage] = useState({ current: 1, pageSize: PAGE_SIZES[0] });
	const paged = rows.length > PAGED_FROM;
	// Not memoised: the row text may read caller state (overrides, selection); a 2,000-row scan is cheap.
	const visible = keyword.trim() ? rows.filter((row) => matchesImportKeyword(keyword, text(row))) : rows;
	const lastPage = Math.max(1, Math.ceil(visible.length / page.pageSize));
	useEffect(() => {
		if (previousFilter.current !== options.resetKey) {
			previousFilter.current = options.resetKey;
			setPage((current) => ({ ...current, current: 1 }));
		}
	}, [options.resetKey]);
	useEffect(() => {
		if (page.current > lastPage) setPage((current) => ({ ...current, current: lastPage }));
	}, [lastPage, page.current]);

	return {
		paged,
		rows: visible,
		pagination: paged
			? {
					current: Math.min(page.current, lastPage),
					pageSize: page.pageSize,
					pageSizeOptions: PAGE_SIZES.map(String),
					showSizeChanger: true,
					showTotal: (total: number) =>
						total === rows.length ? `共 ${total} 个` : `筛选出 ${total} / ${rows.length} 个`,
					onChange: (current: number, pageSize: number) =>
						setPage((previous) => ({ current: previous.pageSize === pageSize ? current : 1, pageSize })),
				}
			: (false as const),
		filter:
			paged || options.alwaysFilter || Boolean(keyword) ? (
				<Input.Search
					allowClear
					aria-label="筛选模型"
					onChange={(event) => {
						setKeyword(event.target.value);
						setPage((current) => ({ ...current, current: 1 }));
					}}
					placeholder="按模型 ID、名称或状态筛选，空格分隔多个关键词"
					style={{ maxWidth: 420 }}
					value={keyword}
				/>
			) : null,
	};
}
