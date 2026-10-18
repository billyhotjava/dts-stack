/**
 * S106 F5-T01: line comparison of a model's current and incoming SQL after whitespace normalisation.
 * Common leading and trailing lines are matched directly; the changed middle uses an LCS table when it is small
 * enough and otherwise shows as removed-then-added, so very large SQL never blocks the page.
 */
export type DiffLine = { kind: "same" | "removed" | "added"; text: string };

const MAX_LCS_CELLS = 4_000_000;

export function normalizeSqlLines(sql: string | null | undefined): string[] {
	const lines = (sql || "")
		.replace(/\r\n?/g, "\n")
		.split("\n")
		.map((line) => line.replace(/\s+/g, " ").trimEnd());
	while (lines.length && !lines[lines.length - 1]) lines.pop();
	return lines;
}

export function diffSqlLines(current: string | null | undefined, incoming: string | null | undefined): DiffLine[] {
	const a = normalizeSqlLines(current);
	const b = normalizeSqlLines(incoming);
	let start = 0;
	while (start < a.length && start < b.length && a[start] === b[start]) start++;
	let endA = a.length;
	let endB = b.length;
	while (endA > start && endB > start && a[endA - 1] === b[endB - 1]) {
		endA--;
		endB--;
	}
	const head: DiffLine[] = a.slice(0, start).map((text) => ({ kind: "same", text }));
	const tail: DiffLine[] = a.slice(endA).map((text) => ({ kind: "same", text }));
	const midA = a.slice(start, endA);
	const midB = b.slice(start, endB);
	return [...head, ...diffMiddle(midA, midB), ...tail];
}

function diffMiddle(a: string[], b: string[]): DiffLine[] {
	if (!a.length) return b.map((text) => ({ kind: "added", text }));
	if (!b.length) return a.map((text) => ({ kind: "removed", text }));
	if (a.length * b.length > MAX_LCS_CELLS) {
		return [
			...a.map((text) => ({ kind: "removed" as const, text })),
			...b.map((text) => ({ kind: "added" as const, text })),
		];
	}
	const width = b.length + 1;
	const table = new Uint32Array((a.length + 1) * width);
	for (let i = a.length - 1; i >= 0; i--) {
		for (let j = b.length - 1; j >= 0; j--) {
			table[i * width + j] =
				a[i] === b[j]
					? table[(i + 1) * width + j + 1] + 1
					: Math.max(table[(i + 1) * width + j], table[i * width + j + 1]);
		}
	}
	const result: DiffLine[] = [];
	let i = 0;
	let j = 0;
	while (i < a.length && j < b.length) {
		if (a[i] === b[j]) {
			result.push({ kind: "same", text: a[i] });
			i++;
			j++;
		} else if (table[(i + 1) * width + j] >= table[i * width + j + 1]) {
			result.push({ kind: "removed", text: a[i++] });
		} else {
			result.push({ kind: "added", text: b[j++] });
		}
	}
	while (i < a.length) result.push({ kind: "removed", text: a[i++] });
	while (j < b.length) result.push({ kind: "added", text: b[j++] });
	return result;
}

export type DiffBlock = DiffLine | { kind: "folded"; count: number };

/** Runs of more than `context * 2` unchanged lines fold to a count, keeping `context` lines around each change. */
export function foldUnchanged(lines: DiffLine[], context = 3): DiffBlock[] {
	const blocks: DiffBlock[] = [];
	let index = 0;
	while (index < lines.length) {
		if (lines[index].kind !== "same") {
			blocks.push(lines[index++]);
			continue;
		}
		let end = index;
		while (end < lines.length && lines[end].kind === "same") end++;
		const run = lines.slice(index, end);
		const keepHead = index === 0 ? 0 : context;
		const keepTail = end === lines.length ? 0 : context;
		if (run.length > keepHead + keepTail + 1) {
			blocks.push(...run.slice(0, keepHead));
			blocks.push({ kind: "folded", count: run.length - keepHead - keepTail });
			blocks.push(...run.slice(run.length - keepTail));
		} else {
			blocks.push(...run);
		}
		index = end;
	}
	return blocks;
}
