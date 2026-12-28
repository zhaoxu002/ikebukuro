import styles from "../../shared/styles/Studio.module.css";
import React, { useState, useEffect, useRef } from "react";
import {
  Alert,
  Button,
  Checkbox,
  Empty,
  Input,
  Modal,
  Popconfirm,
  Radio,
  Select,
  Spin,
  Tag,
} from "antd";
import { useMutation, useQueries, useQueryClient } from "@tanstack/react-query";
import { api, useRead } from "../../shared/api/client";
import { choose, decode, parsing } from "./selection";
import type { Fragment, KnowledgePoint, Source, Span, Summary, Version, Workspace } from "../../domain/contracts";
import { Failure, useGuard } from "../../shared/ui/RequestState";

import MarkdownBatch from "./MarkdownBatch";

const jobs = {
  QUEUED: "等待解析", RUNNING: "智能解析中", SUCCEEDED: "后台解析完成", FAILED: "后台解析失败",
};
const labels = { SUCCESS: "解析成功", PARTIAL: "部分解析", FAILED: "解析失败" };
const colors = { SUCCESS: "green", PARTIAL: "orange", FAILED: "red" };
type Props = {
  base: string;
  sources: Source[];
  workspace: Workspace;
  edit: (w: Workspace) => void;
  dirty: boolean;
  disabled: boolean;
};

function ImportDialog({
  path,
  source,
  original,
  close,
  done,
}: {
  path: string;
  source?: Source;
  original?: Version;
  close: () => void;
  done: (s: Source) => void;
}) {
  const [name, setName] = useState(source?.name || "");
  const [type, setType] = useState(source?.type || "SQL");
  const [content, setContent] = useState(original?.rawContent ?? "");
  const [mode, setMode] = useState<"STATIC" | "LLM">("STATIC");
  const smart = type === "MARKDOWN" && mode === "LLM";
  const [problem, setProblem] = useState("");
  const [reading, setReading] = useState(false);
  const save = useMutation({
    mutationFn: () => {
      const url = source ? path + "/" + source.sourceId + "/versions" : path;
      const fields = source ? { baseVersionId: source.current.versionId } : { name, type };
      const body = { ...fields, content, ...(type === "MARKDOWN" && { parseMode: mode }) };
      return api<Source>(url, "POST", body, undefined, smart ? 3600000 : 60000);
    },
    onSuccess: done,
  });
  const busy = reading || save.isPending;
  useGuard(!!content && !save.isSuccess);
  async function file(f: File) {
    setReading(true);
    setProblem("");
    try {
      if (f.size > 5242883) throw Error("文件超过 5 MiB");
      const value = decode(await f.arrayBuffer());
      setMode("STATIC");
      setContent(value);
      if (!source) {
        setName(f.name);
        setType(/\.(md|markdown)$/i.test(f.name) ? "MARKDOWN" : "SQL");
      }
    } catch (e) {
      setProblem((e as Error).message);
    } finally {
      setReading(false);
    }
  }
  return (
    <Modal
      open
      width={680}
      title={original ? "重新解析 v" + original.versionNo + " · " + name : source ? "替换资料 · " + name : "导入资料"}
      okText={source ? "新增版本" : "导入并解析"}
      confirmLoading={save.isPending}
      okButtonProps={{
        disabled: busy || !!problem || !name.trim() || !content.trim(),
      }}
      onCancel={() => {
        if (!busy) close();
      }}
      onOk={() => save.mutate()}
    >
      <div className={styles.studioForm}>
        {!original && <label>
          选择 UTF-8 文件，或直接粘贴原文（最多 5 MiB）
          <input
            type="file"
            accept=".sql,.md,.markdown"
            disabled={busy}
            onChange={(e) => {
              const selected = e.target.files?.[0];
              if (selected) void file(selected);
              e.target.value = "";
            }}
          />
        </label>}
        <div className={styles.strip}>
          <Input
            placeholder="资料名称"
            aria-label="资料名称"
            maxLength={255}
            value={name}
            disabled={busy || !!source}
            onChange={(e) => setName(e.target.value)}
          />
          <Select
            aria-label="资料类型"
            value={type}
            disabled={busy || !!source}
            onChange={(value) => {
              setMode("STATIC");
              setType(value);
            }}
            options={[
              { label: "SQL DDL", value: "SQL" },
              { label: "Markdown", value: "MARKDOWN" },
            ]}
          />
        </div>
        {type === "MARKDOWN" && (
          <>
            <Radio.Group
              aria-label="解析方式"
              value={mode}
              disabled={busy}
              onChange={(e) => setMode(e.target.value)}
            >
              <Radio value="STATIC">静态解析</Radio>
              <Radio value="LLM">智能解析（LLM）</Radio>
            </Radio.Group>
            {smart ? (
              <Alert type="warning" showIcon
                title="将分批发送过滤后的章节到 DeepSeek。每份最多 32 批，每批最多重试一次，按实际调用计费。请确认资料允许外发。长文档建议使用后台解析。"
              />
            ) : <small>按标题整理章节，保留原文，导入时不调用模型。</small>}
          </>
        )}
        <Input.TextArea
          readOnly={!!original}
          aria-label="原文"
          placeholder="粘贴原文"
          rows={10}
          value={content}
          disabled={busy}
          onChange={(e) => {
            setProblem("");
            setContent(e.target.value);
          }}
        />
        {source && (
          <small>
            当前为 v{source.current.versionNo}，替换后可继续查看和使用历史版本。
          </small>
        )}
        {problem && <Alert type="error" title={problem} />}
        <Failure error={save.error} />
      </div>
    </Modal>
  );
}

function describe(f: Fragment) {
  if (f.titlePath) return f.titlePath.join(" / ") || "正文";
  if (f.column)
    return [
      f.column,
      f.sqlType,
      f.nullable === undefined ? "" : f.nullable ? "可空" : "非空",
      f.comment,
    ]
      .filter(Boolean)
      .join(" · ");
  if (f.constraintType)
    return [
      f.constraintType,
      f.columns?.join(", "),
      f.refTable && "→ " + f.refTable + " (" + f.refColumns?.join(", ") + ")",
      f.expression,
    ]
      .filter(Boolean)
      .join(" ");
  return f.kind === "TABLE" ? "表定义 " + (f.comment || "") : "DDL 原文";
}
const categories = {
  ENTITY: ["业务实体", "blue"], RELATION: ["关系", "cyan"], RULE: ["规则", "purple"],
  CONDITION: ["条件", "gold"], EXCEPTION: ["例外", "volcano"],
  TABLE: ["表格补录", "default"], LEGACY: ["未分类", "default"],
};
function category(p: KnowledgePoint) {
  return p.type ?? p.origin ?? "LEGACY";
}
function Point({ point: p }: { point: KnowledgePoint }) {
  const [label, color] = categories[category(p)];
  return (
    <span className={styles.knowledgePoint}>
      <Tag color={color}>{label}</Tag>{p.statement}
      {p.type && <small>
        {p.type === "RELATION" ? <>{p.subject} → {p.predicate} → {p.object}</> : <>主体 · {p.subject}</>}
        {p.type === "ENTITY" && p.aliases && <><br />别名 · {p.aliases.join("、")}</>}
        {"actor" in p && p.actor && <><br />执行者 · {p.actor}</>}
        {"modality" in p && p.modality && <><br />要求 · {{ MUST: "必须", MUST_NOT: "禁止", MAY: "允许" }[p.modality]}</>}
        {"action" in p && p.action && <><br />动作 · {p.action}</>}
        {"threshold" in p && p.threshold && <><br />门槛 · {p.threshold.property}
          {{ GT: " > ", GE: " ≥ ", LT: " < ", LE: " ≤ ", EQ: " = " }[p.threshold.op]}
          {p.threshold.value}{p.threshold.unit}</>}
        {"condition" in p && p.condition && <><br />条件 · {p.condition}</>}
        {p.type === "EXCEPTION" && <><br />例外情形 · {p.exception}</>}
        {"effect" in p && <><br />结果 · {p.effect}</>}
      </small>}
      <small>原文「{p.quote}」</small>
    </span>
  );
}

const unitLabels = {
  UNPROCESSED: "未处理", PARTIAL: "部分提取", AMBIGUOUS: "定位歧义", NO_FACT: "无业务事实", MATCHED: "摘录已匹配",
};

export function Preview({ version }: { version: Version }) {
  const {
    parsedContent: { fragments, issues },
    rawContent,
  } = version;
  const [span, setSpan] = useState<Span | undefined>(fragments[0]?.span);
  const target = useRef<HTMLElement>(null);
  useEffect(() => {
    target.current?.scrollIntoView?.({ block: "nearest" });
  }, [span]);
  const [filter, setFilter] = useState("");
  const [unitFilter, setUnitFilter] = useState("");
  const [limit, setLimit] = useState(50);
  const units = fragments.flatMap(f => f.units ?? []);
  const selectedUnits = units.filter(u => u.state === unitFilter);
  const pending = units.filter(u => !["MATCHED", "NO_FACT"].includes(u.state)).length;
  const counts = new Map<string, number>();
  let total = 0;
  const groups = new Map<string, Fragment[]>();
  for (const f of fragments) {
    for (const point of f.knowledge ?? []) {
      const key = category(point);
      counts.set(key, (counts.get(key) ?? 0) + 1);
      total++;
    }
    if (filter && !f.knowledge?.some(p => category(p) === filter)) continue;
    const k = f.table ?? (f.kind === "SECTION" ? "文档章节" : "独立语句");
    if (!groups.has(k)) groups.set(k, []);
    groups.get(k)!.push(f);
  }
  return (
    <>
      <small>
        {version.parserVersion}　·　{version.fragmentCount} 个片段　·　
        {version.issueCount} 条提示
      </small>
      {units.length > 0 && <label className={styles.knowledgeFilter}>
        原文核对{" "}
        <select value={unitFilter} onChange={e => {
          const state = e.target.value;
          setUnitFilter(state);
          setLimit(50);
          setSpan(state ? units.find(u => u.state === state)?.span : fragments[0]?.span);
        }}>
          <option value="">按章节查看（{units.length} 个单元，{pending} 个待核对）</option>
          {Object.entries(unitLabels).map(([state, label]) => {
            const n = units.filter(u => u.state === state).length;
            return n > 0 && <option key={state} value={state}>{label}（{n}）</option>;
          })}
        </select>
        <small>按句子及表格行核对。摘录匹配只表示文字可定位，请核对条件和例外。</small>
      </label>}
      {total > 0 && !unitFilter && (
        <label className={styles.knowledgeFilter}>
          知识类型 {" "}
          <select value={filter} onChange={e => {
            const value = e.target.value;
            setFilter(value);
            setSpan(fragments.find(f => !value || f.knowledge?.some(p => category(p) === value))?.span);
          }}>
            <option value="">全部知识点（{total}）</option>
            {Object.entries(categories).map(([key, [label]]) => counts.has(key) &&
              <option key={key} value={key}>{label}（{counts.get(key)}）</option>)}
          </select>
        </label>
      )}
      <div className={styles.preview}>
        <div>
          {unitFilter ? <>
            {selectedUnits.slice(0, limit).map(u => (
              <button type="button" key={u.span.start} aria-pressed={span === u.span} onClick={() => setSpan(u.span)}>
                <b>第 {u.span.startLine} 行 · {unitLabels[u.state]}</b>
                <small>{rawContent.slice(u.span.start, Math.min(u.span.start + 160, u.span.end))}</small>
                {u.reason && <small>{u.reason}</small>}
              </button>
            ))}
            {selectedUnits.length > limit && <button type="button" onClick={() => setLimit(limit + 50)}>显示更多原文</button>}
          </> : <>
          {issues.map((issue, i) => (
            <button
              type="button"
              className={styles.issue}
              key={i}
              disabled={!issue.span}
              onClick={() => setSpan(issue.span)}
            >
              {issue.message}
            </button>
          ))}
          {[...groups].map(([title, rows]) => (
            <div key={title}>
              <b>{title}</b>
              {rows.map((f) => (
                <button
                  type="button"
                  key={f.localId}
                  aria-pressed={f.span === span}
                  onClick={() => setSpan(f.span)}
                >
                  {describe(f)}{f.reused && <Tag>沿用上版提取结果</Tag>}
                  {f.knowledge?.map((point, i) =>
                    (!filter || category(point) === filter) && <Point key={i} point={point} />
                  )}
                  <small>
                    {f.localId}　·　第 {f.span.startLine}–{f.span.endLine} 行
                  </small>
                </button>
              ))}
            </div>
          ))}
          </>}
        </div>
        <pre>
          {span ? (
            <>
              {rawContent.slice(0, span.start)}
              <mark ref={target}>{rawContent.slice(span.start, span.end)}</mark>
              {rawContent.slice(span.end)}
            </>
          ) : (
            rawContent
          )}
        </pre>
      </div>
    </>
  );
}

export default function Materials({
  base,
  sources,
  workspace,
  edit,
  dirty,
  disabled,
}: Props) {
  const path = base + "/sources";
  const client = useQueryClient();
  const [batch, setBatch] = useState<string[]>();
  const pending = sources.filter(parsing).length;
  const [original, setOriginal] = useState<Version>();
  const [dialog, setDialog] = useState<Source | "new">();
  const params = new URLSearchParams(location.search);
  const [focus, setFocus] = useState(params.get("source") || "");
  const [version, setVersion] = useState(params.get("version") || "");
  const histories = useQueries({
    queries: sources.map((s) => {
      const url = path + "/" + s.sourceId + "/versions";
      return { queryKey: [url, s.current.versionId], queryFn: () => api<Summary[]>(url) };
    }),
  });
  const archive = useMutation({
    mutationFn: (s: Source) =>
      api(
        path + "/" + s.sourceId + "?baseVersionId=" + s.current.versionId,
        "DELETE",
      ),
    onSuccess: async () => {
      open("", "");
      await Promise.all(
        [base, path].map((p) => client.invalidateQueries({ queryKey: [p] })),
      );
    },
  });
  function open(id: string, v: string) {
    setFocus(id);
    setVersion(v);
    history.replaceState(
      null,
      "",
      location.pathname +
        (id ? "?" + new URLSearchParams({ source: id, version: v }) : ""),
    );
  }
  function imported(s: Source) {
    setOriginal(undefined);
    setDialog(undefined);
    client.setQueryData<Source[]>([path], (old) => [
      s,
      ...(old || []).filter((x) => x.sourceId !== s.sourceId),
    ]);
    void client.invalidateQueries({
      queryKey: [path + "/" + s.sourceId + "/versions"],
    });
    open(s.sourceId, s.current.versionId);
  }
  const index = sources.findIndex((s) => s.sourceId === focus);
  const source = sources[index];
  const versions = histories[index]?.data || [];
  const v = version || source?.current.versionId;
  const detail = useRead<Version>(
    path + "/" + focus + "/versions/" + v,
    !!source && /^\d+$/.test(v),
  );
  const locked = disabled || archive.isPending;
  const selected = new Set(workspace.sourceVersionIds);
  const items = sources.map((s, i) => {
    const rows = histories[i]?.data || [];
    const picked = rows.find(x => selected.has(x.versionId));
    const shown = picked || s.current;
    const available = shown.parseStatus === "SUCCESS" ||
      (shown.parseStatus === "PARTIAL" && workspace.allowPartial);
    return { s, rows, picked, shown, available };
  });
  const ready = items.every(item => item.rows.length > 0);
  const additions = items
    .filter(item => !item.picked && item.available)
    .map(item => item.shown.versionId);
  return (
    <div className={styles.sheet}>
      <div className={styles.strip}>
        <h2>知识资料 · {sources.length}</h2>
        {sources.length > 0 && (
          <Button
            disabled={locked || !ready || !additions.length}
            onClick={() => edit({
              sourceVersionIds: [...workspace.sourceVersionIds, ...additions],
              allowPartial: workspace.allowPartial,
              decisions: [],
            })}
          >
            全选可用资料
          </Button>
        )}
        <Button disabled={locked} onClick={() => setBatch([])}>批量导入与后台解析</Button>
        <Button disabled={locked} onClick={() => setDialog("new")}>
          导入资料
        </Button>
      </div>
      {batch && <MarkdownBatch base={base} sources={sources} disabled={locked} initialSelection={batch} close={() => setBatch(undefined)} />}
      {pending > 0 && <Alert type="info" showIcon
        title={`还有 ${pending} 份资料正在排队或解析，可继续导入。解析结束后可提交建模任务。`} />}
      <Failure
        error={archive.error || histories.find((q) => q.error)?.error || null}
      />
      {sources.length === 0 && (
        <Empty description="可导入 PostgreSQL DDL 或 Markdown，也可仅保存目标。" />
      )}
      {items.map(({ s, rows, picked, shown, available }) => {
        return (
          <div key={s.sourceId} className={styles.source}>
            <div className={styles.strip}>
              <Checkbox
                checked={!!picked}
                disabled={locked || !rows.length || (!picked && !available)}
                onChange={(e) =>
                  edit(
                    choose(
                      workspace,
                      rows,
                      e.target.checked ? shown.versionId : undefined,
                    ),
                  )
                }
              >
                {s.name}
              </Checkbox>
              <Tag color={colors[shown.parseStatus]}>
                {labels[shown.parseStatus]}
              </Tag>
            </div>
            <small>
              {s.type === "MARKDOWN" && (shown.parserVersion?.startsWith("markdown-llm-") ? "智能解析 · " : "静态解析 · ")}
              #{s.sourceId}　·　{s.type}　·　{picked ? "已选" : "最新"} v
              {shown.versionNo}　·　{shown.fragmentCount} 个片段　·　
              {shown.issueCount} 条提示
            </small>
            {s.parseJob && (
              <div role="status">
                <Tag color={s.parseJob.status === "FAILED" ? "red" : parsing(s) ? "blue" : "green"}>
                  {jobs[s.parseJob.status]}
                </Tag>
                {s.parseJob.message}
                {s.parseJob.status === "FAILED" && (
                  <Button type="link" disabled={locked} onClick={() => setBatch([s.current.versionId])}>重试智能解析</Button>
                )}
                {s.parseJob.status === "SUCCEEDED" && (
                  <Button type="link" onClick={() => open(s.sourceId, s.current.versionId)}>
                    查看解析结果 v{s.current.versionNo}
                  </Button>
                )}
              </div>
            )}
            {picked && picked.versionId !== s.current.versionId && (
              <Tag color="blue">已有新版 v{s.current.versionNo}</Tag>
            )}
            {shown.parseStatus === "PARTIAL" && !workspace.allowPartial && (
              <p>使用该版本前，请允许部分解析或取消选择。</p>
            )}
            {shown.parseStatus === "FAILED" && (
              <p>该版本无法选入，请查看解析提示或更换版本。</p>
            )}
            <div className={styles.actions}>
              <Button
                type="link"
                onClick={() => open(s.sourceId, shown.versionId)}
              >
                查看原文与版本
              </Button>
              <Button
                type="text"
                disabled={locked}
                onClick={() => setDialog(s)}
              >
                替换
              </Button>
              <Popconfirm
                title={"归档 " + s.name + "？"}
                description="所有版本将从资料列表隐藏，已选版本将从工作区移除并清空问答。"
                onConfirm={() => archive.mutate(s)}
              >
                <Button
                  disabled={locked || dirty}
                  title={dirty ? "请先保存工作区再归档" : ""}
                  type="text"
                >
                  归档
                </Button>
              </Popconfirm>
            </div>
          </div>
        );
      })}
      {dialog && (
        <ImportDialog
          path={path}
          source={dialog === "new" ? undefined : dialog}
          original={original}
          close={() => {
            setOriginal(undefined);
            setDialog(undefined);
          }}
          done={imported}
        />
      )}
      {source && (
        <Modal
          open
          width={980}
          footer={null}
          title={source.name}
          onCancel={() => open("", "")}
        >
          <div className={styles.studioForm}>
            <div className={styles.strip}>
              <Select
                aria-label="历史版本"
                value={v}
                onChange={(id) => open(focus, id)}
                options={versions.map((x) => ({
                  value: x.versionId,
                  label:
                    "v" +
                    x.versionNo +
                    " · " +
                    labels[x.parseStatus] +
                    " · " +
                    new Date(x.createdAt).toLocaleString("zh-CN") +
                    (x.versionId === source.current.versionId ? " · 最新" : ""),
                }))}
              />
              {source.type === "MARKDOWN" && (
                <Button
                  disabled={locked || !detail.data}
                  onClick={() => {
                    setOriginal(detail.data);
                    setDialog(source);
                    open("", "");
                  }}
                >
                  重新解析
                </Button>
              )}
              <Button
                type="primary"
                disabled={
                  locked ||
                  !detail.data ||
                  !versions.some((x) => x.versionId === v) ||
                  workspace.sourceVersionIds.includes(v) ||
                  detail.data.parseStatus === "FAILED" ||
                  (detail.data.parseStatus === "PARTIAL" &&
                    !workspace.allowPartial)
                }
                onClick={() => {
                  edit(choose(workspace, versions, v));
                  open("", "");
                }}
              >
                {workspace.sourceVersionIds.includes(v)
                  ? "已选入工作区"
                  : "选入此版本"}
              </Button>
            </div>
            {detail.data?.parseStatus === "PARTIAL" &&
              !workspace.allowPartial && (
                <Alert
                  type="warning"
                  title="选入前请在建模设置中允许部分解析。"
                />
              )}
            <Failure error={detail.error} />
            {detail.isLoading && <Spin />}
            {detail.data && <Preview key={v} version={detail.data} />}
          </div>
        </Modal>
      )}
    </div>
  );
}
