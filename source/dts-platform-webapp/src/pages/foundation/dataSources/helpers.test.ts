import { describe, expect, it } from "vitest";
import {
	JDBC_TYPES,
	TYPE_OPTIONS,
	inferConnectorKey,
	isJdbcType,
	normalizeConnectorKey,
} from "./helpers";

describe("dataSources/helpers", () => {
	it("includes opengauss and kingbase8 aliases in JDBC_TYPES and TYPE_OPTIONS", () => {
		expect(JDBC_TYPES.has("opengauss")).toBe(true);
		expect(JDBC_TYPES.has("gaussdb")).toBe(true);
		expect(JDBC_TYPES.has("kingbase")).toBe(true);
		expect(JDBC_TYPES.has("kingbase8")).toBe(true);
		expect(JDBC_TYPES.has("kingbasees")).toBe(true);
		expect(isJdbcType("opengauss")).toBe(true);
		expect(isJdbcType("kingbase8")).toBe(true);
		expect(TYPE_OPTIONS.some((opt) => opt.value === "opengauss")).toBe(true);
		expect(TYPE_OPTIONS.some((opt) => opt.value === "kingbase")).toBe(true);
	});

	it("preserves exact underscore connector keys without converting them to hyphens", () => {
		expect(normalizeConnectorKey("erp_yonbip_opm")).toBe("erp_yonbip_opm");
		expect(normalizeConnectorKey("plm_http")).toBe("plm_http");
		expect(normalizeConnectorKey("qmis_http")).toBe("qmis_http");
		expect(normalizeConnectorKey("custom_erp_v2", ["custom_erp_v2"])).toBe("custom_erp_v2");
		expect(normalizeConnectorKey("http_api")).toBe("http-api");
		expect(inferConnectorKey("httpreader", { connectorKey: "erp_yonbip_opm" })).toBe("erp_yonbip_opm");
		expect(inferConnectorKey("kingbase8")).toBe("kingbase");
		expect(inferConnectorKey("opengauss")).toBe("opengauss");
		expect(inferConnectorKey("gaussdb")).toBe("opengauss");
	});
});
