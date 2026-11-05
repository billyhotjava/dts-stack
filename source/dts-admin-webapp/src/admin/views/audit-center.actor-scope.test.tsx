// @vitest-environment jsdom
import { act } from "react";
import { createRoot, type Root } from "react-dom/client";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { AdminSessionContext } from "@/admin/lib/session-context";
import AuditCenterView from "./audit-center";

const api = vi.hoisted(() => ({
 getAuditLogs: vi.fn().mockResolvedValue({ content: [], page: 0, size: 10, totalElements: 0, totalPages: 0 }),
}));
vi.mock("@/api/services/auditLogService", () => ({ AuditLogService: api }));
vi.mock("antd", () => ({
 Button: ({ children, onClick, disabled }: any) => <button onClick={onClick} disabled={disabled}>{children}</button>,
 Table: () => <div data-testid="audit-records" />,
}));

let host: HTMLDivElement;
let viewRoot: Root;
beforeEach(() => {
 (globalThis as any).IS_REACT_ACT_ENVIRONMENT = true;
 host = document.createElement("div");
 document.body.append(host);
 viewRoot = createRoot(host);
});
afterEach(async () => {
 await act(async () => viewRoot.unmount());
 host.remove();
 vi.clearAllMocks();
});

describe("audit center actor scope", () => {
 it("offers an auditor only personnel operations", async () => {
  await act(async () => viewRoot.render(<AdminSessionContext.Provider value={{ role: "AUDITADMIN", username: "auditadmin" }}>
   <AuditCenterView />
  </AdminSessionContext.Provider>));
  expect(api.getAuditLogs).toHaveBeenCalled();
  const select = Array.from(host.querySelectorAll("select")).find((node) => node.parentElement?.textContent?.includes("操作主体"));
  expect(select).toBeDefined();
  expect(Array.from(select!.options).map((option) => option.value)).toEqual(["HUMAN"]);
  expect(select!.value).toBe("HUMAN");
 });
 it("keeps the existing system-event filter available to other roles", async () => {
  await act(async () => viewRoot.render(<AdminSessionContext.Provider value={{ role: "SYSADMIN", username: "sysadmin" }}>
   <AuditCenterView />
  </AdminSessionContext.Provider>));
  expect(api.getAuditLogs).toHaveBeenCalled();
  const select = Array.from(host.querySelectorAll("select")).find((node) => node.parentElement?.textContent?.includes("操作主体"));
  expect(Array.from(select!.options).map((option) => option.value)).toEqual(["", "HUMAN", "SYSTEM"]);
 });
});
