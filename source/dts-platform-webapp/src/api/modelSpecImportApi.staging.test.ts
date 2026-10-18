// @vitest-environment jsdom
import { describe, expect, it } from "vitest";
import { type DbtArchiveInspection, isApplyOutcomeUnknown, previewPackageReference } from "./modelSpecImportApi";

const inspection = (stagedPackageId?: string | null) =>
	({
		package: { packageId: "pkg.demo", models: [] },
		inspectionProof: "proof",
		proofExpiresAt: "2026-10-18T08:30:00Z",
		stagedPackageId,
	}) as unknown as DbtArchiveInspection;

describe("previewPackageReference (S106 F4-T01)", () => {
	it("references the server-staged package instead of re-sending it", () => {
		const reference = previewPackageReference(inspection("6f1d2c1e-8a8b-4d5e-9c3f-0a1b2c3d4e5f"));

		expect(reference).toEqual({ stagedPackageId: "6f1d2c1e-8a8b-4d5e-9c3f-0a1b2c3d4e5f" });
		expect("package" in reference).toBe(false);
	});

	it("falls back to the inline package when the server did not stage one", () => {
		expect(previewPackageReference(inspection(null))).toEqual({ package: { packageId: "pkg.demo", models: [] } });
		expect(previewPackageReference(inspection(undefined))).toEqual({ package: { packageId: "pkg.demo", models: [] } });
	});
});

describe("isApplyOutcomeUnknown (S106 F4-T03)", () => {
	it("treats timeouts and gateway failures as a still-running apply", () => {
		expect(isApplyOutcomeUnknown({ code: "ECONNABORTED" })).toBe(true);
		expect(isApplyOutcomeUnknown({ code: "ERR_NETWORK" })).toBe(true);
		expect(isApplyOutcomeUnknown({ response: { status: 504 } })).toBe(true);
		expect(isApplyOutcomeUnknown({ response: { status: 502 } })).toBe(true);
	});

	it("does not replay business rejections", () => {
		expect(isApplyOutcomeUnknown({ response: { status: 409 } })).toBe(false);
		expect(isApplyOutcomeUnknown({ response: { status: 400 } })).toBe(false);
		expect(isApplyOutcomeUnknown(null)).toBe(false);
		expect(isApplyOutcomeUnknown("boom")).toBe(false);
	});
});
