import { describe, expect, it } from "vitest";
import { formatJsonText, isJsonColumn } from "../jsonCell";

describe("JSON query results", () => {
  it("formats nested JSON without converting numeric tokens to JavaScript numbers", () => {
    const raw = '{"编号":9007199254740993,"amount":1.2500,"nested":["a,}\\\"b",{},null]}';
    const formatted = formatJsonText(raw);
    expect(formatted).toContain('\n  "编号": 9007199254740993,');
    expect(formatted).toContain('\n  "amount": 1.2500,');
    expect(JSON.parse(formatted)).toEqual(JSON.parse(raw));
    expect(formatJsonText("null")).toBe("null");
  });

  it("uses column metadata to distinguish JSON from ordinary text", () => {
    expect(isJsonColumn("JSONB")).toBe(true);
    expect(isJsonColumn("json")).toBe(true);
    expect(isJsonColumn("text")).toBe(false);
  });
});
