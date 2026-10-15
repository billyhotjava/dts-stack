import { describe, expect, it, vi } from "vitest";
import { afterCatalogDomainMutation, subscribeCatalogDomainsChanged } from "./catalogDomainEvents";

describe("catalogDomainEvents", () => {
	it("signals subscribers only after a domain mutation succeeds", async () => {
		const listener = vi.fn();
		const unsubscribe = subscribeCatalogDomainsChanged(listener);
		await expect(afterCatalogDomainMutation(Promise.resolve({ id: "d1" }))).resolves.toEqual({ id: "d1" });
		expect(listener).toHaveBeenCalledTimes(1);
		await expect(afterCatalogDomainMutation(Promise.reject(new Error("denied")))).rejects.toThrow("denied");
		expect(listener).toHaveBeenCalledTimes(1);
		unsubscribe();
		await afterCatalogDomainMutation(Promise.resolve(null));
		expect(listener).toHaveBeenCalledTimes(1);
	});

	it("keeps the mutation result when a subscriber throws", async () => {
		const unsubscribe = subscribeCatalogDomainsChanged(() => {
			throw new Error("subscriber failed");
		});
		await expect(afterCatalogDomainMutation(Promise.resolve("ok"))).resolves.toBe("ok");
		unsubscribe();
	});
});
