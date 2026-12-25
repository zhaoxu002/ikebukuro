import { useQuery } from "@tanstack/react-query";

export type Decision = {
  questionId: string;
  state: "ANSWERED" | "SKIPPED" | "UNSURE";
  text?: string;
};
export type Workspace = {
  sourceVersionIds: string[];
  allowPartial: boolean;
  decisions: Decision[];
  clarificationRunId?: string;
};
export type Ontology = {
  ontologyId: string;
  name: string;
  goal: string;
  workspace: Workspace;
  revision: number;
  sourceCount: number;
  conceptCount: number;
  relationCount: number;
  updatedAt: string;
  activeRunId?: string;
  lastRunId?: string;
  adoptedVersionId?: string;
  latestVersionId?: string;
};
export type Summary = {
  versionNo: number;
  versionId: string;
  parseStatus: "SUCCESS" | "PARTIAL" | "FAILED";
  fragmentCount: number;
  issueCount: number;
  createdAt: string;
  parserVersion: string;
};
export type Source = {
  sourceId: string;
  name: string;
  type: "SQL" | "MARKDOWN";
  current: Summary;
  parseJob?: {
    jobId: string;
    inputVersionId: string;
    outputVersionId?: string;
    status: "QUEUED" | "RUNNING" | "SUCCEEDED" | "FAILED";
    message?: string;
  };
};
export function parsing(source: Source) {
  return source.parseJob?.status === "QUEUED" || source.parseJob?.status === "RUNNING";
}
export type Span = {
  start: number;
  end: number;
  startLine: number;
  endLine: number;
};
export type KnowledgePoint = { statement: string; quote: string } & (
  | { type?: undefined; origin?: "TABLE" }
  | { type: "ENTITY"; subject: string }
  | { type: "RELATION"; subject: string; predicate: string; object: string; condition?: string }
  | { type: "RULE"; subject: string; effect: string; condition?: string }
  | { type: "CONDITION"; subject: string; condition: string; effect: string }
  | { type: "EXCEPTION"; subject: string; exception: string; effect: string; condition?: string }
);
export type Fragment = {
  localId: string;
  kind: string;
  span: Span;
  table?: string;
  column?: string;
  sqlType?: string;
  nullable?: boolean;
  comment?: string;
  titlePath?: string[];
  knowledge?: KnowledgePoint[];
  constraintType?: string;
  columns?: string[];
  refTable?: string;
  refColumns?: string[];
  expression?: string;
};
export type Version = Summary & {
  rawContent: string;
  parsedContent: {
    issues: { code: string; message: string; span?: Span }[];
    fragments: Fragment[];
  };
};

export async function api<T>(
  path: string,
  method = "GET",
  body?: unknown,
  requestKey?: string,
  timeout = 60000,
): Promise<T> {
  const response = await fetch("/api/v1/ontologies" + path, {
    method,
    headers: {
      ...(body ? { "Content-Type": "application/json" } : {}),
      ...(requestKey ? { "Idempotency-Key": requestKey } : {}),
    },
    body: JSON.stringify(body),
    signal: AbortSignal.timeout(timeout),
  });
  if (!response.ok) {
    const { findings } = await response.json().catch(() => ({}));
    const detail = findings
      ?.map((f: { path: string; message: string }) =>
        [f.path, f.message].join(" "),
      )
      .join("，");
    throw Error(
      (response.status === 409 ? "操作冲突，请保留本地输入并刷新页面。" : "") +
        (detail || "请求失败 " + response.status),
    );
  }
  return response.status === 204 ? (undefined as T) : response.json();
}
export function useRead<T>(path: string, enabled = true) {
  return useQuery<T>({
    queryKey: [path],
    queryFn: () => api<T>(path),
    enabled,
  });
}

export function choose(
  workspace: Workspace,
  history: Summary[],
  id?: string,
): Workspace {
  const ids = workspace.sourceVersionIds.slice();
  const old = ids.findIndex((x) => history.some((v) => v.versionId === x));
  ids.splice(old < 0 ? ids.length : old, old < 0 ? 0 : 1, ...(id ? [id] : []));
  return {
    sourceVersionIds: ids,
    allowPartial: workspace.allowPartial,
    decisions: [],
  };
}

export function decode(bytes: ArrayBuffer) {
  if (bytes.byteLength > 5 * 1024 * 1024 + 3) throw Error("文件超过 5 MiB");
  try {
    return new TextDecoder("utf-8", { fatal: true, ignoreBOM: true }).decode(
      bytes,
    );
  } catch {
    throw Error("无法解码，请选择 UTF-8 文件");
  }
}
