// @vitest-environment jsdom

import { describe, expect, it } from "vitest";
import { suggestApiCode } from "./ApiServicesPage";

describe("suggestApiCode", () => {
	it("derives a readable code from the dataset table name", () => {
		expect(suggestApiCode("v_svc_contract_subject")).toBe("contract_subject");
		expect(suggestApiCode("ods.Contract-Fee")).toBe("ods.contract-fee");
		expect(suggestApiCode("dwd contract fee")).toBe("dwd_contract_fee");
	});

	it("gives no suggestion when the name cannot become a valid code", () => {
		expect(suggestApiCode("合同主表")).toBeUndefined();
		expect(suggestApiCode("")).toBeUndefined();
		expect(suggestApiCode(undefined)).toBeUndefined();
	});
});
