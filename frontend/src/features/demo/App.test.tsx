// @vitest-environment jsdom
import React from "react";
import { test, expect, vi } from "vitest";
import { render, screen, fireEvent, waitFor } from "@testing-library/react";
import App from "./App";
import { elements } from "../graph/Graph";
import draft from "../../../../fixtures/draft.json";
import context from "../../../../fixtures/context.json";

vi.mock("cytoscape", () => ({
  default: () => ({ on: vi.fn(), destroy: vi.fn() }),
}));
test("business nodes, evidence and last successful export on failure", async () => {
  vi.stubGlobal(
    "ResizeObserver",
    class {
      observe() {}
      disconnect() {}
    },
  );
  expect(elements(draft).filter((e) => !("source" in e.data))).toHaveLength(3);
  const ok = (data: unknown) => ({ ok: true, json: async () => data });
  vi.stubGlobal(
    "fetch",
    vi
      .fn()
      .mockResolvedValueOnce(ok(context))
      .mockResolvedValueOnce(
        ok({ model: draft, turtle: "sample", findings: [] }),
      )
      .mockResolvedValueOnce({
        ok: false,
        json: async () => ({
          findings: [{ path: "/relations/0/target", message: "未知概念" }],
        }),
      }),
  );
  render(<App />);
  await screen.findByText(context.goal);
  const generate = await screen.findByRole("button", { name: "生成样例草稿" });
  await waitFor(() => expect(generate.classList.contains("ant-btn-loading")).toBe(false));
  fireEvent.click(generate);
  await screen.findByText(/预计交付日期 · date/);
  fireEvent.click(screen.getByText("所属供应商"));
  for (const f of context.fragments.slice(1))
    expect(screen.getByText(f.text)).toBeTruthy();
  fireEvent.click(screen.getByText("重新生成"));
  await screen.findByText(/上一次成功结果/);
  expect(screen.getByText(/未知概念/).textContent).toContain(
    "/relations/0/target",
  );
  expect(screen.getByText("下载 TTL").closest("button")?.disabled).toBe(false);
});
