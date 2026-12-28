import { useState } from "react";
import { Button, Modal, Space, Tag } from "antd";
import type { Finding } from "./useRunner";

const labels: Record<string,string> = {
  INVALID: "映射错误", OMITTED: "未覆盖", PARTIAL: "部分覆盖", CONFLICT: "存在冲突",
  MERGED: "已合并", LINKED: "已关联", EVIDENCE_ONLY: "仅作证据", OUT_OF_SCOPE: "范围外",
};

const incomplete = ["INSPECTION_INCOMPLETE", "REVIEW_INCOMPLETE", "SOURCE_GAP"];
const business = ["NEEDS_CLARIFICATION", "SEMANTIC_GAP"];

export function reviewRisks(items: Finding[]) {
  return {
    pending: items.filter(f => f.review).length,
    unfinished: items.some(f => incomplete.includes(f.code)),
    questions: items.filter(f => business.includes(f.code) || f.mapping?.status === "CONFLICT").length,
    errors: items.filter(f => f.severity === "ERROR" && !f.review).length,
  };
}

function Message({ item }: { item: Finding }) {
  const { code, message, path } = item;
  const split = code === "COVERAGE_IGNORED" ? message.indexOf("原始映射 ") : -1;
  return <li>
    {code === "NEEDS_CLARIFICATION" && <Tag>请确认业务含义</Tag>}
    {code === "SEMANTIC_GAP" && <Tag>请核对原文</Tag>}
    {item.severity === "ERROR" && <Tag color="error">错误</Tag>}
    {split < 0 ? message : message.slice(0, split)}
    {path && <small>　{path}</small>}
    {split >= 0 && <details><summary>原始映射</summary><code>{message.slice(split + "原始映射 ".length)}</code></details>}
  </li>;
}

export function Findings({ items }: { items: Finding[] }) {
  const steps = items.filter(f => f.code === "HARNESS_STEP");
  const general = items.filter(f => !f.mapping &&
    !["HARNESS_STEP","HARNESS","ESTIMATE_APPROXIMATE","STAGED"].includes(f.code));
  const mapped = items.filter(f => f.mapping);
  const [panel, setPanel] = useState<"build" | "coverage">();
  const { unfinished, questions, errors } = reviewRisks(items);
  const groups = [
    { title: "复核缺口", rows: general.filter(f => incomplete.includes(f.code) || f.code === "HINT_REJECTED") },
    { title: "业务疑问", rows: items.filter(f => business.includes(f.code) || f.mapping?.status === "CONFLICT") },
    { title: "构建提示", rows: general.filter(f => ![...incomplete, ...business, "HINT_REJECTED", "NORMALIZED_NUMBER"].includes(f.code)) },
    { title: "自动处理（通常无需操作）", rows: general.filter(f => f.code === "NORMALIZED_NUMBER") },
  ];
  return <>
    <Space wrap>
      {unfinished && <Tag color="warning">复核未完成</Tag>}
      {errors > 0 && <Tag color="error">{errors} 条错误</Tag>}
      {questions > 0 && <Tag color="warning">{questions} 条业务疑问</Tag>}
      {!!(general.length || steps.length || questions) && <Button onClick={() => setPanel("build")}>构建记录</Button>}
      {mapped.some(f => f.mapping?.status === "PARTIAL") && <Tag color="warning">存在部分覆盖</Tag>}
      {mapped.length > 0 && <Button onClick={() => setPanel("coverage")}>知识覆盖 · {mapped.length}</Button>}
    </Space>
    <Modal open={!!panel} title={panel === "coverage" ? "知识覆盖" : "构建记录"}
      width={760} footer={null} onCancel={() => setPanel(undefined)} destroyOnHidden
      styles={{body:{maxHeight:"68vh",overflow:"auto",overflowWrap:"anywhere"}}}>
    {panel === "build" && <>
      {(unfinished || questions > 0) && <p>请先核对相关原文和适用范围。需要修正时，可在版本的「继续改进」中提交整体意见。</p>}
      {groups.map(({title, rows}) => rows.length > 0 && <section key={title}>
        <strong>{title} · {rows.length}</strong>
        <ul>{rows.map((item,i) => <Message key={i} item={item} />)}</ul>
      </section>)}
    {steps.length > 0 && <details>
      <summary style={{cursor:"pointer"}}>自动复核记录 · {steps.at(-1)?.message}</summary>
      <ol style={{maxHeight:360,overflow:"auto"}}>
        {steps.map((f,i) => <li key={i}>{f.message}
          {f.step != null && <pre style={{whiteSpace:"pre-wrap",overflowWrap:"anywhere"}}>
            {JSON.stringify(f.step,null,2)}
          </pre>}
        </li>)}
      </ol>
    </details>}
    </> }
    {panel === "coverage" && <section aria-label="知识覆盖" style={{overflowWrap:"anywhere"}}>
      <strong>知识覆盖 · {mapped.length} 条原始记录</strong>
      <p>这里只统计已提取的知识点。请优先检查部分覆盖、冲突和映射错误。原文遗漏可在资料预览中核对。</p>
      {Object.entries(labels).map(([status,label]) => {
        const rows = mapped.filter(f => f.mapping?.status === status);
        return rows.length > 0 && <details key={status}>
          <summary style={{cursor:"pointer"}}>{label} · {rows.length}</summary>
          <div style={{maxHeight:320,overflow:"auto"}}>
            {rows.map(f => <div key={f.path}><p>{f.message}</p>
              {f.mapping?.raw != null && <details><summary>原始映射 · {f.path}</summary>
                {JSON.stringify(f.mapping.raw)}
              </details>}
            </div>)}
          </div>
        </details>;
      })}
    </section>}
    </Modal>
  </>;
}
