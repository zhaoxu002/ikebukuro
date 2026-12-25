import clsx from "clsx";
import styles from "./Studio.module.css";
import React, { useEffect, useRef, useState } from "react";
import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { Alert, Button, Input, Modal, Spin, Tag } from "antd";
import { api, Decision, Ontology, useRead, Workspace } from "./api";
import { Failure } from "./RequestState";

type Task = "CLARIFY" | "GENERATE";
type Finding = { code: string; path: string; message: string };
type Question = {
  questionId: string;
  question: string;
  reason: string;
  options: string[];
  evidenceIds: string[];
};
type Run = {
  createdAt?: string;
  modelName?: string;
  durationMs?: number;
  usage?: { promptTokens?: number; completionTokens?: number; totalTokens?: number };
  runId: string;
  task: Task | "REVISE";
  status: "QUEUED" | "RUNNING" | "SUCCEEDED" | "FAILED";
  modelVersionId?: string;
  baseVersionId?: string;
  feedbackIds?: string[];
  result?: { questions: Question[] };
  findings: Finding[];
  clarificationMatches?: boolean;
};
type Budget = {
  inputTokens: number;
  reservedOutput: number;
  contextLimit: number;
  outputLimit: number;
  fits: boolean;
  findings: Finding[];
};
export type RevisionRequest = {
  task: "REVISE";
  revision: number;
  baseVersionId: string;
  feedback: { feedbackId: string; revision: number }[];
};
type Request = { task: Task; revision: number } | RevisionRequest;
export type Runner = ReturnType<typeof useRunner>;

function notes(findings: Finding[]) {
  return findings
    .map((f) => [f.code, f.path, f.message].filter(Boolean).join(" · "))
    .join("；");
}

function active(run: Run) {
  return run.status === "QUEUED" || run.status === "RUNNING";
}

function pendingKey(path: string, request: Request) {
  return [
    "pendingRun",
    path,
    request.task,
    request.revision,
    ...(request.task === "REVISE"
      ? [
          request.baseVersionId,
          ...request.feedback.map((f) => f.feedbackId + "." + f.revision),
        ]
      : []),
  ].join(":");
}

// A lost POST response must use the same key on resubmission. Never store user content.
export async function submitRun(path: string, request: Request) {
  const storageKey = pendingKey(path, request);
  const key = sessionStorage.getItem(storageKey) ?? crypto.randomUUID();
  sessionStorage.setItem(storageKey, key);
  const run = await api<Run>(path + "/runs", "POST", request, key);
  sessionStorage.removeItem(storageKey);
  return run;
}

export function useRunner(path: string, o?: Ontology) {
  const client = useQueryClient();
  const id = o?.activeRunId || o?.lastRunId;
  const startedHere = useRef(false);
  const [plan, setPlan] = useState<{ budget: Budget; request: Request }>();
  const estimate = useMutation({
    mutationFn: async (request: Request) => ({
      request,
      budget: await api<Budget>(path + "/context-estimates", "POST", request),
    }),
    onSuccess: (value) => setPlan(value),
    onError: (_error, request) => {
      if (request.task === "REVISE") {
        requestAnimationFrame(() =>
          document.querySelector("[data-run-controls]")?.scrollIntoView?.(),
        );
      }
    },
  });
  const submit = useMutation({
    mutationFn: (request: Request) => submitRun(path, request),
    onSuccess: (r, request) => {
      setPlan(undefined);
      startedHere.current = true;
      if (request.task === "REVISE") {
        void client.invalidateQueries({
          queryKey: [
            path + "/model-versions/" + request.baseVersionId + "/feedback",
          ],
        });
      }
      client.setQueryData<Ontology>(
        [path],
        (old) => old && { ...old, activeRunId: r.runId, lastRunId: r.runId },
      );
    },
  });
  const current = useQuery({
    queryKey: [path + "/runs/" + id, o?.revision],
    queryFn: () => api<Run>(path + "/runs/" + id),
    enabled: !!id,
    refetchInterval: (q) =>
      q.state.data && !active(q.state.data) ? false : 2000,
  });
  const run = current.data;
  const terminal = !!run && !active(run) && run.runId === o?.activeRunId;
  useEffect(() => {
    if (!terminal || !run) return;
    if (
      run.modelVersionId &&
      (startedHere.current ||
        !location.pathname.includes("/versions/") ||
        location.pathname.endsWith("/versions/" + run.baseVersionId))
    ) {
      location.assign("/ontologies" + path + "/versions/" + run.modelVersionId);
    } else {
      startedHere.current = false;
      if (run.baseVersionId) {
        void client.invalidateQueries({
          queryKey: [
            path + "/model-versions/" + run.baseVersionId + "/feedback",
          ],
        });
      }
      void client.invalidateQueries({ queryKey: [path] });
    }
  }, [terminal, run, path, client]);
  const reset = () => {
    setPlan(undefined);
    estimate.reset();
    submit.reset();
  };
  function prepare(task: Task, retryFailed = false) {
    if (!o) return;
    reset();
    const request = { task, revision: o.revision };
    if (retryFailed) sessionStorage.removeItem(pendingKey(path, request));
    estimate.mutate(request);
  }
  return {
    prepare,
    revise(request: RevisionRequest, retryFailed = false) {
      reset();
      if (retryFailed) sessionStorage.removeItem(pendingKey(path, request));
      estimate.mutate(request);
    },
    reset,
    plan: plan?.request.revision === o?.revision ? plan : undefined,
    estimate,
    submit,
    run,
    error: current.error || estimate.error || submit.error,
    busy: estimate.isPending || submit.isPending,
  };
}

export function RunMetrics({ run }: { run: Run }) {
  if (active(run) || !run.modelName) return null;
  const usage = run.usage;
  return (
    <p className={styles.runMetrics}>
      任务 #{run.runId} · {run.modelName} · 总耗时（含排队）
      {run.durationMs == null ? "未知" : run.durationMs + " ms"} ·{" "}
      {usage
        ? `Token 输入 ${usage.promptTokens ?? "—"} / 输出 ${usage.completionTokens ?? "—"} / 合计 ${usage.totalTokens ?? "—"}`
        : "供应商未返回用量"}
    </p>
  );
}

type ReviewNote = {
  status: string;
  feedbackId: string;
  target: string;
  text: string;
};

export function VersionMetrics({ path, runId }: { path: string; runId: string }) {
  const record = useRead<Run>(path + "/runs/" + runId);
  const exportReview = useMutation({
    mutationFn: async (run: Run) => {
      const version = path + "/model-versions/" + run.modelVersionId;
      const notes = await api<ReviewNote[]>(version + "/feedback");
      const comparison = run.baseVersionId
        ? await api(version + "/diff?fromVersionId=" + run.baseVersionId)
        : undefined;
      const review = {
        exportedAt: new Date().toISOString(),
        ontologyId: path.slice(1),
        modelVersionId: run.modelVersionId,
        runId: run.runId,
        task: run.task,
        createdAt: run.createdAt,
        modelName: run.modelName,
        durationMs: run.durationMs,
        usage: run.usage,
        findings: run.findings.map(({ code, path }) => ({ code, path })),
        comparison,
        feedback: notes.filter((n) => n.status !== "WITHDRAWN"),
      };
      const a = document.createElement("a");
      a.href = URL.createObjectURL(
        new Blob([JSON.stringify(review, null, 2)], { type: "application/json" }),
      );
      a.download = "review-" + run.modelVersionId + ".json";
      a.click();
      setTimeout(() => URL.revokeObjectURL(a.href), 1000);
    },
  });
  if (record.error) return <Failure error={record.error} />;
  const run = record.data;
  if (!run) return null;
  return (
    <>
      <div className={styles.reviewBar}>
        <RunMetrics run={run} />
        <Button
          size="small"
          loading={exportReview.isPending}
          onClick={() => exportReview.mutate(run)}
        >
          下载复核记录
        </Button>
        <small>含本版已保存的意见原文和本轮修订依据，分享前请检查。</small>
      </div>
      <Failure error={exportReview.error} />
    </>
  );
}

export function RunControls({
  runner,
  ontology,
  dirty,
  disabled,
  review,
}: {
  runner: ReturnType<typeof useRunner>;
  ontology: Ontology;
  dirty: boolean;
  review: boolean;
  disabled: boolean;
}) {
  const { prepare, plan, submit, run, reset, error } = runner;
  const budget = plan?.budget;
  const locked = disabled || dirty;
  const retry = run?.task;
  return (
    <div data-run-controls="" className={clsx(styles.sheet, styles.runControls)}>
      {!review && (
        <div className={styles.strip}>
          <div>
            <h2>构建本体</h2>
            <small>
              {dirty
                ? "请先保存工作区。"
                : ontology.activeRunId
                  ? "离开页面不会中断任务。"
                  : "可直接生成，或先分析需要澄清的问题。提交前可查看用量估算。"}
            </small>
          </div>
          <div className={styles.actions}>
            <Button disabled={locked} onClick={() => prepare("CLARIFY")}>
              分析疑问
            </Button>
            <Button
              disabled={locked}
              type="primary"
              onClick={() => prepare("GENERATE")}
            >
              {ontology.latestVersionId ? "重新生成初稿" : "生成初稿"}
            </Button>
          </div>
        </div>
      )}
      {run && !run.modelVersionId && <RunMetrics run={run} />}
      {ontology.activeRunId && (
        <Alert
          type="info"
          icon={<Spin size="small" />}
          showIcon
          title={
            "任务 #" +
            ontology.activeRunId +
            (run?.status === "QUEUED" ? " 排队中" : " 处理中") +
            "，工作区暂时只读"
          }
        />
      )}
      {run?.status === "FAILED" && (
        <Alert
          type="error"
          title={"任务 #" + run.runId + " 失败"}
          description={notes(run.findings)}
          action={
            retry && retry !== "REVISE" ? (
              <Button disabled={locked} onClick={() => prepare(retry, true)}>
                重试
              </Button>
            ) : retry === "REVISE" && run.baseVersionId ? (
              <a
                href={
                  "/ontologies/" +
                  ontology.ontologyId +
                  "/versions/" +
                  run.baseVersionId +
                  "#feedback"
                }
              >
                返回起点 #{run.baseVersionId} 重试
              </a>
            ) : undefined
          }
        />
      )}
      {run?.status === "SUCCEEDED" && run.findings.length > 0 && (
        <Alert type="warning" title={notes(run.findings)} />
      )}
      {plan && budget && !dirty && (
        <Modal
          open
          title={
            plan.request.task === "REVISE"
              ? "修订版本 #" +
                plan.request.baseVersionId +
                " · 已选 " +
                plan.request.feedback.length +
                " 条意见"
              : plan.request.task === "CLARIFY"
                ? "分析疑问"
                : "生成初稿"
          }
          okText={submit.error ? "重新发送" : "确认提交"}
          cancelText="取消"
          okButtonProps={{ disabled: locked || !budget.fits }}
          confirmLoading={submit.isPending}
          onOk={() => submit.mutate(plan.request)}
          onCancel={() => {
            if (!submit.isPending) reset();
          }}
          cancelButtonProps={{ disabled: submit.isPending }}
          closable={!submit.isPending}
          keyboard={!submit.isPending}
          mask={{ closable: false }}
        >
          <Alert
            showIcon
            type={budget.fits ? "info" : "warning"}
            title={budget.fits ? "预计用量" : "超过预算，请减少输入"}
            description={
              <>
                输入 {budget.inputTokens} ＋ 预留输出 {budget.reservedOutput} /
                上下文上限 {budget.contextLimit} tokens　·　输出上限{" "}
                {budget.outputLimit}
              </>
            }
          />
          <p>
            确认后将向模型服务发送建模目标和所选资料片段
            {plan.request.task === "REVISE"
              ? "、已明确回答的内容、起点模型及所选意见"
              : plan.request.task === "GENERATE"
                ? "，包括已明确回答的内容"
                : ""}
            。请先确认资料可外发。
          </p>
          {budget.findings.length > 0 && <p>{notes(budget.findings)}</p>}
          <Failure error={error} />
        </Modal>
      )}
      {(!plan || dirty) && <Failure error={error} />}
    </div>
  );
}

function Evidence({ path, id }: { path: string; id: string }) {
  const [open, setOpen] = useState(false);
  const result = useRead<{ quote: string; name?: string; kind: string }>(
    path + "/evidence/" + encodeURIComponent(id),
    open,
  );
  return (
    <div>
      <Button type="link" size="small" onClick={() => setOpen(!open)}>
        {open ? "收起" : "查看"}依据 · {id}
      </Button>
      {open && (
        <>
          <Failure error={result.error} />
          {result.isLoading && <Spin size="small" />}
          {result.data && (
            <div className={styles.quote}>
              <b>{result.data.name || "建模目标"}</b>
              <div>{result.data.quote}</div>
            </div>
          )}
        </>
      )}
    </div>
  );
}

type AnswersProps = {
  path: string;
  ontology: Ontology;
  recent?: Run;
  disabled: boolean;
  basisChanged: boolean;
  edit: (w: Workspace) => void;
  save: (w: Workspace) => void;
};
export function Answers({
  path,
  ontology,
  recent,
  disabled,
  basisChanged,
  edit,
  save,
}: AnswersProps) {
  const w = ontology.workspace;
  const saved = w.clarificationRunId;
  const fresh =
    recent?.result && recent.clarificationMatches !== false && !basisChanged
      ? recent
      : undefined;
  const older = useRead<Run>(path + "/runs/" + saved, !!saved && !fresh);
  const run = fresh || older.data;
  if (!run?.result) return older.error ? <Failure error={older.error} /> : null;
  const questions = run.result.questions;
  if (!questions.length)
    return (
      <Alert type="success" title="没有需要澄清的问题，可直接生成初稿。" />
    );
  const answers = run.runId === saved ? w.decisions : [];
  function updated(next: Decision[]): Workspace {
    return { ...w, clarificationRunId: run!.runId, decisions: next };
  }
  const incomplete = answers.some(
    (a) => a.state === "ANSWERED" && !a.text?.trim(),
  );
  return (
    <div className={clsx(styles.sheet, styles.questions)}>
      <div className={styles.strip}>
        <h2>澄清问题 · {questions.length}</h2>
        <small>未填写的问题按跳过处理，仅明确回答会作为依据。</small>
      </div>
      {questions.map((q, i) => {
        const a = answers.find((v) => v.questionId === q.questionId);
        function decide(state: Decision["state"], text?: string) {
          const next: Decision = { questionId: q.questionId, state };
          if (state === "ANSWERED" && text?.trim()) next.text = text;
          const rest = answers.filter((x) => x.questionId !== q.questionId);
          edit(
            updated(
              state === "ANSWERED" && !next.text ? rest : [...rest, next],
            ),
          );
        }
        return (
          <div className={styles.question} key={q.questionId}>
            <b>
              {i + 1}. {q.question}
            </b>
            <p>{q.reason}</p>
            {q.evidenceIds.map((id) => (
              <Evidence
                key={run.runId + ":" + id}
                id={id}
                path={path + "/runs/" + run.runId}
              />
            ))}
            <div className={styles.choices}>
              {q.options.map((x) => (
                <Button
                  disabled={disabled}
                  key={x}
                  type={a?.text === x ? "primary" : "default"}
                  onClick={() => decide("ANSWERED", x)}
                >
                  {x}
                </Button>
              ))}
              <Button
                disabled={disabled}
                type={a?.state === "UNSURE" ? "primary" : "default"}
                onClick={() => decide("UNSURE")}
              >
                不确定
              </Button>
              <Button
                disabled={disabled}
                type={a?.state === "SKIPPED" ? "primary" : "default"}
                onClick={() => decide("SKIPPED")}
              >
                跳过
              </Button>
            </div>
            <Input.TextArea
              aria-label={q.question}
              autoSize={{ minRows: 2, maxRows: 8 }}
              placeholder="或输入回答"
              disabled={disabled}
              value={a?.text || ""}
              onChange={(e) => decide("ANSWERED", e.target.value)}
            />
          </div>
        );
      })}
      <div className={styles.choices}>
        <Button
          type="primary"
          disabled={disabled || incomplete}
          onClick={() => save(updated(answers))}
        >
          保存回答
        </Button>
        <Button
          disabled={disabled}
          onClick={() =>
            save(
              updated(
                questions.map((q) => ({
                  questionId: q.questionId,
                  state: "SKIPPED",
                })),
              ),
            )
          }
        >
          全部跳过
        </Button>
        {saved === run.runId && (
          <Tag>
            已回答 {answers.filter((a) => a.state === "ANSWERED").length} 项
          </Tag>
        )}
      </div>
    </div>
  );
}
