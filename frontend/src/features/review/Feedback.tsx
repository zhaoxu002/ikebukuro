import styles from "../../shared/styles/Studio.module.css";
import React, { useEffect, useState } from "react";
import { Alert, Button, Checkbox, Input, Modal, Spin, Tag } from "antd";
import { useMutation, useQueryClient } from "@tanstack/react-query";
import { api, useRead } from "../../shared/api/client";
import { Failure, useGuard } from "../../shared/ui/RequestState";
import type { Runner } from "../runs/useRunner";

type Entry = {
  feedbackId: string;
  target: string;
  text: string;
  revision: number;
  status: "DRAFT" | "LOCKED" | "SUBMITTED" | "WITHDRAWN";
  runId?: string;
};
type Edit = { target: string; before?: Entry; text: string };

export function useFeedback(base: string, runner?: Runner) {
  const path = base + "/feedback";
  const client = useQueryClient();
  const list = useRead<Entry[]>(path, !!runner);
  const [edit, setEdit] = useState<Edit>();
  useGuard(!!edit && edit.text !== (edit.before?.text ?? ""));
  const changed = async () => {
    runner?.reset();
    await client.invalidateQueries({ queryKey: [path] });
  };
  const save = useMutation({
    mutationFn: ({ target, text, before }: Edit) =>
      before
        ? api<Entry>(path + "/" + before.feedbackId, "PATCH", {
            revision: before.revision,
            text,
          })
        : api<Entry>(path, "POST", { target, text }),
    onSuccess: async () => {
      setEdit(undefined);
      await changed();
    },
  });
  const withdraw = useMutation({
    mutationFn: (f: Entry) =>
      api(path + "/" + f.feedbackId + "?revision=" + f.revision, "DELETE"),
    onSuccess: changed,
  });
  const entries = (list.data || []).filter((f) => f.status !== "WITHDRAWN");
  return {
    entries,
    targets: new Set(entries.map((f) => f.target)),
    edit,
    setEdit,
    open(target: string, before?: Entry, suggestion = "") {
      runner?.reset();
      save.reset();
      setEdit({ target, before, text: before?.text ?? suggestion });
    },
    list,
    save,
    withdraw,
    busy: save.isPending || withdraw.isPending || list.isFetching,
  };
}

type Props = {
  active: boolean;
  feedback: ReturnType<typeof useFeedback>;
  labels: Map<string, string>;
  disabled: boolean;
  runner: Runner;
  id: string;
  revision: number;
  needsReview: boolean;
  locate: (target: string) => void;
};

export function FeedbackPanel({
  active,
  feedback,
  labels,
  disabled,
  runner,
  id,
  revision,
  needsReview,
  locate,
}: Props) {
  const { entries, edit, setEdit, list, save, withdraw, open, busy } = feedback;
  const { run } = runner;
  const failed =
    run?.task === "REVISE" &&
    run.status === "FAILED" &&
    run.baseVersionId === id
      ? run
      : undefined;
  const [picks, setPicks] = useState<Record<string, boolean>>({});
  const drafts = entries.filter((f) => f.status === "DRAFT");
  const picked = (f: Entry) =>
    picks[f.feedbackId] ??
    (failed ? (failed.feedbackIds?.includes(f.feedbackId) ?? false) : true);
  const selected = drafts.filter(picked);
  const locked = disabled || busy;
  const title = (target: string) =>
    target === "MODEL" ? "整体模型" : labels.get(target) || target;
  useEffect(() => {
    if (active && location.hash === "#feedback")
      document.getElementById("feedback")?.scrollIntoView?.();
  }, [active]);
  async function revise(retry: boolean) {
    let chosen = selected;
    if (retry && failed) {
      // Failure unlocks and increments each revision. Read current values before creating a new run.
      const fresh = await list.refetch();
      if (fresh.error || !fresh.data) return;
      chosen = fresh.data.filter(
        (f) =>
          f.status === "DRAFT" && failed.feedbackIds?.includes(f.feedbackId),
      );
      if (chosen.length !== failed.feedbackIds?.length) return;
      setPicks(
        Object.fromEntries(
          fresh.data.map((f) => [f.feedbackId, chosen.includes(f)]),
        ),
      );
    }
    runner.revise(
      {
        task: "REVISE",
        revision,
        baseVersionId: id,
        feedback: chosen.map(({ feedbackId, revision }) => ({
          feedbackId,
          revision,
        })),
      },
      retry,
    );
  }
  const retryable = failed?.feedbackIds?.every((fid) =>
    drafts.some((f) => f.feedbackId === fid),
  );
  return (
    <div id="feedback" hidden={!active} className={styles.feedbackPanel}>
      <div className={styles.strip}>
        <h3>继续改进 · 起点 #{id}</h3>
        <Button disabled={locked} onClick={() => open("MODEL")}>
          提整体意见
        </Button>
      </div>
      <Failure error={list.error || withdraw.error} />
      {list.isLoading && <Spin />}
      {!list.isLoading && !entries.length && (
        <p>
          可以针对某个元素提意见，或在整体意见中补充遗漏。已保存的草稿保留在本版本。
        </p>
      )}
      {entries.map((f) => (
        <div key={f.feedbackId} className={styles.feedbackRow}>
          {f.status === "DRAFT" ? (
            <Checkbox
              checked={picked(f)}
              disabled={locked}
              onChange={(e) => {
                runner.reset();
                setPicks({ ...picks, [f.feedbackId]: e.target.checked });
              }}
            >
              选择 #{f.feedbackId}
            </Checkbox>
          ) : (
            <Tag>
              {f.status === "LOCKED" ? "修订中" : "已提交"} · 任务 #{f.runId}
            </Tag>
          )}
          <div>
            {f.target === "MODEL" ? (
              <b>整体模型</b>
            ) : (
              <Button
                type="link"
                size="small"
                onClick={() => locate(f.target)}
              >
                {title(f.target)}
              </Button>
            )}
            <div className={styles.feedbackNote}>{f.text}</div>
          </div>
          {f.status === "DRAFT" && (
            <div className={styles.actions}>
              <Button
                type="link"
                disabled={locked}
                onClick={() => open(f.target, f)}
              >
                编辑
              </Button>
              <Button
                type="text"
                disabled={locked}
                onClick={() => withdraw.mutate(f)}
              >
                撤回
              </Button>
            </div>
          )}
        </div>
      ))}
      <div className={styles.reviewBar}>
        <small>
          已选 {selected.length} / {drafts.length}{" "}
          条草稿。未选意见将留在此版本。
        </small>
        <Button
          type="primary"
          disabled={
            locked || !!list.error || (!selected.length && !needsReview)
          }
          onClick={() => revise(false)}
        >
          提交意见并修订
        </Button>
        {failed && retryable && (
          <Button disabled={locked} onClick={() => revise(true)}>
            重试修订
          </Button>
        )}
      </div>
      {failed && (
        <Alert
          type="warning"
          title={
            retryable
              ? "上次修订失败。重试将使用上次所选意见的最新内容，也可以重新勾选后提交。"
              : "上次提交的意见已变更或撤回，请重新选择草稿。"
          }
        />
      )}
      {needsReview && !selected.length && (
        <small>建模输入已改变，可不选意见，直接使用当前输入修订。</small>
      )}
      {edit && (
        <Modal
          open
          title={
            (edit.before ? "编辑意见" : "提意见") + " · " + title(edit.target)
          }
          cancelText="取消"
          okText="保存意见"
          confirmLoading={save.isPending}
          okButtonProps={{ disabled: !edit.text.trim() || locked }}
          onCancel={() => {
            if (!save.isPending) setEdit(undefined);
          }}
          onOk={() => save.mutate(edit)}
        >
          <p>
            版本 #{id} · {edit.target}
          </p>
          <Input.TextArea
            autoFocus
            rows={4}
            placeholder="描述希望改进的内容"
            value={edit.text}
            disabled={save.isPending}
            onChange={(e) => setEdit({ ...edit, text: e.target.value })}
          />
          <Failure error={save.error} />
        </Modal>
      )}
    </div>
  );
}
