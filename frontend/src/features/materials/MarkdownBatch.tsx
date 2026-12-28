import styles from "../../shared/styles/Studio.module.css";
import React, { useState } from "react";
import { Alert, Button, Checkbox, Modal, Progress } from "antd";
import { useMutation, useQueryClient } from "@tanstack/react-query";
import { api } from "../../shared/api/client";
import { decode, parsing } from "./selection";
import type { Source } from "../../domain/contracts";
import { Failure, useGuard } from "../../shared/ui/RequestState";

type Props = {
  base: string;
  sources: Source[];
  disabled: boolean;
  initialSelection?: string[];
  close: () => void;
};

export default function MarkdownBatch({ base, sources, disabled, close, initialSelection = [] }: Props) {
  const client = useQueryClient();
  const [selected, select] = useState<string[]>(initialSelection);
  const [errors, setErrors] = useState<string[]>([]);
  const [completed, setCompleted] = useState(0);
  const [total, setTotal] = useState(0);
  const refresh = () => client.invalidateQueries({ queryKey: [base + "/sources"] });
  const available = sources.filter(s => s.type === "MARKDOWN" && !parsing(s)
    && s.current.parseStatus !== "FAILED");
  const ids = available.map(s => s.current.versionId);
  const chosen = selected.filter(id => ids.includes(id));
  const upload = useMutation({
    mutationFn: async (files: File[]) => {
      setErrors([]);
      setCompleted(0);
      setTotal(files.length);
      const imported: string[] = [];
      for (const file of files) {
        try {
          if (!/\.(md|markdown)$/i.test(file.name)) throw Error("请选择 Markdown 文件");
          if (file.size > 5242883) throw Error("文件超过 5 MiB");
          const content = decode(await file.arrayBuffer());
          const doc = await api<Source>(base + "/sources", "POST", {
            name: file.name, type: "MARKDOWN", content, parseMode: "STATIC",
          });
          if (doc.current.parseStatus === "FAILED")
            throw Error("已保存，但没有可解析的章节，请查看原文与提示");
          imported.push(doc.current.versionId);
        } catch (error) {
          setErrors(list => [...list, file.name + " · " + (error as Error).message]);
        }
        setCompleted(n => n + 1);
      }
      await refresh();
      select([...chosen, ...imported].slice(0, 100));
    },
  });
  useGuard(upload.isPending);
  const start = useMutation({
    mutationFn: () => api<{ accepted: number }>(base + "/markdown-jobs", "POST", { versionIds: chosen }),
    onSuccess: close,
    onSettled: refresh,
  });
  const busy = upload.isPending || start.isPending;
  return (
    <Modal open title="批量导入与后台解析" width={640}
      okText={`启动智能解析（${chosen.length}）`} cancelText="关闭"
      okButtonProps={{ disabled: disabled || busy || !chosen.length }}
      confirmLoading={start.isPending}
      closable={!busy} cancelButtonProps={{ disabled: busy }}
      onCancel={() => { if (!busy) close(); }} onOk={() => start.mutate()}>
      <div className={styles.studioForm}>
        <label>
          批量导入 Markdown（每份最多 5 MiB）
          <input type="file" multiple accept=".md,.markdown" disabled={disabled || busy}
            onChange={event => {
              const files = Array.from(event.target.files || []);
              event.target.value = "";
              if (files.length) upload.mutate(files);
            }} />
        </label>
        <small>选取文件后立即静态导入。可继续添加文件或直接关闭，已保存的资料会保留。</small>
        {total > 0 && <Progress percent={Math.floor(completed * 100 / total)}
          format={() => completed + "/" + total} />}
        {errors.length > 0 && <Alert type="warning" title="以下文件需要检查"
          description={errors.map((error, i) => <div key={i}>{error}</div>)} />}
        <div className={styles.strip}>
          <b>选择要解析的最新版本（每次最多 100 份）</b>
          <Button size="small" disabled={busy || !ids.length}
            onClick={() => select(chosen.length ? [] : ids.slice(0, 100))}>
            {chosen.length ? "清空选择" : ids.length > 100 ? "选择前 100 份" : "全选"}
          </Button>
        </div>
        <div className={styles.batchList}>
          {!available.length && <small>暂无可选的 Markdown 资料</small>}
          {available.map(s => {
            const id = s.current.versionId;
            const checked = chosen.includes(id);
            return <div key={id}>
              <Checkbox disabled={busy || (!checked && chosen.length >= 100)} checked={checked}
                onChange={e => select(e.target.checked ? [...chosen, id] : chosen.filter(x => x !== id))}>
                {s.name} · #{s.sourceId} v{s.current.versionNo}
                {s.current.parserVersion.startsWith("markdown-llm-") && " · 已智能解析"}
                {s.parseJob?.status === "FAILED" && " · 可重试"}
              </Checkbox>
            </div>;
          })}
        </div>
        <Alert type="warning" showIcon title="启动后会将所选资料中过滤后的章节发送给 DeepSeek，每份最多 32 批，每批最多重试一次，按实际调用计费。请确认允许外发。"
          description="后台逐份解析，可关闭页面。成功后新增版本，工作区已选版本不变。"/>
        <Failure error={start.error || upload.error} />
      </div>
    </Modal>
  );
}
