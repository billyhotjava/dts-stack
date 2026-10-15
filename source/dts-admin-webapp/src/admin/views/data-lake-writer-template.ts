// biome-ignore lint/suspicious/noTemplateCurlyInString: literal Addax table placeholder
export const TABLE_PLACEHOLDER = "${table}";

/**
 * Reference to the data lake password inside a writer template. The real password is stored encrypted by
 * dts-admin and substituted server side at runtime; the template must never contain the plaintext value
 * (S10DC-165).
 */
// biome-ignore lint/suspicious/noTemplateCurlyInString: literal password reference resolved by dts-admin
export const PASSWORD_PLACEHOLDER = "${password}";

export type WriterTemplateInput = {
	jdbcUrl?: string;
	username?: string;
};

export const buildWriterTemplate = (
	writerType: string | undefined,
	values: WriterTemplateInput,
): Record<string, unknown> => {
	const jdbcUrl = values.jdbcUrl?.trim() || "";
	const username = values.username?.trim() || "";
	const normalizedType = String(writerType || "").toLowerCase();
	const base = {
		username,
		password: PASSWORD_PLACEHOLDER,
		connection: [
			{
				jdbcUrl: [jdbcUrl],
				table: [TABLE_PLACEHOLDER],
			},
		],
		column: ["*"],
	};
	if (normalizedType.includes("hive") || normalizedType.includes("iceberg")) {
		return {
			...base,
			fileType: "text",
			writeMode: "append",
			fieldDelimiter: "",
			nullFormat: "\\N",
		};
	}
	return {
		...base,
		writeMode: "insert",
	};
};
