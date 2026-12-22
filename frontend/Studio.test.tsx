// @vitest-environment jsdom
import React from "react";
import { QueryClient, QueryClientProvider } from "@tanstack/react-query";
import { render, screen, fireEvent } from "@testing-library/react";
import { expect, test, vi } from "vitest";
import Studio from "./Studio";

test("workspace revision conflict keeps edits and never resubmits", async () => {
  history.replaceState(null, "", "/ontologies/7");
  const workspace = {
    sourceVersionIds: ["42"],
    allowPartial: false,
    decisions: [],
  };
  const saved = { name: "采购", goal: "旧目标", revision: 2, workspace };
  const source = {
    name: "订单",
    type: "SQL",
    sourceId: "1",
    current: { versionId: "43", versionNo: 2, parseStatus: "SUCCESS" },
  };
  const edits: unknown[] = [];
  vi.stubGlobal("fetch", async (url: string, init: RequestInit) => {
    if (init.method === "PUT") {
      edits.push(JSON.parse(String(init.body)));
      return {
        ok: false,
        status: 409,
        json: async () => ({
          findings: [{ path: "/revision", message: "版本已更新" }],
        }),
      };
    }
    return {
      ok: true,
      status: 200,
      json: async () =>
        url.endsWith("/sources")
          ? [source]
          : url.endsWith("/versions")
            ? [
                source.current,
                { ...source.current, versionId: "42", versionNo: 1 },
              ]
            : saved,
    };
  });
  render(
    <QueryClientProvider client={new QueryClient()}>
      <Studio />
    </QueryClientProvider>,
  );
  await screen.findByText("已有新版 v2", {}, { timeout: 5000 });
  const goal = screen.getByDisplayValue("旧目标");
  fireEvent.change(goal, { target: { value: "保留新目标" } });
  expect(screen.getByRole("tab", { selected: true }).textContent).toContain(
    "目标与资料",
  );
  expect(
    screen
      .getByText("3 审阅与采用")
      .closest("[role=tab]")
      ?.getAttribute("aria-disabled"),
  ).toBe("true");
  fireEvent.click(screen.getByText("2 澄清与生成"));
  expect(screen.getByText("生成初稿").closest("button")?.disabled).toBe(true);
  fireEvent.click(screen.getByText("上一步：目标与资料"));
  fireEvent.click(screen.getByText("保存工作区"));
  await screen.findByText(/操作冲突/);
  expect(screen.getByDisplayValue("保留新目标")).toBeTruthy();
  expect(edits).toEqual([{ ...saved, goal: "保留新目标" }]);
});
