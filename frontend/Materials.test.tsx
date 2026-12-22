// @vitest-environment jsdom
import React from "react";
import { QueryClient, QueryClientProvider } from "@tanstack/react-query";
import { fireEvent, render, screen, waitFor } from "@testing-library/react";
import { expect, test, vi } from "vitest";
import Materials from "./Materials";
import type { Source } from "./api";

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
  vi.unstubAllGlobals();
}, 20000);
