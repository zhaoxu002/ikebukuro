// @vitest-environment jsdom
import React from "react";
import { QueryClient, QueryClientProvider } from "@tanstack/react-query";
import {
  cleanup,
  render,
  screen,
  fireEvent,
  waitFor,
} from "@testing-library/react";
import { test, expect, vi, afterEach } from "vitest";
import { Findings } from "./Findings";
import Studio from "../../pages/studio/Studio";
import { RunMetrics, RunControls } from "./Runs";
import { submitRun, useRunner } from "./useRunner";

const ok = (data: unknown) => ({
  ok: true,
  status: 200,
  json: async () => data,
});
const ontology = {
  ontologyId: "7",
  name: "采购",
  goal: "梳理采购订单",
  revision: 2,
  workspace: { allowPartial: false, sourceVersionIds: [], decisions: [] },
};
const clarification = {
  task: "CLARIFY",
  runId: "9",
  status: "SUCCEEDED",
  findings: [],
  result: {
    questions: [
      {
        questionId: "Q1",
        question: "需要供应商吗？",
        reason: "范围不清晰",
        options: ["需要"],
        evidenceIds: ["G1"],
      },
    ],
  },
};
function mount() {
  history.replaceState(null, "", "/ontologies/7");
  render(
    <QueryClientProvider
      client={
        new QueryClient({ defaultOptions: { queries: { retry: false } } })
      }
    >
      <Studio />
    </QueryClientProvider>,
  );
}
afterEach(() => {
  cleanup();
  vi.unstubAllGlobals();
  sessionStorage.clear();
});

test("resend after a transport failure uses the same key, subsequent attempts use a fresh key", async () => {
  const keys: string[] = [];
  vi.stubGlobal("fetch", async (_: string, init: RequestInit) => {
    keys.push(new Headers(init.headers).get("Idempotency-Key")!);
    if (keys.length === 1) throw Error("network");
    return ok({ runId: "3", task: "GENERATE", status: "FAILED", findings: [] });
  });
  const send = () => submitRun("/7", { task: "GENERATE", revision: 2 });
  await expect(send()).rejects.toThrow("network");
  await send();
  await send();
  expect(keys[0]).toBeTruthy();
  expect(keys[1]).toEqual(keys[0]);
  expect(keys[2]).not.toEqual(keys[0]);
});
test("over-limit estimates block submission without creating a run", async () => {
  const computed = window.getComputedStyle.bind(window);
  vi.stubGlobal("getComputedStyle", (el: Element) => computed(el));
  const writes: string[] = [];
  vi.stubGlobal("fetch", async (url: string, init: RequestInit) => {
    if (init.method === "POST") {
      writes.push(url);
      expect(JSON.parse(String(init.body)).harness).toBe(true);
      return ok({
        fits: false,
        inputTokens: 200,
        reservedOutput: 20,
        contextLimit: 150,
        outputLimit: 30,
        findings: [],
      });
    }
    return ok(url.endsWith("/sources") ? [] : ontology);
  });
  mount();
  fireEvent.click(await screen.findByText("下一步：澄清与生成"));
  expect(screen.queryByRole("combobox")).toBeNull();
  expect(screen.queryByText("分析疑问")).toBeNull();
  fireEvent.click(await screen.findByText("生成初稿"));
  const submit = await screen.findByText("确认提交");
  expect(submit.closest("button")?.disabled).toBe(true);
  expect(screen.getByRole("dialog").textContent).toContain("超过预算");
  fireEvent.click(screen.getByText(/^取\s*消$/));
  expect(screen.queryByRole("dialog")).toBeNull();
  expect(writes).toEqual(["/api/v1/ontologies/7/context-estimates"]);
});
test("completed clarification restores questions and saves explicit answers", async () => {
  const writes: unknown[] = [];
  vi.stubGlobal("fetch", async (url: string, init: RequestInit) => {
    if (init.method === "PUT") {
      const body = JSON.parse(String(init.body));
      writes.push(body);
      return ok({ ...ontology, ...body, revision: 3, lastRunId: "9" });
    }
    if (url.endsWith("/evidence/G1"))
      return ok({ quote: "原始证据", kind: "GOAL" });
    if (url.endsWith("/runs/9")) return ok(clarification);
    return ok(url.endsWith("/sources") ? [] : { ...ontology, lastRunId: "9" });
  });
  mount();
  fireEvent.click(await screen.findByText("查看依据 · G1"));
  await screen.findByText("原始证据");
  fireEvent.click(screen.getByText(/^需\s*要$/));
  fireEvent.click(screen.getByText("保存回答"));
  await waitFor(() => expect(writes).toHaveLength(1));
  expect(writes[0]).toMatchObject({
    revision: 2,
    workspace: {
      clarificationRunId: "9",
      decisions: [{ questionId: "Q1", state: "ANSWERED", text: "需要" }],
    },
  });
});

test("metrics distinguish absent usage from zero and hide unfinished totals", () => {
  const run = {
    runId: "8",
    task: "GENERATE" as const,
    status: "FAILED" as const,
    findings: [],
    modelName: "project-model",
    durationMs: 0,
  };
  const view = render(<RunMetrics run={run} />);
  expect(view.container.textContent).toContain("供应商未返回用量");
  expect(view.container.textContent).toContain("0 ms");
  view.rerender(<RunMetrics run={{ ...run, usage: { promptTokens: 0 } }} />);
  expect(view.container.textContent).toContain("输入 0 / 输出 — / 合计 —");
  view.rerender(<RunMetrics run={{ ...run, status: "RUNNING" }} />);
  expect(view.container.textContent).toBe("");
});

test("one build action inherits the adopted version and chooses context automatically", async () => {
  const computed = window.getComputedStyle.bind(window);
  vi.stubGlobal("getComputedStyle", (el: Element) => computed(el));
  const current = { ...ontology, latestVersionId: "12", adoptedVersionId: "10",
    sourceCount: 2, conceptCount: 1, relationCount: 0, updatedAt: "" };
  const estimates: unknown[] = [];
  vi.stubGlobal("fetch", async (url: string, init: RequestInit) => {
    if (url.endsWith("/model-versions")) return ok([{ modelVersionId: "9" }]);
    estimates.push(JSON.parse(String(init.body)));
    return ok({ fits: true, inputTokens: 10, reservedOutput: 50, contextLimit: 600,
      outputLimit: 100, findings: [] });
  });
  function Controls() {
    const runner = useRunner("/7", current);
    return <RunControls runner={runner} ontology={current} dirty={false} disabled={false} review={false} />;
  }
  render(<QueryClientProvider client={new QueryClient()}><Controls /></QueryClientProvider>);
  expect(screen.queryByRole("combobox")).toBeNull();
  fireEvent.click(screen.getByText("更新本体"));
  await screen.findByText("更新本体 · 基于版本 #10");
  expect(estimates).toEqual([{ task: "INCREMENT", revision: 2, baseVersionId: "10", harness: true }]);
}, 15000);

test("coverage separates evidence-only records from invalid targets and exposes raw addresses", () => {
  render(<Findings items={[
    {path:"/coverage/S1#0",code:"KNOWLEDGE_GAP",message:"找不到目标元素",
      mapping:{status:"INVALID",raw:{targets:["K/Bad"]},verified:[],canonicalId:"S1#0"}},
    {path:"/coverage/S1#1",code:"KNOWLEDGE_EXCLUDED",message:"出处",
      mapping:{status:"EVIDENCE_ONLY",verified:[],canonicalId:"S1#1"}},
  ]} />);
  fireEvent.click(screen.getByText("知识覆盖 · 2"));
  fireEvent.click(screen.getByText("映射错误 · 1"));
  fireEvent.click(screen.getByText(/原始映射/));
  expect(screen.getByText(/K\/Bad/)).toBeTruthy();
  expect(screen.getByText("仅作证据 · 1")).toBeTruthy();
});
