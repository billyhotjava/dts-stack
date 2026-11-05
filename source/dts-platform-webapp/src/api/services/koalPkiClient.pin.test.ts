// @vitest-environment jsdom
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { KoalMiddlewareClient, type KoalCertificate } from "./koalPkiClient";

vi.mock("@/global-config", () => ({ GLOBAL_CONFIG: {} }));

const certificate = { id: "fixture-certificate", devId: "fixture-device", appName: "fixture-app", conName: "fixture-key" } as KoalCertificate;

function verificationClient(errCode: number): KoalMiddlewareClient {
 const client = Object.create(KoalMiddlewareClient.prototype) as KoalMiddlewareClient;
 Object.assign(client, {
  session: { sessionID: "fixture-session", ticket: "fixture-ticket" },
  devClient: { verifyPIN: (_ticket: unknown, _request: unknown, callback: (result: unknown) => void) =>
   callback({ errCode, jsonBody: JSON.stringify({ message: "vendor diagnostic, not the customer message" }) }) },
 });
 return client;
}

beforeEach(() => {
 Object.assign(window, { msgRequest: class {}, sessionTicket: class {} });
});
afterEach(() => {
 delete (window as any).msgRequest;
 delete (window as any).sessionTicket;
});

describe("certificate password verification", () => {
 it("reports a known incorrect PIN as a clear password error", async () => {
  await expect(verificationClient(0x0a000024).verifyPin(certificate, "fixture-pin"))
   .rejects.toThrow("密码错误，请重新输入。");
 });
 it("keeps a locked certificate distinct from an incorrect password", async () => {
  const failure = await verificationClient(0x0a000025).verifyPin(certificate, "fixture-pin").catch((error: unknown) => error);
  expect(failure).toBeInstanceOf(Error);
  expect((failure as Error).message).toContain("锁");
  expect((failure as Error).message).not.toContain("密码错误");
 });
 it("does not call a driver failure a password error", async () => {
  const failure = await verificationClient(0x8010006c).verifyPin(certificate, "fixture-pin").catch((error: unknown) => error);
  expect(failure).toBeInstanceOf(Error);
  expect((failure as Error).message).toContain("驱动");
  expect((failure as Error).message).not.toContain("密码错误");
 });
 it("keeps a successful PIN verification successful", async () => {
  await expect(verificationClient(0).verifyPin(certificate, "fixture-pin")).resolves.toBeUndefined();
 });
});
