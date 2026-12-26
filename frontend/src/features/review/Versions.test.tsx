// @vitest-environment jsdom
import React from "react";
import { test, expect, vi, afterEach } from "vitest";
import {
  render,
  screen,
  waitFor,
  within,
  fireEvent,
  cleanup,
} from "@testing-library/react";
import { QueryClient, QueryClientProvider } from "@tanstack/react-query";
import Versions from "./Versions";
import type { Ontology } from "../../domain/contracts";
import model from "../../../../fixtures/draft.json";

vi.mock("../graph/Graph", () => ({
  Graph: ({ selected, layout }: { selected: string; layout: string }) => (
    <div data-testid="selected" data-layout={layout}>
      {selected}
    </div>
  ),
}));
const ontology: Ontology = {
  ontologyId: "7",
  revision: 3,
  name: "采购",
  goal: "梳理采购",
  sourceCount: 0,
  conceptCount: 3,
  relationCount: 1,
  updatedAt: "2026-12-17T10:00:00Z",
  workspace: { sourceVersionIds: [], allowPartial: false, decisions: [] },
  adoptedVersionId: "11",
  latestVersionId: "13",
};
afterEach(() => {
  cleanup();
  vi.useRealTimers();
  vi.restoreAllMocks();
  vi.unstubAllGlobals();
  history.replaceState(null, "", "/");
});
function show(path: string, v2=false, findings: unknown[] = []) {
  const computed = window.getComputedStyle.bind(window);
  vi.stubGlobal("getComputedStyle", (el: Element) => computed(el));
  history.replaceState(null, "", path);
  const client = new QueryClient({
    defaultOptions: { queries: { retry: false } },
  });
  const calls: { url: string; method: string; body?: string }[] = [];
  vi.stubGlobal("fetch", async (url: string, init: RequestInit) => {
    calls.push({ url, method: init.method!, body: init.body as string });
    const id = url.split("/").pop();
    const json = async () => {
      if (id === "model-versions")
        return ["13", "12", "11"].map((modelVersionId) => ({
          modelVersionId,
          adopted: modelVersionId === "11",
          createdAt: ontology.updatedAt,
          needsReview: modelVersionId === "12",
        }));
      if (id === "adopt")
        return { ...ontology, revision: 4, adoptedVersionId: "12" };
      if (id === "validate") return {checks:[{id:"sample",key:"Count",status:"FAIL"}],shapes:"",omitted:[]};
      if (v2) return {modelVersionId:id,model:{...model,schemaVersion:2,policies:[],constraints:[{key:"Count",kind:"COUNT",scope:"PurchaseOrder",property:"hasSupplier",min:1,when:[],evidenceIds:["S3"]}]},turtle:"sample",findings:[]};
      if (id === "S3") return { kind: "GOAL", quote: "目标原文" };
      return { modelVersionId: id, model, turtle: "sample", findings };
    };
    return { ok: true, status: 200, json };
  });
  render(
    <QueryClientProvider client={client}>
      <Versions ontology={ontology} path="/7" disabled={false} />
    </QueryClientProvider>,
  );
  return { calls, client };
}
test("A09 adopts only the deep-linked version without opening any evidence and keeps TTL downloadable", async () => {
  const { calls, client } = show("/ontologies/7/versions/12");
  await screen.findByText(/建模输入已变化/);
  await screen.findByText("下载 TTL");
  fireEvent.click(screen.getByText("确认采用 #12"));
  await waitFor(() =>
    expect(client.getQueryData(["/7"])).toMatchObject({
      adoptedVersionId: "12",
      revision: 4,
    }),
  );
  expect(calls.filter((x) => x.method === "POST")).toEqual([
    {
      method: "POST",
      url: "/api/v1/ontologies/7/model-versions/12/adopt",
      body: '{"revision":3}',
    },
  ]);
  expect(calls.some((x) => x.url.includes("/evidence/"))).toBe(false);
  const click = vi
    .spyOn(HTMLAnchorElement.prototype, "click")
    .mockImplementation(() => {});
  vi.useFakeTimers();
  vi.stubGlobal("URL", {
    createObjectURL: () => "blob:ttl",
    revokeObjectURL: vi.fn(),
  });
  fireEvent.click(screen.getByText("下载 TTL"));
  vi.advanceTimersByTime(1000);
  expect(URL.revokeObjectURL).toHaveBeenCalledWith("blob:ttl");
  expect(click.mock.instances[0]).toHaveProperty("download", "ontology-12.ttl");
});
test("prefers the adopted model, links tree/table/graph selection and fetches evidence by version", async () => {
  const { calls } = show("/ontologies/7");
  await screen.findByText("层级树");
  fireEvent.click(screen.getByText("层级树"));
  fireEvent.click(screen.getByText("紧急采购订单"));
  fireEvent.click(screen.getByText("元素表"));
  expect(
    screen
      .getByText("UrgentPurchaseOrder")
      .closest("tr")
      ?.getAttribute("aria-selected"),
  ).toBe("true");
  fireEvent.click(screen.getByText("在图上定位"));
  expect(screen.getByTestId("selected").textContent).toBe(
    "UrgentPurchaseOrder",
  );
  fireEvent.click(screen.getByText("查看依据 · S3"));
  await screen.findByText("目标原文");
  expect(
    calls.some((x) => x.url.endsWith("/model-versions/11/evidence/S3")),
  ).toBe(true);
});

test("review switches panels and preserves the panorama layout", async () => {
  show("/ontologies/7");
  const layout = await screen.findByLabelText("节点布局");
  for (const value of ["circle", "grid", "cose"]) {
    fireEvent.change(layout, { target: { value } });
    expect(screen.getByTestId("selected").dataset.layout).toBe(value);
  }
  fireEvent.click(screen.getByLabelText("版本比较"));
  expect(screen.queryByTestId("selected")).toBeNull();
  expect(screen.getByLabelText("比较起点").closest("[hidden]")).toBeNull();
  fireEvent.click(screen.getByLabelText("模型可视化"));
  expect(screen.getByLabelText("比较起点").closest("[hidden]")).toBeTruthy();
  expect(screen.getByTestId("selected").dataset.layout).toBe("cose");
});
test("sample validation is scoped to the selected v2 model",async()=>{
  const {calls}=show("/ontologies/7/versions/12",true);
  fireEvent.click(await screen.findByText("样例数据校验与 SHACL 导出"));
  fireEvent.click(screen.getByText("校验样例"));
  await screen.findByText(/sample · Count · 违规/);
  expect(calls.some(c=>c.method==="POST" && c.url.endsWith("/12/validate"))).toBe(true);
});

test("review displays excluded proposals and only loads cited evidence on demand", async () => {
  const { calls } = show("/ontologies/7/versions/12", false, [{
    code: "RULE_REVIEW", path: "/policies/1/exceptions/0/when", message: "例外缺少条件",
    review: { original: { key: "RejectedPolicy" }, evidenceIds: ["S3"], retainedBase: false },
  }]);
  await screen.findByText(/1 条规则待复核/);
  fireEvent.click(screen.getByText("核对依据与处理"));
  expect(screen.getByText(/例外缺少条件/)).toBeTruthy();
  fireEvent.click(screen.getByText(/查看原始规则/));
  expect(screen.getByText(/"RejectedPolicy"/)).toBeTruthy();
  expect(calls.some((c) => c.url.includes("/evidence/"))).toBe(false);
  fireEvent.click(within(screen.getByRole("dialog")).getByText("查看依据 · S3"));
  await screen.findByText("目标原文");
  expect(calls.some((c) => c.url.endsWith("/model-versions/12/evidence/S3"))).toBe(true);
});

test("export ignores unfinished samples and requests only shapes", async () => {
  const {calls} = show("/ontologies/7/versions/12", true);
  const click = vi.spyOn(HTMLAnchorElement.prototype, "click").mockImplementation(() => {});
  vi.stubGlobal("URL", {createObjectURL: () => "blob:shapes", revokeObjectURL: () => {}});
  fireEvent.click(await screen.findByText("样例数据校验与 SHACL 导出"));
  fireEvent.change(screen.getByLabelText("样例数据"), {target: {value:"["}});
  fireEvent.click(screen.getByText("校验样例"));
  await screen.findByText(/无法读取 JSON/);
  fireEvent.click(screen.getByText("下载 SHACL"));
  await waitFor(() => expect(click).toHaveBeenCalledOnce());
  expect(calls.filter(c => c.url.endsWith("/validate")).map(c => c.body)).toEqual(['{"instances":[]}']);
});

test("build details stay in the dialog and incomplete review requires adoption confirmation", async () => {
  const {calls} = show("/ontologies/7/versions/12", false, [
    {code:"REVIEW_INCOMPLETE",path:"/issues",message:"保留最近有效候选"},
    {code:"SEMANTIC_GAP",path:"/audit/a",message:"S1.M3 · 资格范围扩大"},
    {code:"NORMALIZED_NUMBER",path:"/constraints/1",message:"已转换数值"},
    {code:"COVERAGE_IGNORED",severity:"ERROR",path:"/coverage",message:'未知编号。原始映射 {"a":1}'},
  ]);
  await screen.findByText("复核未完成");
  expect(screen.queryByText(/资格范围扩大/)).toBeNull();
  fireEvent.click(screen.getByText("构建记录"));
  expect(screen.getByText("业务疑问 · 1")).toBeTruthy();
  expect(screen.getByText(/自动处理/)).toBeTruthy();
  expect(screen.getByText(/"a":1/).closest("details")?.open).toBe(false);
  fireEvent.click(screen.getByRole("button", {name:"Close"}));
  fireEvent.click(screen.getByText("确认采用 #12"));
  expect(calls.some(c => c.url.endsWith("/adopt"))).toBe(false);
  fireEvent.click(screen.getByText("仍然采用当前版本"));
  await waitFor(() => expect(calls.some(c => c.url.endsWith("/12/adopt"))).toBe(true));
});
