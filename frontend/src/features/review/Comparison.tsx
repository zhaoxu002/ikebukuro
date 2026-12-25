import comparison from "./Comparison.module.css";
import styles from "../../shared/styles/Studio.module.css";
import React, { useState } from "react";
import { Spin, Tag } from "antd";
import type { Model } from "../../domain/model";
import { useRead } from "../../shared/api/client";
import { Failure } from "../../shared/ui/RequestState";

type Props = {
  path: string;
  id: string;
  versions: {
    modelVersionId: string;
    baseVersionId?: string;
    adopted: boolean;
  }[];
};
type Change = {
  target: string;
  change: "ADDED" | "REMOVED" | "MODIFIED" | "UNCHANGED";
  fields: string[];
  feedbackIds: string[];
};
type Note = { feedbackId: string; target: string; text: string };
type Diff = { changes: Change[]; feedback: Note[] };
const status = {
  ADDED: ["新增", "green"],
  REMOVED: ["移除", "red"],
  MODIFIED: ["修改", "blue"],
  UNCHANGED: ["未变化", "default"],
};
const types = {
  constraints: "约束",
  policies: "业务规则",
  concepts: "概念",
  dataProperties: "属性",
  relations: "关系",
  inheritances: "继承",
};
const labels: Record<string, string> = {
  scope: "适用概念", when: "条件", exceptions: "例外", requirement: "要求", modality: "效力",
  type: "类型",
  label: "名称",
  description: "说明",
  key: "标识",
  source: "起点",
  target: "终点",
  child: "子类",
  parent: "父类",
  dataType: "数据类型",
  owner: "所属概念",
  evidenceIds: "依据",
};
type Entry = Record<string, string | string[]>;
type Index = Map<string, Entry>;

function index(model: Model) {
  const entries: Index = new Map();
  for (const group of Object.keys(types) as (keyof typeof types)[]) {
    for (const row of model[group] ?? []) {
      const address =
        "key" in row ? "K/" + row.key : "I/" + row.child + "/" + row.parent;
      const entry: Entry = { type: types[group] };
      for (const [k,v] of Object.entries(row))
        entry[k] = k==="evidenceIds" ? row.evidenceIds : typeof v==="string" ? v : JSON.stringify(v);
      entries.set(address, entry);
    }
  }
  return entries;
}

function name(entries: Index, address: string) {
  const [, child, parent] = address.split("/");
  const concept = (key: string) => entries.get("K/" + key)?.label ?? key;
  return parent
    ? concept(child) + " 是一种 " + concept(parent)
    : concept(child);
}

// A repeated short ID can point to different sources in the two versions.
function Evidence({ url, id }: { url: string; id: string }) {
  const [open, setOpen] = useState(false);
  const query = useRead<{
    name?: string;
    versionId?: string;
    quote: string;
    kind: string;
  }>(url + "/evidence/" + encodeURIComponent(id), open);
  return (
    <details onToggle={(e) => setOpen(e.currentTarget.open)}>
      <summary>查看原文 · {id}</summary>
      {query.isLoading && <Spin size="small" />}
      <Failure error={query.error} />
      {query.data && (
        <>
          <small>
            {query.data.name
              ? query.data.name + " · 版本 #" + query.data.versionId
              : query.data.kind === "GOAL"
                ? "建模目标"
                : "澄清回答"}
          </small>
          <pre>{query.data.quote}</pre>
        </>
      )}
    </details>
  );
}

function value(entries: Index, address: string, field: string, url: string) {
  const data = entries.get(address)?.[field];
  if (Array.isArray(data))
    return data.length
      ? data.map((id) => <Evidence key={url + id} url={url} id={id} />)
      : "缺少依据";
  if (!data) return "—";
  if (["source", "target", "owner", "child", "parent"].includes(field)) {
    const label = name(entries, "K/" + data);
    return label === data ? data : label + "（" + data + "）";
  }
  return data;
}

function Notes({ notes }: { notes: Note[] }) {
  return notes.map((note) => (
    <blockquote key={note.feedbackId}>
      <small>意见 #{note.feedbackId}</small> {note.text}
    </blockquote>
  ));
}

function Results({
  root,
  from,
  to,
  direct,
}: {
  root: string;
  from: string;
  to: string;
  direct: boolean;
}) {
  const oldUrl = root + from;
  const newUrl = root + to;
  const diff = useRead<Diff>(newUrl + "/diff?fromVersionId=" + from);
  const before = useRead<{ model: Model }>(oldUrl);
  const after = useRead<{ model: Model }>(newUrl);
  const error = diff.error || before.error || after.error;
  if (error) return <Failure error={error} />;
  if (!diff.data || !before.data || !after.data) return <Spin size="small" />;

  const oldEntries = index(before.data.model);
  const newEntries = index(after.data.model);
  const { changes, feedback } = diff.data;
  const general = feedback.filter((n) => n.target === "MODEL");
  const submitted = new Map(feedback.map((n) => [n.feedbackId, n]));
  const related = changes.filter((c) => c.feedbackIds.length);
  const other = changes.filter((c) => !c.feedbackIds.length);

  function row(c: Change) {
    const [text, color] = status[c.change];
    const address = c.target;
    const entries = c.change === "REMOVED" ? oldEntries : newEntries;
    const notes = c.feedbackIds
      .map((fid) => submitted.get(fid))
      .filter((x): x is Note => !!x);
    return (
      <article key={address} className={comparison.comparisonItem}>
        <Tag color={color}>{text}</Tag>
        <strong>{name(entries, address)}</strong> <small>{address}</small>
        <Notes notes={notes} />
        {c.fields.length > 0 && (
          <table>
            <thead>
              <tr>
                <th>字段</th>
                <th>版本 #{from}</th>
                <th>版本 #{to}</th>
              </tr>
            </thead>
            <tbody>
              {c.fields.map((f) => (
                <tr key={f}>
                  <th scope="row">{labels[f] || f}</th>
                  <td>{value(oldEntries, address, f, oldUrl)}</td>
                  <td>{value(newEntries, address, f, newUrl)}</td>
                </tr>
              ))}
            </tbody>
          </table>
        )}
      </article>
    );
  }

  return (
    <div className={comparison.comparisonResults}>
      {!direct && <p>当前比较仅展示模型差异。不关联意见。</p>}
      {changes.every((c) => c.change === "UNCHANGED") && (
        <strong>模型未变化</strong>
      )}
      {general.length > 0 && (
        <>
          <h4>整体意见</h4>
          <small>请结合全部改动自行判断意见是否得到落实。</small>
          <Notes notes={general} />
        </>
      )}
      {related.length > 0 && (
        <>
          <h4>本轮意见涉及的元素 · {related.length}</h4>
          {related.map(row)}
        </>
      )}
      {other.length > 0 && (
        <>
          <h4>
            {direct ? "其他改动" : "版本改动"} · {other.length}
          </h4>
          {other.map(row)}
        </>
      )}
    </div>
  );
}

export default function Comparison({ path, id, versions }: Props) {
  const [override, setOverride] = useState<{ target: string; from: string }>();
  const current = versions.find((v) => v.modelVersionId === id);
  if (!current || versions.length < 2) return null;
  const base = current.baseVersionId;
  const target = path + "/" + id;
  const from = override?.target === target ? override.from : base || "";
  return (
    <div className={comparison.comparison}>
      <div className={styles.reviewBar}>
        <b>版本比较</b>
        <select
          aria-label="比较起点"
          value={from}
          onChange={(e) => setOverride({ target, from: e.target.value })}
        >
          <option value="">{from ? "收起比较" : "选择比较起点"}</option>
          {versions
            .filter((v) => v.modelVersionId !== id)
            .map((v) => (
              <option key={v.modelVersionId} value={v.modelVersionId}>
                #{v.modelVersionId}
                {v.modelVersionId === base ? " · 直接修订起点" : ""}
                {v.adopted ? " · 已采用" : ""}
              </option>
            ))}
        </select>
        {from && <span>→ 当前版本 #{id}</span>}
      </div>
      {from && (
        <Results
          key={target + "/" + from}
          root={path + "/model-versions/"}
          from={from}
          to={id}
          direct={base === from}
        />
      )}
    </div>
  );
}
