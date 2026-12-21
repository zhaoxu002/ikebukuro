// @vitest-environment jsdom
import React from "react";
import { afterEach, expect, test, vi } from "vitest";
import { QueryClient, QueryClientProvider } from "@tanstack/react-query";
import { cleanup, fireEvent, render, screen } from "@testing-library/react";
import Comparison from "./Comparison";
import model from "../fixtures/draft.json";

afterEach(() => {
  cleanup();
  vi.unstubAllGlobals();
});

function show(unchanged = false) {
  const versions = [
    { modelVersionId: "3", adopted: false, baseVersionId: "1" },
    { modelVersionId: "2", adopted: true },
    { modelVersionId: "1", adopted: false },
  ];
  const newer = structuredClone(model);
  newer.concepts[0].label = "供应订单";
  const modified = {
    target: "K/PurchaseOrder",
    change: "MODIFIED",
    fields: ["label", "evidenceIds"],
    feedbackIds: ["9"],
  };
  const changed = [
    modified,
    {
      target: "K/Supplier",
      change: "REMOVED",
      fields: ["label"],
      feedbackIds: [],
    },
  ];
  const direct = {
    changes: [
      ...(unchanged ? [] : changed),
      {
        target: "I/UrgentPurchaseOrder/PurchaseOrder",
        change: "UNCHANGED",
        fields: [],
        feedbackIds: ["10"],
      },
    ],
    feedback: [
      { feedbackId: "8", target: "MODEL", text: "检查全部术语" },
      ...(!unchanged
        ? [{ feedbackId: "9", target: "K/PurchaseOrder", text: "改为供应订单" }]
        : []),
      {
        feedbackId: "10",
        target: "I/UrgentPurchaseOrder/PurchaseOrder",
        text: "复查继承",
      },
    ],
  };
  const calls: string[] = [];
  vi.stubGlobal("fetch", async (url: string) => {
    const path = url.split("model-versions/")[1];
    calls.push(path);
    const data =
      path === "3/diff?fromVersionId=1"
        ? direct
        : path === "3/diff?fromVersionId=2"
          ? { feedback: [], changes: [{ ...modified, feedbackIds: [] }] }
          : path.includes("/evidence/")
            ? { kind: "GOAL", quote: path.split("/")[0] + "版原文" }
            : { model: path === "3" && !unchanged ? newer : model };
    return { ok: true, status: 200, json: async () => data };
  });
  const client = new QueryClient({
    defaultOptions: { queries: { retry: false } },
  });
  render(
    <QueryClientProvider client={client}>
      <Comparison path="/7" id="3" versions={versions} />
    </QueryClientProvider>,
  );
  return calls;
}

test("A11 compares to the direct parent, groups feedback, and resolves reused IDs against each version", async () => {
  const calls = show();
  await screen.findByText("检查全部术语");
  expect(
    screen.getByText("改为供应订单").closest(".comparison-item")?.textContent,
  ).toContain("修改");
  expect(
    screen.getByText("复查继承").closest(".comparison-item")?.textContent,
  ).toContain("未变化");
  expect(screen.getByText(/其他改动/)).toBeTruthy();
  expect(screen.getByText("采购订单", { selector: "td" })).toBeTruthy();
  expect(screen.getByText("供应订单", { selector: "td" })).toBeTruthy();
  expect(calls.some((path) => path.includes("/evidence/"))).toBe(false);
  for (const link of screen.getAllByText("查看原文 · S3"))
    fireEvent.click(link);
  await screen.findByText("1版原文");
  await screen.findByText("3版原文");
  fireEvent.change(screen.getByLabelText("比较起点"), {
    target: { value: "2" },
  });
  await screen.findByText(/版本改动/);
  expect(screen.queryByText("复查继承")).toBeNull();
  expect(screen.queryByText("检查全部术语")).toBeNull();
  expect(calls).toContain("3/diff?fromVersionId=2");
});

test("A12 keeps unchanged targets and does not claim an issue was solved", async () => {
  show(true);
  await screen.findByText("模型未变化");
  expect(screen.getByText("未变化")).toBeTruthy();
  expect(screen.getByText("复查继承")).toBeTruthy();
  expect(screen.queryByText(/已解决/)).toBeNull();
});
