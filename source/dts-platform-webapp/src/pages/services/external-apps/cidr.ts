/**
 * Client-side check for the IP allowlist editor. The server (dts-dataservice Cidr) is the authority;
 * this only catches typing mistakes row by row before saving.
 */
export type CidrCheck = { ok: true; normalized: string } | { ok: false; reason: string };

const IPV4 = /^(25[0-5]|2[0-4]\d|1\d\d|[1-9]?\d)(\.(25[0-5]|2[0-4]\d|1\d\d|[1-9]?\d)){3}$/;

function isIpv6(value: string): boolean {
	if (!/^[0-9a-fA-F:.]+$/.test(value) || !value.includes(":")) return false;
	const doubleColon = value.split("::").length - 1;
	if (doubleColon > 1) return false;
	const groups = value.split(":").filter((g) => g.length > 0);
	if (groups.some((g) => g.length > 4 && !IPV4.test(g))) return false;
	return doubleColon === 1 ? groups.length <= 7 : groups.length === 8;
}

export function checkCidr(raw: string): CidrCheck {
	const value = raw.trim();
	if (!value) return { ok: false, reason: "不能为空" };
	const [address, prefixText, extra] = value.split("/");
	if (extra !== undefined) return { ok: false, reason: "格式应为 IP 或 IP/前缀长度" };
	const v4 = IPV4.test(address);
	const v6 = !v4 && isIpv6(address);
	if (!v4 && !v6) return { ok: false, reason: "不是有效的 IP 地址" };
	const max = v4 ? 32 : 128;
	let prefix = max;
	if (prefixText !== undefined) {
		if (!/^\d{1,3}$/.test(prefixText)) return { ok: false, reason: "前缀长度应为数字" };
		prefix = Number(prefixText);
		if (prefix > max) return { ok: false, reason: `前缀长度不能超过 ${max}` };
	}
	if (prefix === 0) return { ok: false, reason: "不允许放开全部地址（/0）" };
	return { ok: true, normalized: `${address}/${prefix}` };
}

/** Parses the textarea (one entry per line, or comma separated). */
export function parseCidrLines(text: string): {
	values: string[];
	errors: { line: number; value: string; reason: string }[];
} {
	const values: string[] = [];
	const errors: { line: number; value: string; reason: string }[] = [];
	text
		.split(/[\n,]/)
		.map((part) => part.trim())
		.forEach((part, index) => {
			if (!part) return;
			const result = checkCidr(part);
			if (result.ok) {
				if (!values.includes(result.normalized)) values.push(result.normalized);
			} else {
				errors.push({ line: index + 1, value: part, reason: result.reason });
			}
		});
	return { values, errors };
}
