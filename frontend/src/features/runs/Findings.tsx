import { Alert } from "antd";
import type { Finding } from "./useRunner";

const labels: Record<string,string> = {
  INVALID: "映射错误", OMITTED: "未覆盖", PARTIAL: "部分覆盖", CONFLICT: "存在冲突",
  MERGED: "已合并", LINKED: "已关联", EVIDENCE_ONLY: "仅作证据", OUT_OF_SCOPE: "范围外",
};

export function Findings({ items }: { items: Finding[] }) {
  const steps = items.filter(f => f.code === "HARNESS_STEP");
  const general = items.filter(f => !f.mapping &&
    !["HARNESS_STEP","HARNESS","ESTIMATE_APPROXIMATE","STAGED"].includes(f.code));
  const mapped = items.filter(f => f.mapping);
  return <>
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
    {general.length > 0 && <Alert
      type={general.some(f => f.severity === "ERROR") ? "error" :
        general.every(f => f.severity === "INFO") ? "info" : "warning"}
      title={general.map((f,i) => <div key={i}>{f.code === "NEEDS_CLARIFICATION" ? "请确认业务含义 · " :
        f.code === "SEMANTIC_GAP" ? "请核对原文 · " : f.path+" "}{f.message}</div>)}
    />}
    {mapped.length > 0 && <section aria-label="知识覆盖" style={{overflowWrap:"anywhere"}}>
      <strong>知识覆盖 · {mapped.length} 条原始记录</strong>
      <p>按章节依据核对目标，业务含义仍需复核。合并记录保留原编号。</p>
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
  </>;
}
