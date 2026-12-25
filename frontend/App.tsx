import styles from "./Demo.module.css";
import React, { useEffect, useState, useRef } from "react";
import { Button, Alert, Tag } from "antd";
import cytoscape from "cytoscape";

type Item = {
  key: string;
  label: string;
  description?: string;
  evidenceIds: string[];
};
type Edge = { child: string; parent: string; evidenceIds: string[] };
type Condition = {
  conditionText?: string;
  when?: {via?: string; property: string; op: string; value: string | boolean | number}[];
};
export type Rule = Condition & {
  key: string;
  scope: string;
  evidenceIds: string[];
  property?: string;
  other?: string;
  kind?: string;
  min?: number;
  max?: number;
  lower?: {value: string|number; inclusive: boolean};
  upper?: {value: string|number; inclusive: boolean};
  values?: (string|number|boolean)[];
  actor?: string;
  modality?: "MUST" | "MUST_NOT" | "MAY";
  requirement?: string;
  exceptions?: (Condition & {effect: string; evidenceIds: string[]})[];
};
export type Model = {
  schemaVersion?: 2;
  constraints?: Rule[];
  policies?: Rule[];
  concepts: Item[];
  relations: (Item & { source: string; target: string })[];
  dataProperties: (Item & { owner: string; dataType: string })[];
  inheritances: Edge[];
};
type Context = {
  goal: string;
  fragments: {
    id: string;
    sourceVersionId: string;
    line: number;
    text: string;
  }[];
};
type Preview = {
  model: Model;
  turtle: string;
  findings: { path: string; message: string }[];
};

async function request<T>(action: string): Promise<T> {
  const response = await fetch("/api/demo/" + action, {
    method: action === "context" ? "GET" : "POST",
    signal: AbortSignal.timeout(15000),
  });
  const data = await response.json();
  if (!response.ok)
    throw Error(
      data.findings
        ?.map(
          (f: { path: string; message: string }) =>
            (f.path || "/") + " · " + f.message,
        )
        .join("，") || response.statusText,
    );
  return data;
}

export function elements(m: Model) {
  return [
    ...m.concepts.map((n) => ({ data: { id: n.key, label: n.label } })),
    ...m.relations.map((r) => ({
      data: { id: r.key, label: r.label, source: r.source, target: r.target },
    })),
    ...m.inheritances.map((e) => ({
      classes: "isa",
      data: {
        id: e.child + "/" + e.parent,
        label: "是一种",
        source: e.child,
        target: e.parent,
      },
    })),
  ];
}

export type GraphLayout = "circle" | "grid" | "cose";

export function Graph({
  layout = "circle",
  model,
  select,
  selected,
}: {
  layout?: GraphLayout;
  selected?: string;
  model: Model;
  select: (id: string) => void;
}) {
  const ref = useRef<HTMLDivElement>(null);
  const instance = useRef<cytoscape.Core | null>(null);
  useEffect(() => {
    const cy = cytoscape({
      container: ref.current!,
      elements: elements(model),
      layout:
        layout === "cose"
          ? {
              name: "cose",
              animate: false,
              padding: 55,
              idealEdgeLength: () => 120,
            }
          : { name: layout, padding: 55, avoidOverlap: true },
      style: [
        {
          selector: "node",
          style: {
            label: "data(label)",
            shape: "round-rectangle",
            width: 145,
            height: 55,
            "background-color": "#e5efff",
            "border-color": "#6396ed",
            "border-width": 1,
            "text-valign": "center",
            color: "#153f83",
          },
        },
        {
          selector: "edge",
          style: {
            label: "data(label)",
            "curve-style": "bezier",
            "target-arrow-shape": "triangle",
            "line-color": "#3678cf",
            "target-arrow-color": "#3678cf",
            "text-background-opacity": 1,
            "text-background-color": "white",
            "text-background-padding": "5px",
            "font-size": 13,
          },
        },
        {
          selector: ".isa",
          style: {
            "line-style": "dashed",
            "line-color": "#78928f",
            "target-arrow-color": "#78928f",
          },
        },
        {
          selector: ":selected",
          style: { "overlay-color": "#1677ff", "overlay-opacity": 0.14 },
        },
      ],
    });
    instance.current = cy;
    cy.on("tap", "node,edge", (e) => select(e.target.id()));
    const resize = new ResizeObserver(() => {
      cy.resize();
      cy.fit(undefined, 50);
    });
    resize.observe(ref.current!);
    return () => {
      resize.disconnect();
      cy.destroy();
    };
  }, [model, select, layout]);
  useEffect(() => {
    const cy = instance.current;
    if (cy && selected) {
      cy.elements().unselect();
      const target = cy.getElementById(selected).select();
      if (target.length && cy.zoom() < 0.55) {
        cy.zoom(0.85);
        cy.center(target);
      }
    }
  }, [model, selected, layout]);
  return <div data-graph="" ref={ref} />;
}

export default function App() {
  const [context, setContext] = useState<Context>();
  const [preview, setPreview] = useState<Preview>();
  const [selected, select] = useState("");
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState("");
  async function load(generate: boolean) {
    setBusy(true);
    setError("");
    try {
      if (!context) setContext(await request<Context>("context"));
      if (generate) {
        const next = await request<Preview>("generate");
        setPreview(next);
        select(next.model.concepts[0].key);
      }
    } catch (e) {
      setError(e instanceof Error ? e.message : "请求失败");
    } finally {
      setBusy(false);
    }
  }
  useEffect(() => {
    void load(false);
  }, []);
  const m = preview?.model;
  const name = (key: string) => m?.concepts.find((c) => c.key === key)?.label;
  const items: Item[] = m
    ? [
        ...m.concepts,
        ...m.relations.map((r) => ({
          ...r,
          description: [name(r.source) + " → " + name(r.target), r.description]
            .filter(Boolean)
            .join(" · "),
        })),
        ...m.inheritances.map((e) => ({
          ...e,
          key: e.child + "/" + e.parent,
          label: name(e.child) + " 是一种 " + name(e.parent),
        })),
        ...m.dataProperties,
      ]
    : [];
  const current = items.find((i) => i.key === selected);
  function download() {
    const a = document.createElement("a");
    a.href = URL.createObjectURL(
      new Blob([preview!.turtle], { type: "text/turtle;charset=utf-8" }),
    );
    a.download = "procurement.ttl";
    a.click();
    setTimeout(() => URL.revokeObjectURL(a.href), 1000);
  }
  return (
    <main data-demo="" className={styles.demo}>
      <header>
        <b>IKEBUKURO　 /　 本体工作台</b>
        <Tag color="blue">演示数据</Tag>
      </header>
      <section>
        <div>
          <h1>采购业务本体</h1>
          {context?.goal}
        </div>
        <Button loading={busy} type="primary" onClick={() => load(true)}>
          {error ? "重试" : preview ? "重新生成" : "生成样例草稿"}
        </Button>
        <Button disabled={!preview} onClick={download}>
          下载 TTL
        </Button>
      </section>
      {error && <Alert type="error" showIcon title={error} />}
      {preview && error && <p>上一次成功结果 · 仍可下载</p>}
      {preview?.findings.map((f) => (
        <Alert key={f.path} type="warning" title={f.path + " " + f.message} />
      ))}
      <article>
        <div className={styles.workspace}>
          {m ? (
            <>
              <nav>
                {m.concepts.length} 个概念　{m.dataProperties.length} 个属性　
                {m.relations.length} 条关系　{m.inheritances.length} 条继承
              </nav>
              <Graph model={m} select={select} />
              <footer>
                {items.map((i) => (
                  <Button
                    key={i.key}
                    type={selected === i.key ? "primary" : "text"}
                    onClick={() => select(i.key)}
                  >
                    {i.label}
                  </Button>
                ))}
              </footer>
            </>
          ) : (
            <div className={styles.empty}>生成草稿后，在这里查看业务关系</div>
          )}
        </div>
        <aside>
          {current ? (
            <>
              <small>元素详情</small>
              <h2>{current.label}</h2>
              {current.description}
              {m?.dataProperties
                .filter((a) => a.owner === selected)
                .map((a) => (
                  <p key={a.key}>
                    <Button onClick={() => select(a.key)}>
                      {a.label} · {a.dataType}
                    </Button>
                  </p>
                ))}
              <h3>原文依据</h3>
              {!current.evidenceIds.length && "缺少依据"}
              {current.evidenceIds
                .map((id) => context?.fragments.find((f) => f.id === id))
                .map(
                  (f) =>
                    f && (
                      <blockquote key={f.id}>
                        <small>
                          {f.id} · {f.sourceVersionId} · 第 {f.line} 行
                        </small>
                        <p>{f.text}</p>
                      </blockquote>
                    ),
                )}
              <Button disabled>提意见（后续开放）</Button>
            </>
          ) : (
            <>
              <h2>建模资料</h2>
              {context?.fragments.map((f) => (
                <blockquote key={f.id}>
                  {f.sourceVersionId}
                  <p>{f.text}</p>
                </blockquote>
              ))}
            </>
          )}
        </aside>
      </article>
      {preview && (
        <details>
          <summary>Turtle 源码 · 导出不含证据和审阅状态</summary>
          <pre>{preview.turtle}</pre>
        </details>
      )}
    </main>
  );
}
