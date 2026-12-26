// @vitest-environment jsdom
import React from "react";
import { test, expect, vi, afterEach } from "vitest";
import { QueryClient, QueryClientProvider } from "@tanstack/react-query";
import {
  render,
  screen,
  waitFor,
  fireEvent,
  cleanup,
} from "@testing-library/react";
import Studio from "../../pages/studio/Studio";
import model from "../../../../fixtures/draft.json";

vi.mock("../graph/Graph", () => ({ Graph: () => null }));
afterEach(() => {
  cleanup();
  vi.unstubAllGlobals();
  vi.restoreAllMocks();
  sessionStorage.clear();
  history.replaceState(null, "", "/");
});

function mount(failed = false, findings: unknown[] = []) {
  // jsdom does not support Ant Modal’s scrollbar pseudo-element measurement.
  const computed = window.getComputedStyle.bind(window);
  vi.stubGlobal("getComputedStyle", (el: Element) => computed(el));
  history.replaceState(null, "", "/ontologies/7/versions/11");
  const notes = [
    {
      feedbackId: "4",
      target: "K/PurchaseOrder",
      text: "修改名称",
      status: "DRAFT",
      revision: 1,
    },
    {
      feedbackId: "5",
      target: "MODEL",
      text: "整体意见",
      status: "DRAFT",
      revision: 2,
    },
    {
      feedbackId: "6",
      target: "MODEL",
      text: "历史意见",
      status: "WITHDRAWN",
      revision: 2,
    },
  ];
  const ontology = {
    ontologyId: "7",
    name: "采购",
    goal: "采购",
    revision: 3,
    latestVersionId: "11",
    workspace: { sourceVersionIds: [], decisions: [], allowPartial: false },
    lastRunId: failed ? "9" : undefined,
  };
  const writes: { path: string; method: string; body: any }[] = [];
  vi.stubGlobal("fetch", async (path: string, init: RequestInit) => {
    const method = init.method!;
    const body = init.body ? JSON.parse(String(init.body)) : null;
    if (method !== "GET") writes.push({ path, method, body });
    const ok = (data: unknown) => ({
      ok: true,
      status: 200,
      json: async () => structuredClone(data),
    });
    if (path.endsWith("/sources")) return ok([]);
    if (path.endsWith("/model-versions"))
      return ok([
        { modelVersionId: "11", createdAt: new Date().toISOString() },
      ]);
    if (path.endsWith("/model-versions/11"))
      return ok({ modelVersionId: "11", model, turtle: "ttl", findings });
    if (path.endsWith("/feedback")) {
      if (method === "POST")
        notes.push({ ...body, status: "DRAFT", feedbackId: "7", revision: 1 });
      return ok(method === "POST" ? notes.at(-1) : notes);
    }
    if (method === "PATCH") {
      notes[0].revision++;
      notes[0].text = body.text;
      return ok(notes[0]);
    }
    if (method === "DELETE") {
      notes[0].status = "WITHDRAWN";
      return ok(null);
    }
    if (path.endsWith("/runs/9"))
      return ok({
        runId: "9",
        task: "REVISE",
        status: "FAILED",
        baseVersionId: "11",
        feedbackIds: ["4"],
        findings: [],
      });
    if (path.endsWith("/context-estimates"))
      return ok({ fits: true, findings: [] });
    if (path.endsWith("/runs"))
      return ok({ task: "REVISE", status: "QUEUED", runId: "10" });
    if (path.endsWith("/runs/10"))
      return ok({ task: "REVISE", status: "RUNNING", runId: "10" });
    return ok(ontology);
  });
  const client = new QueryClient({
    defaultOptions: { queries: { retry: false } },
  });
  render(
    <QueryClientProvider client={client}>
      <React.Suspense fallback={null}>
        <Studio />
      </React.Suspense>
    </QueryClientProvider>,
  );
  return { notes, writes };
}

const click = async (name: string | RegExp) => {
  const button = await screen.findByText(name);
  await waitFor(() => expect(button.closest("button")?.disabled).toBe(false));
  fireEvent.click(button);
};
const edit = async (text: string) => {
  fireEvent.change(await screen.findByPlaceholderText("描述希望改进的内容"), {
    target: { value: text },
  });
  await click("保存意见");
  await waitFor(() =>
    expect(screen.queryByPlaceholderText("描述希望改进的内容")).toBeNull(),
  );
};

test("A10: scoped inheritance note, edit, withdrawal and explicit selection", async () => {
  const { writes } = mount();
  await screen.findByText("模型版本 #11", {}, { timeout: 5000 });
  expect(screen.getByRole("tab", { selected: true }).textContent).toContain(
    "审阅与采用",
  );
  fireEvent.click(await screen.findByText("版本比较"));
  expect(screen.getByText(/目前只有一个版本/)).toBeTruthy();
  fireEvent.click(screen.getByText("模型可视化"));
  await click("层级树");
  await click("查看继承");
  await click("提意见");
  await edit("请复核继承");
  expect(writes[0].body).toEqual({
    target: "I/UrgentPurchaseOrder/PurchaseOrder",
    text: "请复核继承",
  });
  expect(screen.queryByText("历史意见")).toBeNull();
  fireEvent.click(screen.getByText("继续改进"));
  fireEvent.click(screen.getAllByText(/^编\s*辑$/)[0]);
  await edit("新名称");
  expect(writes[1].body).toEqual({ revision: 1, text: "新名称" });
  fireEvent.click(screen.getAllByText(/^撤\s*回$/)[0]);
  await waitFor(() => expect(screen.queryByText("新名称")).toBeNull());
  expect(writes[2].path).toContain("/feedback/4?revision=2");
  fireEvent.click(screen.getByText("选择 #5"));
  await click("提交意见并修订");
  await click("确认提交");
  await waitFor(() => expect(writes).toHaveLength(5));
  expect(writes[3].body).toEqual({
    task: "REVISE",
    revision: 3,
    baseVersionId: "11",
    feedback: [{ feedbackId: "7", revision: 1 }],
  });
  expect(writes[4].body).toEqual(writes[3].body);
}, 20000);

test("A12: retry refreshes released revisions and keeps unselected drafts out", async () => {
  const { notes, writes } = mount(true);
  fireEvent.click(await screen.findByText("继续改进"));
  await screen.findByText("重试修订");
  notes[0].revision = 3;
  await click("重试修订");
  await screen.findByText("确认提交");
  expect(writes[0].body.feedback).toEqual([{ feedbackId: "4", revision: 3 }]);
  expect(screen.getByRole("dialog").textContent).toContain("修订版本 #11");
  fireEvent.click(screen.getByText(/^取\s*消$/));
  fireEvent.click(screen.getByText("模型可视化"));
  expect(screen.getByText("下载 TTL").closest("[hidden]")).toBeNull();
});

test("a rejected proposal opens an editable model note without submitting it", async () => {
  const { writes } = mount(false, [{
    code: "RULE_REVIEW", path: "/constraints/0/property", message: "无法使用该属性",
    review: {original: {key: "C1"}, evidenceIds: ["S1.M3", "S1.M6"], retainedBase: true},
  }]);
  await click("核对依据与处理");
  expect(screen.getByText("已保留原规则")).toBeTruthy();
  await click("为此规则提意见");
  const input = await screen.findByPlaceholderText("描述希望改进的内容") as HTMLTextAreaElement;
  expect(input.value).toContain("C1（S1.M3、S1.M6）");
  expect(writes).toHaveLength(0);
  await edit("请分开表示考核结果和加入日期");
  expect(writes[0].body).toEqual({target:"MODEL",text:"请分开表示考核结果和加入日期"});
});
