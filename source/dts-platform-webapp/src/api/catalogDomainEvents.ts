/**
 * In-page signal that the catalog data-domain tree changed (create / update / delete / move). Pages that keep a
 * session cache of the domain tree subscribe to it so new domains appear without a full browser reload.
 */
type Listener = () => void;

const listeners = new Set<Listener>();

export function notifyCatalogDomainsChanged(): void {
	for (const listener of Array.from(listeners)) {
		try {
			listener();
		} catch {
			// A failing subscriber must not break the mutation that triggered the signal.
		}
	}
}

export function subscribeCatalogDomainsChanged(listener: Listener): () => void {
	listeners.add(listener);
	return () => {
		listeners.delete(listener);
	};
}

/** Resolves the mutation result unchanged and signals the change only after the server accepted it. */
export function afterCatalogDomainMutation<T>(request: Promise<T>): Promise<T> {
	return request.then((result) => {
		notifyCatalogDomainsChanged();
		return result;
	});
}
