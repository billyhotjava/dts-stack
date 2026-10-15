import fs from "node:fs";
import path from "node:path";
import { describe, expect, it } from "vitest";
import { buildWriterTemplate, PASSWORD_PLACEHOLDER, TABLE_PLACEHOLDER } from "./data-lake-writer-template";

describe("data lake writer template (S10DC-165)", () => {
	it("references the stored password instead of embedding the plaintext value", () => {
		const formValues = {
			jdbcUrl: " jdbc:postgresql://dts-pg:5432/biadmin ",
			username: "biadmin",
			password: "S3cret!pwd",
		};
		const template = buildWriterTemplate("postgresqlwriter", formValues);

		expect(template.password).toBe(PASSWORD_PLACEHOLDER);
		expect(JSON.stringify(template)).not.toContain("S3cret!pwd");
		expect(template).toMatchObject({
			username: "biadmin",
			connection: [{ jdbcUrl: ["jdbc:postgresql://dts-pg:5432/biadmin"], table: [TABLE_PLACEHOLDER] }],
			writeMode: "insert",
		});
	});

	it("keeps hive-style defaults for file based writers", () => {
		const template = buildWriterTemplate("hivewriter", { jdbcUrl: "jdbc:hive2://h:10000/db", username: "u" });

		expect(template.password).toBe(PASSWORD_PLACEHOLDER);
		expect(template.writeMode).toBe("append");
	});

	it("editor uses the shared template builder and does not require re-entering a stored password", () => {
		const source = fs.readFileSync(path.join(import.meta.dirname, "data-lake-editor.tsx"), "utf8");

		expect(source).toContain('from "./data-lake-writer-template"');
		expect(source).not.toMatch(/const buildWriterTemplate\s*=/);
		expect(source).toContain("passwordConfigured");
	});
});
