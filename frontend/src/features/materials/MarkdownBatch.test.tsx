// @vitest-environment jsdom
import React from "react";
import { QueryClient, QueryClientProvider } from "@tanstack/react-query";
import { fireEvent, render, screen, waitFor } from "@testing-library/react";
import { expect, test, vi } from "vitest";
import MarkdownBatch from "./MarkdownBatch";
import type { Source } from "../../domain/contracts";
import { useRead } from "../../shared/api/client";

test("batch import saves files statically and only queues selected versions on confirmation", async () => {
  const computed = window.getComputedStyle.bind(window);
  vi.stubGlobal("getComputedStyle", (el: Element) => computed(el));
  const docs: unknown[] = [];
  const posts: unknown[] = [];
  const close = vi.fn();
  vi.stubGlobal("fetch", async (url: string, init: RequestInit) => {
    if (init.method === "GET") return { ok: true, json: async () => [...docs] };
    const body = JSON.parse(String(init.body));
    posts.push(body);
    if (url.endsWith("/markdown-jobs")) return { ok: true, json: async () => ({ accepted: 1 }) };
    const id = String(docs.length + 1);
    const doc = { ...body, sourceId: id,
      current: { versionId: id, versionNo: 1, parseStatus: "SUCCESS", parserVersion: "markdown-1" } };
    docs.push(doc);
    return { ok: true, json: async () => doc };
  });
  function Picker() {
    const query = useRead<Source[]>("/7/sources");
    return <MarkdownBatch base="/7" sources={query.data || []} disabled={false} close={close} />;
  }
  render(<QueryClientProvider client={new QueryClient()}><Picker /></QueryClientProvider>);
  const files = ["a.md", "bad.sql", "b.md"].map(name => ({
    name, size: 4, arrayBuffer: async () => new TextEncoder().encode("text").buffer,
  }));
  fireEvent.change(screen.getByLabelText(/批量导入 Markdown/), { target: { files } });
  await screen.findByText(/bad.sql/, {}, { timeout: 5000 });
  const start = await screen.findByText("启动智能解析（2）", {}, { timeout: 5000 });
  expect(posts).toEqual(["a.md", "b.md"].map(name => ({
    name, type: "MARKDOWN", content: "text", parseMode: "STATIC",
  })));
  fireEvent.click(screen.getByText(/b.md/));
  fireEvent.click(start);
  await waitFor(() => expect(close).toHaveBeenCalled());
  expect(posts[2]).toEqual({ versionIds: ["1"] });
  vi.unstubAllGlobals();
}, 20000);
