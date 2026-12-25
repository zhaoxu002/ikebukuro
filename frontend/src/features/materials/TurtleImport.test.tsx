// @vitest-environment jsdom
import React from "react";
import { QueryClient, QueryClientProvider } from "@tanstack/react-query";
import { cleanup, render, screen, fireEvent } from "@testing-library/react";
import { test, expect, vi, afterEach } from "vitest";
import TurtleImport from "./TurtleImport";

afterEach(() => { cleanup(); vi.unstubAllGlobals(); });

test("preview uses the current revision and editing the base invalidates it", async () => {
  const computed = window.getComputedStyle.bind(window);
  vi.stubGlobal("getComputedStyle", (el: Element) => computed(el));
  const calls: unknown[] = [];
  vi.stubGlobal("fetch", async (url: string, init: RequestInit) => {
    calls.push([url, init.method, JSON.parse(String(init.body))]);
    return { ok: true, status: 200, json: async () => ({
      triples: 1, concepts: 0, dataProperties: 0, relations: 0,
      inheritances: 0, constraints: 0, policies: 0, findings: [],
    }) };
  });
  render(<QueryClientProvider client={new QueryClient()}>
    <TurtleImport path="/7" revision={3} disabled={false} />
  </QueryClientProvider>);
  fireEvent.click(screen.getByText("导入外部 TTL"));
  const content = "<a> <b> <c> .";
  fireEvent.change(await screen.findByLabelText("Turtle 原文"), { target: { value: content } });
  fireEvent.click(screen.getByText("预览导入"));
  await screen.findByText("创建候选版本");
  expect(calls).toEqual([[expect.stringContaining("/7/model-versions/import-turtle"),
    "POST", { content, revision: 3, previewOnly: true }]]);
  fireEvent.change(screen.getByLabelText("基础 IRI"), { target: { value: "https://example.org/" } });
  await screen.findByText("预览导入");
  expect(calls).toHaveLength(1);
}, 15000);
