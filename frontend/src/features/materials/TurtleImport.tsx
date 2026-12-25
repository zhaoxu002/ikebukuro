import React, { useState } from "react";
import { Alert, Button, Input, Modal } from "antd";
import { useMutation } from "@tanstack/react-query";
import { api } from "../../shared/api/client";
import { Failure } from "../../shared/ui/RequestState";

type Report = {
  modelVersionId?: string;
  triples: number;
  baseIri: string;
  concepts: number;
  relations: number;
  dataProperties: number;
  inheritances: number;
  constraints: number;
  policies: number;
  findings: { message: string }[];
};
type Props = { path: string; revision: number; disabled: boolean };

export default function TurtleImport({ path, revision, disabled }: Props) {
  const [open, setOpen] = useState(false);
  const [content, setContent] = useState("");
  const [base, setBase] = useState("");
  const [fileError, setFileError] = useState("");
  const [reading, setReading] = useState(false);
  const load = useMutation({
    mutationFn: (previewOnly: boolean) => api<Report>(path + "/model-versions/import-turtle", "POST",
      { content, revision, previewOnly, ...(base.trim() ? { baseIri: base.trim() } : {}) }),
    onSuccess: result => {
      if (result.modelVersionId)
        location.assign("/ontologies" + path + "/versions/" + result.modelVersionId);
    },
  });
  const report = load.data;
  const busy = reading || load.isPending;
  return <>
    <Button disabled={disabled} onClick={() => setOpen(true)}>导入外部 TTL</Button>
    <Modal open={open} title="导入 Turtle 本体" destroyOnHidden
      okText={report ? "创建候选版本" : "预览导入"} cancelText="取消"
      okButtonProps={{ disabled: disabled || busy || !content.trim() }}
      confirmLoading={load.isPending} onOk={() => load.mutate(!report)}
      onCancel={() => {
        if (busy) return;
        setOpen(false); setContent(""); setBase(""); setFileError(""); load.reset();
      }}>
      <p>仅在后端解析，不调用模型或访问外部链接。原始 RDF 随版本保留，导入不会覆盖已采用版本。</p>
      <input type="file" aria-label="选择 TTL 文件" accept=".ttl,text/turtle" disabled={busy}
        onChange={async e => {
          const file = e.target.files?.[0];
          if (!file) return;
          e.target.value = "";
          load.reset(); setFileError(""); setReading(true); setContent("");
          try {
            if (file.size > 5 * 1024 * 1024) { setFileError("文件不能超过 5 MiB"); return; }
            setContent(new TextDecoder("utf-8", { fatal: true }).decode(await file.arrayBuffer()));
          } catch { setFileError("读取失败，请选择 UTF-8 编码的文件。"); }
          finally { setReading(false); }
        }} />
      <p>也可粘贴 Turtle 原文（UTF-8，最多 5 MiB）</p>
      <Input.TextArea rows={7} aria-label="Turtle 原文" value={content} disabled={busy}
        onChange={e => { load.reset(); setFileError(""); setContent(e.target.value); }} />
      <p>基础 IRI（可选，用于解析相对地址）</p>
      <Input aria-label="基础 IRI" placeholder="默认使用当前本体地址" value={base} disabled={busy}
        onChange={e => { load.reset(); setBase(e.target.value); }} />
      {fileError && <Alert type="error" title={fileError} />}
      <Failure error={load.error} />
      {report && <Alert type={report.concepts ? "info" : "warning"}
        title={report.triples + " 条三元组"}
        description={<>
          <div>可编辑范围包括 {report.concepts} 个概念、{report.dataProperties} 个属性、{report.relations} 个关系、{report.inheritances} 条继承、{report.constraints + report.policies} 条约束与规则。</div>
          {!report.concepts && <div>未识别到命名类，可保留 RDF 并在后续增量中新增概念。</div>}
          {report.findings.slice(1).map((f,i) => <div key={i}>{f.message}</div>)}
          <div>其余内容仅保留在 TTL 中。创建后可在「澄清与生成」选择此版本作为增量起点。</div>
        </>} />}
    </Modal>
  </>;
}
