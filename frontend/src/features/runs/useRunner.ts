import { useEffect, useRef, useState } from "react";
import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { api } from "../../shared/api/client";
import type { Ontology } from "../../domain/contracts";

type Task = "CLARIFY" | "GENERATE" | "INCREMENT";
export type Finding = {
  step?: unknown;
  severity?: "INFO" | "WARNING" | "ERROR";
  mapping?: { status: string; raw?: unknown; verified: string[]; canonicalId: string };
  code: string;
  path: string;
  message: string;
  review?: { original: unknown; evidenceIds: string[]; retainedBase: boolean };
};
type Question = {
  questionId: string;
  question: string;
  reason: string;
  options: string[];
  evidenceIds: string[];
};
export type Run = {
  createdAt?: string;
  modelName?: string;
  durationMs?: number;
  usage?: { promptTokens?: number; completionTokens?: number; totalTokens?: number };
  runId: string;
  task: Task | "REVISE" | "IMPORT";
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
type Request =
  | { task: "CLARIFY" | "GENERATE"; revision: number; harness?: boolean }
  | { task: "INCREMENT"; revision: number; baseVersionId: string; harness: true }
  | RevisionRequest;
export type Runner = ReturnType<typeof useRunner>;

export function active(run: Run) {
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
      : request.task === "INCREMENT" ? [request.baseVersionId, "harness"] : request.harness ? ["harness"] : []),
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
  const stop = useMutation({
    mutationFn: (runId: string) => api<Run>(path + "/runs/" + runId + "/stop", "POST"),
    onSuccess: () => { void current.refetch(); },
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
  function prepare(baseVersionId?: string, retryFailed = false) {
    if (!o) return;
    reset();
    const request: Request = baseVersionId
      ? { task: "INCREMENT", revision: o.revision, baseVersionId, harness: true }
      : { task: "GENERATE", revision: o.revision, harness: true };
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
    stop,
    run,
    error: current.error || estimate.error || submit.error,
    busy: estimate.isPending || submit.isPending,
  };
}
