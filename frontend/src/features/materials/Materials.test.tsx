// @vitest-environment jsdom
import React from "react";
import { QueryClient, QueryClientProvider } from "@tanstack/react-query";
import { cleanup, fireEvent, render, screen, waitFor } from "@testing-library/react";
import { afterEach, expect, test, vi } from "vitest";
import Materials, { Preview } from "./Materials";
import type { Source } from "../../domain/contracts";

afterEach(() => {
  cleanup();
  vi.unstubAllGlobals();
});

test("Markdown reparse requires opt-in and sends the original as a new version", async () => {
  const computed = window.getComputedStyle.bind(window);
  vi.stubGlobal("getComputedStyle", (el: Element) => computed(el));
  const current = {
    versionId: "3", versionNo: 2, parserVersion: "markdown-1",
    parseStatus: "SUCCESS", fragmentCount: 1, issueCount: 0,
    createdAt: "2026-01-01T00:00:00Z", contentHash: "abc",
  } as const;
  const source: Source = { sourceId: "1", name: "采购", type: "MARKDOWN", current };
  const rawContent = "# 采购📎\r\n需审批";
  const posts: unknown[] = [];
  vi.stubGlobal("fetch", async (url: string, init: RequestInit) => {
    if (init.method === "POST") {
      posts.push(JSON.parse(String(init.body)));
      return { ok: false, status: 422, json: async () => ({ findings: [{ message: "未配置模型" }] }) };
    }
    return {
      ok: true, status: 200,
      json: async () => url.endsWith("/versions") ? [current] : {
        ...current, rawContent, parsedContent: { fragments: [], issues: [] },
      },
    };
  });
  render(
    <QueryClientProvider client={new QueryClient()}>
      <Materials base="/7" sources={[source]} dirty={false} disabled={false}
        workspace={{ sourceVersionIds: [], allowPartial: false, decisions: [] }}
        edit={vi.fn()} />
    </QueryClientProvider>,
  );
  fireEvent.click(screen.getByText("查看原文与版本"));
  const reparse = screen.getByText("重新解析").closest("button")!;
  await waitFor(() => expect(reparse.disabled).toBe(false));
  fireEvent.click(reparse);
  expect(screen.getByRole<HTMLInputElement>("radio", { name: "静态解析" }).checked).toBe(true);
  fireEvent.click(screen.getByText("智能解析（LLM）"));
  expect(screen.getByText(/允许外发/)).toBeTruthy();
  fireEvent.click(screen.getByText("新增版本"));
  await screen.findByText(/未配置模型/);
  expect(posts).toEqual([{ baseVersionId: "3", content: rawContent, parseMode: "LLM" }]);
}, 20000);

test("select all keeps pinned versions and respects partial consent and read-only state", () => {
  const client = new QueryClient({ defaultOptions: { queries: { staleTime: Infinity } } });
  const sources: Source[] = (["SUCCESS", "SUCCESS", "PARTIAL", "FAILED"] as const)
    .map((parseStatus, i) => ({
      sourceId: String(i + 1), name: "资料" + i, type: i === 1 ? "SQL" : "MARKDOWN",
      current: {
        versionId: String(i + 10), versionNo: 2, parseStatus, fragmentCount: 1,
        issueCount: 0, createdAt: "", parserVersion: "test",
      },
    }));
  for (const s of sources) {
    const rows = [s.current];
    if (s.sourceId === "1") rows.push({ ...s.current, versionId: "7", versionNo: 1 });
    client.setQueryData(["/7/sources/" + s.sourceId + "/versions", s.current.versionId], rows);
  }
  const edit = vi.fn();
  const form = (allowPartial: boolean, disabled: boolean, sourceVersionIds = ["7"]) => (
    <QueryClientProvider client={client}>
      <Materials base="/7" sources={sources} dirty={false} disabled={disabled}
        workspace={{ sourceVersionIds, allowPartial, clarificationRunId: "9",
          decisions: [{ questionId: "Q1", state: "SKIPPED" }] }}
        edit={edit} />
    </QueryClientProvider>
  );
  const view = render(form(false, true));
  const button = screen.getByText("全选可用资料").closest("button")!;
  expect(button.disabled).toBe(true);
  view.rerender(form(false, false));
  expect(edit).not.toHaveBeenCalled();
  fireEvent.click(button);
  expect(edit).toHaveBeenCalledWith({ sourceVersionIds: ["7", "11"], allowPartial: false, decisions: [] });
  view.rerender(form(true, false));
  fireEvent.click(button);
  expect(edit).toHaveBeenLastCalledWith({ sourceVersionIds: ["7", "11", "12"], allowPartial: true, decisions: [] });
  view.rerender(form(true, false, ["7", "11", "12"]));
  expect(button.disabled).toBe(true);
}, 20000);

test("knowledge filters retain the evidence and distinguish exceptions, supplements and legacy points", () => {
  render(<Preview version={{
    versionId: "4", versionNo: 3, parserVersion: "markdown-llm-3", parseStatus: "SUCCESS",
    fragmentCount: 1, issueCount: 0, createdAt: "", rawContent: "客户提交申请。加急申请免审。",
    parsedContent: { issues: [], fragments: [{
      kind: "SECTION", localId: "M1", titlePath: ["申请"],
      span: { start: 0, end: 14, startLine: 1, endLine: 1 },
      knowledge: [
        { type: "RELATION", subject: "客户", predicate: "提交", object: "申请", statement: "客户提交申请", quote: "客户提交申请" },
        { type: "EXCEPTION", subject: "申请", exception: "加急", effect: "免审", statement: "加急申请无需审批", quote: "加急申请免审" },
        { statement: "原有知识", quote: "申请" },
        { statement: "补充知识", quote: "申请", origin: "TABLE" },
      ],
    }] },
  }} />);
  expect(screen.getByText("客户 → 提交 → 申请")).toBeTruthy();
  expect(screen.getByText("表格补录")).toBeTruthy();
  expect(screen.getByText("未分类")).toBeTruthy();
  const select = screen.getByRole("combobox", { name: /知识类型/ });
  fireEvent.change(select, { target: { value: "EXCEPTION" } });
  expect(screen.queryByText("关系")).toBeNull();
  expect(screen.getByText(/例外情形 · 加急/).textContent).toContain("结果 · 免审");
  expect(screen.getByText("原文「加急申请免审」")).toBeTruthy();
});

test("原文核对按 UTF-16 位置高亮漏掉的句子，展示门槛和别名", () => {
  const rawContent = "订单📎金额超过100元需审批。\r\n紧急订单免审。";
  const start = rawContent.indexOf("紧急");
  const span = { start: 0, end: rawContent.length, startLine: 1, endLine: 2 };
  render(<Preview version={{
    versionId: "5", versionNo: 4, parserVersion: "markdown-llm-4", parseStatus: "PARTIAL",
    fragmentCount: 1, issueCount: 1, createdAt: "", rawContent,
    parsedContent: { issues: [{ code: "SOURCE_GAP", message: "请复核" }], fragments: [{
      kind: "SECTION", localId: "M1", titlePath: [], span,
      units: [{ state: "UNPROCESSED", span: { ...span, start, startLine: 2 } }],
      knowledge: [
        { type: "ENTITY", subject: "订单", aliases: ["采购单"], statement: "订单", quote: "订单" },
        { type: "RULE", subject: "订单", condition: "超过100元", threshold: { property: "金额", op: "GT", value: "100", unit: "元" },
          modality: "MUST", action: "审批", effect: "需审批", statement: "订单金额超过100元需审批", quote: "金额超过100元需审批" },
      ],
    }] },
  }} />);
  expect(screen.getByText(/门槛 · 金额 > 100元/)).toBeTruthy();
  expect(screen.getByText(/别名 · 采购单/)).toBeTruthy();
  fireEvent.change(screen.getByRole("combobox", { name: /原文核对/ }), { target: { value: "UNPROCESSED" } });
  expect(document.querySelector("mark")?.textContent).toBe("紧急订单免审。");
});
