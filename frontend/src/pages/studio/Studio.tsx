import clsx from "clsx";
import styles from "../../shared/styles/Studio.module.css";
import React, { useState, useEffect } from "react";
import {
  Alert,
  Tabs,
  Button,
  Checkbox,
  Empty,
  Input,
  Modal,
  Popconfirm,
  Spin,
  Tag,
} from "antd";
import {
  ApartmentOutlined,
  PlusOutlined,
  InboxOutlined,
} from "@ant-design/icons";
import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { api, useRead } from "../../shared/api/client";
import type { Ontology, Source, Workspace } from "../../domain/contracts";
import { parsing } from "../../features/materials/selection";
import TurtleImport from "../../features/materials/TurtleImport";
import Materials from "../../features/materials/Materials";

import { Answers, RunControls } from "../../features/runs/Runs";
import { useRunner } from "../../features/runs/useRunner";

import { Failure, useGuard } from "../../shared/ui/RequestState";

const Versions = React.lazy(() => import("../../features/review/Versions"));
const Download = React.lazy(async () => ({
  default: (await import("../../features/review/Versions")).Download,
}));

type Fields = { name: string; goal: string };
function Inputs({
  value,
  onEdit,
  disabled,
}: {
  value: Fields;
  onEdit: (v: Partial<Fields>) => void;
  disabled: boolean;
}) {
  return (
    <>
      <label>
        本体名称
        <Input
          disabled={disabled}
          maxLength={120}
          placeholder="例如，采购管理"
          value={value.name}
          onChange={(e) => onEdit({ name: e.target.value })}
        />
      </label>
      <label>
        建模目标
        <Input.TextArea
          disabled={disabled}
          rows={4}
          placeholder="希望梳理哪些业务概念和关系？"
          value={value.goal}
          onChange={(e) => onEdit({ goal: e.target.value })}
        />
      </label>
    </>
  );
}

function Catalog() {
  const list = useRead<Ontology[]>("");
  const [draft, setDraft] = useState<Fields>();
  const create = useMutation({
    mutationFn: (fields: Fields) => api<Ontology>("", "POST", fields),
  });
  useGuard(!!(draft?.name || draft?.goal) && !create.isSuccess);
  useEffect(() => {
    if (create.data) location.assign("/ontologies/" + create.data.ontologyId);
  }, [create.data]);
  const archive = useMutation({
    mutationFn: (o: Ontology) =>
      api("/" + o.ontologyId + "?revision=" + o.revision, "DELETE"),
    onSuccess: () => list.refetch(),
  });
  return (
    <>
      <div className={styles.strip}>
        <h1>我的本体</h1>
        <Button
          type="primary"
          icon={<PlusOutlined />}
          onClick={() => {
            create.reset();
            setDraft({ name: "", goal: "" });
          }}
        >
          新建本体
        </Button>
      </div>
      <Failure error={list.error || archive.error} />
      {list.isLoading && <Spin />}
      {list.data?.length === 0 && (
        <div className={styles.sheet}>
          <Empty description="还没有本体。新建本体后即可导入资料。" />
        </div>
      )}
      <div className={styles.catalog}>
        {list.data?.map((o) => (
          <div className={clsx(styles.sheet, styles.project)} key={o.ontologyId}>
            <div className={styles.strip}>
              <small>
                #{o.ontologyId}　·　
                {new Date(o.updatedAt).toLocaleString("zh-CN")}
              </small>
              <Popconfirm
                title="归档本体？"
                description="归档后将无法访问本体、资料和历史版本。"
                onConfirm={() => archive.mutate(o)}
              >
                <Button
                  disabled={archive.isPending || !!o.activeRunId}
                  icon={<InboxOutlined />}
                  type="text"
                >
                  归档
                </Button>
              </Popconfirm>
            </div>
            <h2>
              <a href={"/ontologies/" + o.ontologyId}>{o.name}</a>
            </h2>
            <p>{o.goal}</p>
            <div className={styles.strip}>
              <Tag color={o.activeRunId ? "blue" : undefined}>
                {o.activeRunId
                  ? "任务运行中"
                  : o.adoptedVersionId
                    ? "已采用 #" + o.adoptedVersionId
                    : o.latestVersionId
                      ? "候选 #" + o.latestVersionId
                      : "暂无模型"}
              </Tag>
              {(o.adoptedVersionId || o.latestVersionId) && (
                <Download
                  path={"/" + o.ontologyId}
                  id={(o.adoptedVersionId || o.latestVersionId)!}
                />
              )}
            </div>
            <div className={styles.strip}>
              <small>
                {o.sourceCount} 份资料　{o.conceptCount} 个概念　
                {o.relationCount} 条关系
              </small>
              <a href={"/ontologies/" + o.ontologyId}>打开工作区 →</a>
            </div>
          </div>
        ))}
      </div>
      {draft && (
        <Modal
          open
          title="新建本体"
          okText="创建并打开"
          confirmLoading={create.isPending}
          okButtonProps={{ disabled: !draft.name.trim() || !draft.goal.trim() }}
          onCancel={() => {
            if (!create.isPending) setDraft(undefined);
          }}
          onOk={() => create.mutate(draft)}
        >
          <div className={styles.studioForm}>
            <Inputs
              value={draft}
              onEdit={(v) => setDraft({ ...draft, ...v })}
              disabled={create.isPending}
            />
            <Failure error={create.error} />
          </div>
        </Modal>
      )}
    </>
  );
}

function Editor({ path }: { path: string }) {
  const client = useQueryClient();
  const record = useRead<Ontology>(path);
  const sources = useQuery({
    queryKey: [path + "/sources"],
    queryFn: () => api<Source[]>(path + "/sources"),
    refetchInterval: query => query.state.data?.some(parsing) ? 2000 : false,
  });
  const [draft, setDraft] = useState<Ontology>();
  const save = useMutation({
    mutationFn: ({ name, goal, revision, workspace }: Ontology) =>
      api<Ontology>(path, "PUT", { name, goal, revision, workspace }),
    onSuccess: (o) => {
      client.setQueryData([path], o);
      setDraft(undefined);
    },
  });
  useGuard(!!draft);
  const o = draft || record.data;
  const [step, setStep] = useState<string>();
  const runner = useRunner(path, record.data);
  if (!o || !sources.data)
    return record.error || sources.error ? (
      <Failure error={record.error || sources.error} />
    ) : (
      <Spin />
    );
  const change = (v: Partial<Fields> & { workspace?: Workspace }) => {
    save.reset();
    runner.reset();
    setDraft({
      ...o,
      ...v,
      ...(v.goal !== undefined
        ? {
            workspace: {
              sourceVersionIds: o.workspace.sourceVersionIds,
              allowPartial: o.workspace.allowPartial,
              decisions: [],
            },
          }
        : {}),
    });
  };
  const disabled = save.isPending || !!o.activeRunId || runner.busy;
  const basisChanged =
    !!draft &&
    (draft.goal !== record.data?.goal ||
      draft.workspace.allowPartial !== record.data?.workspace.allowPartial ||
      JSON.stringify(draft.workspace.sourceVersionIds) !==
        JSON.stringify(record.data?.workspace.sourceVersionIds));
  const versionLink = location.pathname.includes("/versions/");
  const hasModel = versionLink || !!o.latestVersionId;
  const needsBuild =
    o.activeRunId ||
    (!hasModel && o.lastRunId) ||
    (runner.run?.result &&
      runner.run.clarificationMatches !== false &&
      runner.run.runId !== record.data?.workspace.clarificationRunId) ||
    (runner.run?.status === "FAILED" && runner.run.task !== "REVISE");
  const active =
    step ??
    (versionLink
      ? "review"
      : needsBuild
        ? "build"
        : hasModel
          ? "review"
          : "setup");
  const revision =
    runner.plan?.request.task === "REVISE" ||
    runner.estimate.variables?.task === "REVISE";
  const controls = (
    <RunControls
      runner={runner}
      ontology={o}
      dirty={!!draft}
      disabled={disabled || sources.data.some(parsing)}
      review={active === "review"}
    />
  );
  const questions = (
    <Answers
      path={path}
      ontology={o}
      recent={runner.run}
      disabled={disabled}
      basisChanged={basisChanged}
      edit={(workspace) => change({ workspace })}
      save={(workspace) => {
        runner.reset();
        setDraft({ ...o, workspace });
        save.mutate({ ...o, workspace });
      }}
    />
  );
  const setup = (
    <>
      <div className={clsx(styles.strip, styles.stepGuide)}>
        <span>
          {draft
            ? "请先保存工作区，再生成初稿。"
            : o.workspace.sourceVersionIds.length
              ? "已选资料将与建模目标一起用于生成初稿。"
              : "可以只用建模目标生成初稿，也可以先导入并选用资料。"}
        </span>
        <Button
          type="primary"
          disabled={!!draft || disabled}
          onClick={() => setStep("build")}
        >
          下一步：澄清与生成
        </Button>
      </div>
      <div className={styles.editor}>
        <div className={clsx(styles.sheet, styles.studioForm)}>
          <div className={styles.strip}>
            <h2>建模设置</h2>
            <TurtleImport key={o.revision} path={path} revision={o.revision} disabled={!!draft || disabled} />
          </div>
          <Inputs value={o} onEdit={change} disabled={disabled} />
          <Checkbox
            checked={o.workspace.allowPartial}
            disabled={disabled}
            onChange={(e) =>
              change({
                workspace: {
                  sourceVersionIds: o.workspace.sourceVersionIds,
                  allowPartial: e.target.checked,
                  decisions: [],
                },
              })
            }
          >
            允许使用部分解析的资料
          </Checkbox>
          <p>
            <small>
              已选 {o.workspace.sourceVersionIds.length}{" "}
              份资料。全选会保留已选版本，并补选其他资料的可用最新版本。选好后请保存工作区。
            </small>
          </p>
        </div>
        <Materials
          base={path}
          sources={sources.data}
          workspace={o.workspace}
          edit={(workspace) => change({ workspace })}
          dirty={!!draft}
          disabled={disabled}
        />
      </div>
    </>
  );
  return (
    <>
      <div className={styles.strip}>
        <h1>{record.data?.name}</h1>
        <div>
          <Tag color={draft ? "gold" : "green"}>
            {draft ? "未保存" : "已保存"} · R{o.revision}
          </Tag>
          <Button
            type="primary"
            disabled={!draft || !o.name.trim() || !o.goal.trim() || disabled}
            loading={save.isPending}
            onClick={() => save.mutate(o)}
          >
            保存工作区
          </Button>
        </div>
      </div>
      <Failure error={save.error || record.error || sources.error} />
      {active !== "setup" && sources.data.some(parsing) && (
        <Alert type="info" title="资料正在后台解析，完成后可提交建模任务。请在「目标与资料」查看进度并选入新版本。" />
      )}
      {o.activeRunId && active === "setup" && (
        <Alert
          type="info"
          title="任务运行中，工作区暂时只读。可在「澄清与生成」查看进度。"
        />
      )}
      <Tabs
        className={styles.workflow}
        activeKey={active}
        onChange={setStep}
        items={[
          { key: "setup", label: "1 目标与资料", children: setup },
          {
            key: "build",
            label: "2 澄清与生成",
            children: (
              <>
                {active === "build" && controls}
                {questions}
                <div className={clsx(styles.strip, styles.stepGuide)}>
                  <Button onClick={() => setStep("setup")}>
                    上一步：目标与资料
                  </Button>
                  {hasModel ? (
                    <Button onClick={() => setStep("review")}>
                      查看已有版本
                    </Button>
                  ) : (
                    <span>初稿生成成功后将自动进入审阅。</span>
                  )}
                </div>
              </>
            ),
          },
          {
            key: "review",
            label: "3 审阅与采用",
            disabled: !hasModel,
            children: hasModel && (
              <>
                <div className={clsx(styles.strip, styles.stepGuide)}>
                  <span>
                    {draft
                      ? "请先保存工作区，再采用版本或提交修订。"
                      : "查看模型与依据，可直接采用整版，或提出意见后修订。"}
                  </span>
                  <Button onClick={() => setStep("build")}>
                    返回澄清与生成
                  </Button>
                </div>
                {active === "review" &&
                  (revision ||
                    o.activeRunId ||
                    runner.error ||
                    (runner.run?.task === "REVISE" &&
                      runner.run.status === "FAILED")) &&
                  controls}
                <Versions
                  path={path}
                  ontology={o}
                  disabled={disabled || !!draft}
                  runner={runner}
                />
              </>
            ),
          },
        ]}
      />
    </>
  );
}

export default function Studio() {
  const match = location.pathname.match(
    /^\/ontologies\/(\d+)(?:\/versions\/\d+)?\/?$/,
  );
  return (
    <div className={styles.studio}>
      <div className={styles.brand}>
        <ApartmentOutlined className={styles.brandIcon} />
        <b>本体工作台</b>
        <a href="/ontologies">我的本体</a>
        {match && <small>/　工作区 #{match[1]}</small>}
      </div>
      <div className={styles.page}>
        {match ? <Editor path={"/" + match[1]} /> : <Catalog />}
      </div>
    </div>
  );
}
