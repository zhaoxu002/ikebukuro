import { test, expect } from "vitest";
import { choose, decode } from "./selection";
import type { Summary } from "../../domain/contracts";

test("replacing a selection retains order and clears stale answers", () => {
  const before = {
    sourceVersionIds: ["8", "2", "7"],
    decisions: [{ questionId: "Q1", state: "SKIPPED" as const }],
    clarificationRunId: "3",
    allowPartial: true,
  };
  const history = [{ versionId: "2" }, { versionId: "4" }] as Summary[];
  expect(choose(before, history, "4")).toEqual({
    sourceVersionIds: ["8", "4", "7"],
    allowPartial: true,
    decisions: [],
  });
  expect(choose(before, history).sourceVersionIds).toEqual(["8", "7"]);
  expect(before.sourceVersionIds).toEqual(["8", "2", "7"]);
});
test("file import preserves UTF-16 spans and rejects malformed bytes", () => {
  const raw = "标题😀\r\n内容";
  expect(decode(new TextEncoder().encode(raw).buffer)).toBe(raw);
  expect(() => decode(new Uint8Array([255]).buffer)).toThrow("UTF-8");
});
