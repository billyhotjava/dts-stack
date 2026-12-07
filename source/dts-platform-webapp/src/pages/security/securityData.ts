import { useEffect, useState } from "react";
import { listDatasets } from "@/api/platformApi";

export const SECURITY_LINKAGE_VERSION_KEY = "catalog.security.linkage.version";
export const SECURITY_LINKAGE_EVENT = "catalog-security-linkage-updated";

export const MASKING_FUNCTIONS = [
	{ label: "HASH", value: "HASH" },
	{ label: "PARTIAL", value: "PARTIAL" },
	{ label: "PHONE_MASK", value: "PHONE_MASK" },
	{ label: "ID_CARD_MASK", value: "ID_CARD_MASK" },
	{ label: "EMAIL_MASK", value: "EMAIL_MASK" },
	{ label: "NULL", value: "NULL" },
	{ label: "NULLIFY", value: "NULLIFY" },
	{ label: "REDACT", value: "REDACT" },
];

export type SecurityDatasetOption = {
	id: string;
	name: string;
	hiveDatabase?: string;
	hiveTable?: string;
};

export function notifySecurityLinkageChanged() {
	const version = String(Date.now());
	localStorage.setItem(SECURITY_LINKAGE_VERSION_KEY, version);
	window.dispatchEvent(new CustomEvent(SECURITY_LINKAGE_EVENT, { detail: { version } }));
}

export function useSecurityDatasets() {
	const [datasets, setDatasets] = useState<SecurityDatasetOption[]>([]);
	const [loading, setLoading] = useState(false);

	useEffect(() => {
		let active = true;
		setLoading(true);
		void Promise.resolve(listDatasets({ page: 0, size: 200 }))
			.then((resp: any) => {
				if (!active) return;
				const content = Array.isArray(resp?.content) ? resp.content : [];
				setDatasets(
					content
						.filter((item: any) => item?.id)
						.map((item: any) => ({
							id: String(item.id),
							name: item.name || item.id,
							hiveDatabase: item.hiveDatabase,
							hiveTable: item.hiveTable,
						})),
				);
			})
			.catch(() => {
				if (active) setDatasets([]);
			})
			.finally(() => {
				if (active) setLoading(false);
			});
		return () => {
			active = false;
		};
	}, []);

	return { datasets, loading };
}
