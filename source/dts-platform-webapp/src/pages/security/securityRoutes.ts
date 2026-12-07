export const SECURITY_LEGACY_PATH = "/security/data-security";
export const SECURITY_CLASSIFICATION_PATH = "/security/classification";
export const SECURITY_SENSITIVE_DETECTION_PATH = "/security/sensitive-detection";
export const SECURITY_MASKING_PATH = "/security/masking";
export const SECURITY_PERMISSION_MATRIX_PATH = "/security/permission-matrix";
export const SECURITY_BASELINE_PATH = "/security/baseline";

export const SECURITY_SUBMENU_PATHS = [
	SECURITY_CLASSIFICATION_PATH,
	SECURITY_SENSITIVE_DETECTION_PATH,
	SECURITY_MASKING_PATH,
	SECURITY_PERMISSION_MATRIX_PATH,
	SECURITY_BASELINE_PATH,
] as const;

/**
 * Maps legacy `/security/data-security` links (with optional `?tab=`) to the dedicated submenu page
 * while preserving unrelated query parameters (e.g. `datasetId`) and hash fragments.
 */
export function legacySecurityTarget(search: string, hash = ""): string {
	const params = new URLSearchParams(search);
	const tab = params.get("tab");
	let target = SECURITY_CLASSIFICATION_PATH;

	if (tab === "backup") {
		params.delete("tab");
		target = "/ops/backup-recovery";
	} else if (tab === "masking") {
		params.delete("tab");
		target = SECURITY_MASKING_PATH;
	} else if (tab === "sensitive" || tab === "detection") {
		params.delete("tab");
		target = SECURITY_SENSITIVE_DETECTION_PATH;
	} else if (tab === "actionMatrix" || tab === "permissionMatrix") {
		params.delete("tab");
		target = SECURITY_PERMISSION_MATRIX_PATH;
	} else if (tab === "baseline") {
		params.delete("tab");
		target = SECURITY_BASELINE_PATH;
	} else if (tab === "datasetSecurity") {
		target = SECURITY_CLASSIFICATION_PATH;
	} else if (tab === "classification") {
		params.delete("tab");
		target = SECURITY_CLASSIFICATION_PATH;
	}

	const query = params.toString();
	return `${target}${query ? `?${query}` : ""}${hash || ""}`;
}
