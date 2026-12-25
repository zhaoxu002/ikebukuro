import clsx from "clsx";
import styles from "../../shared/styles/Studio.module.css";
import React, { useState, useMemo, useEffect } from "react";
import { Alert, Button, Checkbox, Input, Radio, Spin, Tag } from "antd";
import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { api, useRead } from "../../shared/api/client";
import type { Ontology, Fragment } from "../../domain/contracts";
import { Graph, GraphLayout } from "../graph/Graph";
import type { Model, Rule } from "../../domain/model";
import { Failure } from "../../shared/ui/RequestState";
import Comparison from "./Comparison";
import { FeedbackPanel, useFeedback } from "./Feedback";
import { VersionMetrics } from "../runs/Runs";
import type { Finding, Runner } from "../runs/useRunner";

type Version = {
  baseVersionId?: string;
  modelVersionId: string;
  adopted: boolean;
  needsReview: boolean;
  createdAt: string;
};
type Preview = {
  runId: string;
  modelVersionId: string;
  model: Model;
  turtle: string;
  turtleOrigin?: string;
  findings: Finding[];
};
type Evidence = { quote: string } & (
  | { kind: "GOAL" | "ANSWER" | "TURTLE" }
  | {
      kind: "SQL" | "MARKDOWN";
      name: string;
      versionId: string;
      fragment: Fragment;
    }
);
type Row = Model["concepts"][number] & {
  kind: string;
  refs: string[];
  detail?: string;
};
type Props = {
  path: string;
  ontology: Ontology;
  disabled: boolean;
  runner?: Runner;
};

function download({ modelVersionId, turtle }: Preview) {
  const a = document.createElement("a");
  a.href = URL.createObjectURL(
    new Blob([turtle], { type: "text/turtle;charset=utf-8" }),
  );
  a.download = "ontology-" + modelVersionId + ".ttl";
  a.click();
  setTimeout(() => URL.revokeObjectURL(a.href), 1000);
}

export function Download({ path, id }: { path: string; id: string }) {
  const request = useMutation({
    mutationFn: () => api<Preview>(path + "/model-versions/" + id),
    onSuccess: download,
  });
  return (
    <>
      <Button
        type="link"
        loading={request.isPending}
        onClick={() => request.mutate()}
      >
        下载 TTL
      </Button>
      <Failure error={request.error} />
    </>
  );
}

function RuleReview({ preview, base }: { preview: Preview; base: string }) {
  const pending = preview.findings.filter((f) => f.review);
  const model = preview.model;
  if (!pending.length) return null;
  return (
    <section id="rule-review" aria-label="待复核规则">
      <Alert
        type="warning"
        title={`${pending.length} 条规则待复核 · 以下提案未纳入候选模型或 TTL`}
        description={
          <>
            <p>候选模型包含 {model.concepts.length} 个概念、{model.dataProperties.length} 个属性、
              {model.relations.length} 个关系、{model.constraints?.length ?? 0} 条约束、{model.policies?.length ?? 0} 条政策。</p>
            {pending.map(({ path, message, review }, i) => review && (
              <details key={i}>
                <summary>{path} · {message}</summary>
                <p>模型返回的原始规则</p>
                <pre className={styles.reviewScroll}>{JSON.stringify(review.original, null, 2)}</pre>
                {review.evidenceIds.length ? review.evidenceIds.map((id) => (
                  <Citation key={id} base={base} id={id} />
                )) : <p>没有可回查的依据</p>}
              </details>
            ))}
          </>
        }
      />
    </section>
  );
}

function Citation({ base, id }: { base: string; id: string }) {
  const [open, setOpen] = useState(false);
  const { data, isLoading, error } = useRead<Evidence>(
    base + "/evidence/" + encodeURIComponent(id),
    open,
  );
  return (
    <details onToggle={(e) => setOpen(e.currentTarget.open)}>
      <summary>查看依据 · {id}</summary>
      {isLoading && <Spin size="small" />}
      <Failure error={error} />
      {data && (
        <>
          <small>
            {"fragment" in data
              ? data.name +
                " · 版本 #" +
                data.versionId +
                " · 第 " +
                data.fragment.span.startLine +
                "–" +
                data.fragment.span.endLine +
                " 行"
              : data.kind === "GOAL"
                ? "建模目标"
                : data.kind === "TURTLE" ? "导入的 Turtle 原文" : "澄清回答"}
          </small>
          <pre>{data.quote}</pre>
        </>
      )}
    </details>
  );
}

function rowsFor(model: Model): Row[] {
  const names = new Map(model.concepts.map((x) => [x.key, x.label]));
  for (const p of [...model.dataProperties,...model.relations]) names.set(p.key,p.label);
  const name = (k:string) => names.get(k) ?? k;
  const condition = (r: Pick<Rule,"when"|"conditionText">) =>
    r.conditionText || r.when?.map(c => (c.via?name(c.via)+" → ":"")+name(c.property)+" "+c.op+" "+String(c.value)).join(" 且 ") || "始终";
  const restriction = (r: Rule) => r.kind==="DISJOINT" ? "与 "+name(r.other!)+" 互斥"
    : r.kind==="BEFORE" ? "早于 "+name(r.other!)
    : r.kind==="IN" ? "取值 "+r.values?.join("、")
    : r.kind==="RANGE" ? "范围 "+(r.lower?.inclusive?"[":"(")+(r.lower?.value??"−∞")+", "+(r.upper?.value??"∞")+(r.upper?.inclusive?"]":")")
    : "数量 "+(r.min ?? 0)+" 至 "+(r.max ?? "不限");
  const rules = [...(model.constraints ?? []), ...(model.policies ?? [])];
  return [
    ...rules.map(r => ({
      key: r.key,
      label: r.requirement ?? name(r.property??r.scope)+" "+restriction(r),
      kind: r.modality ? "业务规则" : "约束",
      refs: [r.scope, ...(r.actor ? [r.actor] : [])],
      detail: name(r.scope)+" · "+condition(r)+" → "+(r.modality
        ? (r.actor ? name(r.actor)+" " : "")+({MUST:"必须",MAY:"允许",MUST_NOT:"禁止"})[r.modality]+r.requirement
        : name(r.property??r.scope)+" "+restriction(r)),
      description: r.exceptions?.map(e=>"例外（"+condition(e)+"）"+e.effect+" ["+e.evidenceIds.join(", ")+"]").join("；"),
      evidenceIds: [...new Set([...r.evidenceIds,...(r.exceptions??[]).flatMap(e=>e.evidenceIds)])],
    })),
    ...model.concepts.map((x) => ({ ...x, kind: "概念", refs: [x.key] })),
    ...model.dataProperties.map((x) => ({
      ...x,
      kind: "属性",
      refs: [x.owner],
      detail: names.get(x.owner) + " · " + x.dataType,
    })),
    ...model.relations.map((x) => ({
      ...x,
      kind: "关系",
      refs: [x.source, x.target],
      detail: names.get(x.source) + " → " + names.get(x.target),
    })),
    ...model.inheritances.map((x) => ({
      ...x,
      kind: "继承",
      key: x.child + "/" + x.parent,
      label: names.get(x.child) + " 是一种 " + names.get(x.parent),
      refs: [x.child, x.parent],
    })),
  ];
}

// Keep every inheritance edge, but only expand a shared subtree at its first occurrence.
function Hierarchy({
  model,
  selected,
  select,
}: {
  model: Model;
  selected: string;
  select: (key: string) => void;
}) {
  const [collapsed, collapse] = useState(new Set<string>());
  const labels = new Map(model.concepts.map((c) => [c.key, c.label]));
  const children = new Map<string, string[]>();
  const nonRoots = new Set<string>();
  for (const { child, parent } of model.inheritances) {
    if (!children.has(parent)) children.set(parent, []);
    children.get(parent)!.push(child);
    nonRoots.add(child);
  }
  const stack = [...labels.keys()]
    .filter((k) => !nonRoots.has(k))
    .reverse()
    .map((key) => ({ key, parent: "", depth: 0 }));
  const visited = new Set<string>();
  const result = [];
  while (stack.length) {
    const { key, parent, depth } = stack.pop()!;
    const edge = key + "/" + parent;
    const next = children.get(key);
    const expandable = !!next && !visited.has(key);
    const open = !collapsed.has(edge);
    result.push(
      <div key={edge} style={{ paddingLeft: depth * 20 }}>
        {expandable && (
          <button
            aria-label={"展开或收起 " + labels.get(key)}
            aria-expanded={open}
            onClick={() => {
              const updated = new Set(collapsed);
              if (open) updated.add(edge);
              else updated.delete(edge);
              collapse(updated);
            }}
          >
            {open ? "▾" : "▸"}
          </button>
        )}
        <button aria-pressed={key === selected} onClick={() => select(key)}>
          {labels.get(key)}
        </button>
        {parent && (
          <button aria-pressed={edge === selected} onClick={() => select(edge)}>
            查看继承
          </button>
        )}
      </div>,
    );
    if (expandable && open) {
      visited.add(key);
      for (const child of [...next].reverse())
        stack.push({ key: child, parent: key, depth: depth + 1 });
    }
  }
  return <div className={styles.reviewScroll}>{result}</div>;
}

function Review({
  comparison,
  preview,
  base,
  runner,
  disabled,
  revision,
  needsReview,
}: {
  comparison: React.ReactNode;
  preview: Preview;
  base: string;
  runner?: Runner;
  disabled: boolean;
  revision: number;
  needsReview: boolean;
}) {
  const { model, turtle } = preview;
  const findings = preview.findings.filter((f) => !f.review);
  const rows = useMemo(() => rowsFor(model), [model]);
  const [key, select] = useState(model.concepts[0].key);
  const hasFeedback = !!runner;
  const [panel, setPanel] = useState(
    hasFeedback && location.hash === "#feedback" ? "feedback" : "model",
  );
  useEffect(() => {
    if (!hasFeedback) return;
    const followLink = () => {
      if (location.hash === "#feedback") setPanel("feedback");
    };
    window.addEventListener("hashchange", followLink);
    return () => window.removeEventListener("hashchange", followLink);
  }, [hasFeedback]);
  const switchPanel = (next: string) => {
    if (next !== "feedback" && location.hash === "#feedback") {
      window.history.replaceState(
        history.state,
        "",
        location.pathname + location.search,
      );
    }
    setPanel(next);
  };
  const [layout, setLayout] = useState<GraphLayout>("circle");
  const [view, setView] = useState("全景图");
  const [search, setSearch] = useState("");
  const [local, setLocal] = useState(false);
  const [relation, setRelation] = useState("");
  const [copy, setCopy] = useState("");
  const item = rows.find((x) => x.key === key)!;
  const feedback = useFeedback(base, runner);
  const [onlyFeedback, filter] = useState(false);
  const address = (row: Row) => (row.kind === "继承" ? "I/" : "K/") + row.key;
  const labels = new Map(rows.map((row) => [address(row), row.label]));
  const related = feedback.entries.filter((f) => f.target === address(item));
  const matches = rows.filter(
    (x) =>
      (view !== "元素表" ||
        !onlyFeedback ||
        feedback.targets.has(address(x))) &&
      [x.key, x.label, x.detail, x.description, ...x.evidenceIds]
        .join(" ")
        .toLowerCase()
        .includes(search.trim().toLowerCase()),
  );
  const focus = local ? item.refs : undefined;
  const visible = useMemo(() => {
    const relations = model.relations.filter(
      (r) => !relation || relation === r.key,
    );
    const inheritances = relation ? [] : model.inheritances;
    if (!focus) return { ...model, relations, inheritances };
    const keys = new Set(focus);
    for (const r of [
      ...relations.map((x) => [x.source, x.target]),
      ...inheritances.map((x) => [x.child, x.parent]),
    ])
      if (r.some((x) => focus.includes(x))) r.forEach((x) => keys.add(x));
    return {
      ...model,
      concepts: model.concepts.filter((x) => keys.has(x.key)),
      relations: relations.filter(
        (x) => keys.has(x.source) && keys.has(x.target),
      ),
      inheritances: inheritances.filter(
        (x) => keys.has(x.child) && keys.has(x.parent),
      ),
    };
  }, [model, focus, relation]);
  const linked = rows.filter(
    (r) =>
      r.key !== item.key &&
      (item.kind === "概念"
        ? r.refs.includes(key)
        : r.kind === "概念" && item.refs.includes(r.key)),
  );
  const locate = (id: string) => {
    switchPanel("model");
    select(id);
    setSearch("");
    setRelation("");
    setView("全景图");
  };
  const visualization = (
    <>
      <div className={styles.reviewBar}>
        {["全景图", "层级树", "元素表", "Turtle"].map((tab) => (
          <Button
            key={tab}
            type={view === tab ? "primary" : "text"}
            onClick={() => setView(tab)}
          >
            {tab}
          </Button>
        ))}
        <Input
          allowClear
          placeholder="搜索名称、标识或证据 ID"
          value={search}
          onChange={(e) => setSearch(e.target.value)}
          onPressEnter={() => {
            if (matches.length) locate(matches[0].key);
          }}
        />
        <Button
          onClick={async () => {
            try {
              await navigator.clipboard.writeText(turtle);
              setCopy("已复制 TTL");
            } catch {
              setCopy("无法复制，请在 Turtle 中手动复制");
            }
          }}
        >
          复制 TTL
        </Button>
        <Button onClick={() => download(preview)}>下载 TTL</Button>
        {copy && <small role="status">{copy}</small>}
      </div>
      {search.trim() && view !== "元素表" && (
        <div className={styles.reviewResults}>
          {matches.length
            ? matches.map((r) => (
                <button key={r.key} onClick={() => locate(r.key)}>
                  {r.label} · {r.key}
                </button>
              ))
            : "没有匹配的元素"}
        </div>
      )}
      {model.schemaVersion===2 && <Sample key={base} base={base} preview={preview} />}
      {findings.length > 0 && (
        <Alert
          type="warning"
          title={findings.map((f, i) => (
            <div key={i}>
              {f.path} {f.message}
            </div>
          ))}
        />
      )}
      <div className={styles.reviewGrid}>
        <div>
          {panel === "model" && view === "全景图" && (
            <>
              <div className={styles.reviewBar}>
                <select
                  aria-label="节点布局"
                  value={layout}
                  onChange={(e) => setLayout(e.target.value as GraphLayout)}
                >
                  <option value="circle">环形布局</option>
                  <option value="grid">网格布局</option>
                  <option value="cose">力导向布局</option>
                </select>
                <select
                  value={relation}
                  aria-label="关系筛选"
                  onChange={(e) => setRelation(e.target.value)}
                >
                  <option value="">全部关系与继承</option>
                  {model.relations.map((r) => (
                    <option value={r.key} key={r.key}>
                      {r.label} · {r.key}
                    </option>
                  ))}
                </select>
                <Button size="small" onClick={() => setLocal(!local)}>
                  {local ? "显示全部概念" : "只看邻居"}
                </Button>
                <small>
                  显示 {visible.concepts.length}/{model.concepts.length} 个概念
                  · {visible.relations.length} 条关系 ·{" "}
                  {visible.inheritances.length} 条继承
                </small>
              </div>
              <Graph
                layout={layout}
                model={visible}
                select={select}
                selected={["属性","约束","业务规则"].includes(item.kind) ? item.refs[0] : key}
              />
            </>
          )}
          {view === "层级树" && (
            <Hierarchy model={model} selected={key} select={select} />
          )}
          {view === "元素表" && (
            <div className={styles.reviewScroll}>
              <Checkbox
                checked={onlyFeedback}
                onChange={(e) => filter(e.target.checked)}
              >
                只看有意见的元素
              </Checkbox>
              <table>
                <thead>
                  <tr>
                    <th>类型</th>
                    <th>名称及标识</th>
                    <th>关联</th>
                    <th>依据</th>
                  </tr>
                </thead>
                <tbody>
                  {matches.map((r) => (
                    <tr key={r.key} aria-selected={key === r.key}>
                      <td>{r.kind}</td>
                      <td>
                        <button onClick={() => select(r.key)}>{r.label}</button>
                        <small>{r.key}</small>
                      </td>
                      <td>{r.detail}</td>
                      <td>{r.evidenceIds.join("、") || "缺少依据"}</td>
                    </tr>
                  ))}
                </tbody>
              </table>
            </div>
          )}
          {view === "Turtle" && (
            <>
              <small>文件仅包含本体，不含证据或审阅状态。</small>
              <pre className={styles.reviewScroll}>{turtle}</pre>
            </>
          )}
        </div>
        <aside>
          <small>
            {item.kind} · {key}
          </small>
          <h3>{item.label}</h3>
          {item.detail && <div>{item.detail}</div>}
          {item.description && <p>{item.description}</p>}
          {view !== "全景图" && (
            <Button size="small" onClick={() => locate(key)}>
              在图上定位
            </Button>
          )}
          {linked.map((r) => (
            <button
              className={styles.reviewLink}
              key={r.key}
              onClick={() => {
                select(r.key);
                setRelation("");
              }}
            >
              {r.kind} · {r.label} {r.detail}
            </button>
          ))}
          <h4>原文依据</h4>
          {!item.evidenceIds.length && (
            <Alert type="warning" title="缺少依据，请复核此推断" />
          )}
          {item.evidenceIds.map((id) => (
            <Citation key={id} base={base} id={id} />
          ))}
          <Button
            disabled={disabled || feedback.busy}
            onClick={() => feedback.open(address(item))}
          >
            提意见
          </Button>
          {related.map((f) => (
            <p className={styles.feedbackNote} key={f.feedbackId}>
              {f.text}
            </p>
          ))}
        </aside>
      </div>
    </>
  );
  return (
    <>
      <Radio.Group
        data-review-switch="" className={styles.reviewSwitch}
        aria-label="审阅模块"
        value={panel}
        onChange={(e) => switchPanel(e.target.value)}
        buttonStyle="solid"
      >
        <Radio.Button value="compare">版本比较</Radio.Button>
        <Radio.Button value="model">模型可视化</Radio.Button>
        {runner && <Radio.Button value="feedback">继续改进</Radio.Button>}
      </Radio.Group>
      <div hidden={panel !== "compare"}>{comparison}</div>
      <div hidden={panel !== "model"}>{visualization}</div>
      {runner && (
        <FeedbackPanel
          active={panel === "feedback"}
          feedback={feedback}
          labels={labels}
          disabled={disabled}
          runner={runner}
          id={preview.modelVersionId}
          revision={revision}
          needsReview={needsReview}
          locate={(target) => {
            locate(target.slice(2));
            requestAnimationFrame(() =>
              document
                .querySelector("[data-review-switch]")
                ?.scrollIntoView?.({ block: "nearest" }),
            );
          }}
        />
      )}
    </>
  );
}

export default function Versions({ path, ontology, disabled, runner }: Props) {
  const client = useQueryClient();
  const { adoptedVersionId, latestVersionId, revision } = ontology;
  const id =
    location.pathname.match(/\/versions\/(\d+)\/?$/)?.[1] ||
    adoptedVersionId ||
    latestVersionId;
  const listPath = path + "/model-versions";
  const base = listPath + "/" + id;
  const history = useQuery({
    queryKey: [listPath, revision, latestVersionId],
    queryFn: () => api<Version[]>(listPath),
    enabled: !!id,
  });
  const preview = useRead<Preview>(base, !!id);
  const adopt = useMutation({
    mutationFn: () => api<Ontology>(base + "/adopt", "POST", { revision }),
    onSuccess: async (o) => {
      client.setQueryData([path], o);
      await Promise.all(
        [path, listPath, ""].map((p) =>
          client.invalidateQueries({ queryKey: [p] }),
        ),
      );
    },
  });
  if (!id) return null;
  const chosen = history.data?.find((x) => x.modelVersionId === id);
  const href = "/ontologies" + path + "/versions/";
  return (
    <section className={clsx(styles.sheet, styles.versions)} id="model-review">
      <div className={styles.strip}>
        <div className={styles.reviewBar}>
          <h2>模型版本 #{id}</h2>
          <Tag color={adoptedVersionId === id ? "green" : "blue"}>
            {adoptedVersionId === id
              ? "已采用"
              : id === latestVersionId
                ? "最新候选"
                : "历史候选"}
          </Tag>
          {history.data && (
            <select
              aria-label="版本历史"
              value={id}
              onChange={(e) => location.assign(href + e.target.value)}
            >
              {!chosen && <option value={id}>#{id}</option>}
              {history.data.map((v) => (
                <option key={v.modelVersionId} value={v.modelVersionId}>
                  #{v.modelVersionId} · {v.adopted ? "已采用" : "候选"} ·{" "}
                  {new Date(v.createdAt).toLocaleString("zh-CN")}
                </option>
              ))}
            </select>
          )}
          {latestVersionId && latestVersionId !== id && (
            <a href={href + latestVersionId}>查看最新版本 #{latestVersionId}</a>
          )}
          {adoptedVersionId &&
            adoptedVersionId !== id &&
            adoptedVersionId !== latestVersionId && (
              <a href={href + adoptedVersionId}>
                查看已采用版 #{adoptedVersionId}
              </a>
            )}
        </div>
        {id !== adoptedVersionId && (
          <Button
            type="primary"
            loading={adopt.isPending}
            disabled={disabled || !preview.data || !chosen}
            onClick={() => adopt.mutate()}
          >
            确认采用 #{id}
          </Button>
        )}
      </div>
      <Failure error={history.error || preview.error || adopt.error} />
      {preview.data && <RuleReview key={"review-" + base} preview={preview.data} base={base} />}
      {preview.data?.runId && (
        <VersionMetrics path={path} runId={preview.data.runId} />
      )}
      {chosen?.needsReview && (
        <Alert type="warning" title="建模输入已变化，请复查此版本。" />
      )}
      {preview.isLoading && <Spin />}
      {preview.data?.turtleOrigin && (
        <Alert type="info" title={"继承外部 TTL · 导入版本 #" + preview.data.turtleOrigin}
          description="图谱展示可编辑部分。下载 TTL 包含保留的原始 RDF，实例校验仅覆盖可编辑模型。" />
      )}
      {preview.data && !preview.data.model.concepts.length && (
        <>
          <p>此图没有可编辑的命名类。可从此版本增量构建，添加新的概念。</p>
          <Button onClick={() => download(preview.data!)}>下载 TTL</Button>
          <pre className={styles.reviewScroll}>{preview.data.turtle}</pre>
        </>
      )}
      {preview.data && preview.data.model.concepts.length > 0 && (
        <Review
          comparison={
            history.isLoading ? (
              <Spin />
            ) : (
              history.data &&
              (history.data.length < 2 ? (
                <p>目前只有一个版本，生成新版本后即可比较。</p>
              ) : (
                <Comparison path={path} id={id} versions={history.data} />
              ))
            )
          }
          key={base}
          base={base}
          preview={preview.data}
          runner={runner}
          disabled={disabled}
          revision={revision}
          needsReview={!!chosen?.needsReview}
        />
      )}
    </section>
  );
}

type Report = {
  checks: {id:string; key:string; status:string; detail?:string}[];
  shapes: string;
  omitted: string[];
  inferred?: Record<string,string[]>;
};
function Sample({base,preview}:{base:string;preview:Preview}) {
  const [text,setText]=useState(JSON.stringify([{id:"sample",types:[preview.model.concepts[0].key],values:{}}],null,2));
  const request=useMutation({
    mutationFn:async()=>api<Report>(base+"/validate","POST",{instances:JSON.parse(text)}),
  });
  const status:Record<string,string>={PASS:"通过",FAIL:"违规",UNKNOWN:"无法判定",SKIPPED:"未触发",REVIEW:"需复核"};
  const data=request.data;
  return <details>
    <summary>样例数据校验与 SHACL 导出</summary>
    <p>填写 JSON 数组，values 中每个属性填数组，关系填同批实例 ID。十进制用字符串。样例不会保存。仅导出形状时可填 []。</p>
    <Input.TextArea aria-label="样例数据" rows={6} value={text} disabled={request.isPending}
      onChange={e=>{setText(e.target.value);request.reset();}} />
    <Button loading={request.isPending} onClick={()=>request.mutate()}>校验样例</Button>
    {request.error && <Alert type="error" title={request.error.message}/>}
    {data && <>
      <Button onClick={()=>download({...preview,modelVersionId:preview.modelVersionId+"-shapes",turtle:data.shapes})}>下载 SHACL</Button>
      <p>导出仅包含无条件数据约束。未导出项 {data.omitted.join("、")||"无"}</p>
      {Object.entries(data.inferred??{}).map(([id,types])=><p key={id}>{id} 的推断类型 {types.join("、")}</p>)}
      {data.checks.map((r,i)=><p key={i}>{r.id} · {r.key} · {status[r.status]} {r.detail}</p>)}
      {!data.checks.length && <p>无适用检查项</p>}
    </>}
  </details>;
}
