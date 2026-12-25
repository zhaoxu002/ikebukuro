export type Decision = {
  questionId: string;
  state: "ANSWERED" | "SKIPPED" | "UNSURE";
  text?: string;
};
export type Workspace = {
  sourceVersionIds: string[];
  allowPartial: boolean;
  decisions: Decision[];
  clarificationRunId?: string;
};
export type Ontology = {
  ontologyId: string;
  name: string;
  goal: string;
  workspace: Workspace;
  revision: number;
  sourceCount: number;
  conceptCount: number;
  relationCount: number;
  updatedAt: string;
  activeRunId?: string;
  lastRunId?: string;
  adoptedVersionId?: string;
  latestVersionId?: string;
};
export type Summary = {
  versionNo: number;
  versionId: string;
  parseStatus: "SUCCESS" | "PARTIAL" | "FAILED";
  fragmentCount: number;
  issueCount: number;
  createdAt: string;
  parserVersion: string;
};
export type Source = {
  sourceId: string;
  name: string;
  type: "SQL" | "MARKDOWN";
  current: Summary;
  parseJob?: {
    jobId: string;
    inputVersionId: string;
    outputVersionId?: string;
    status: "QUEUED" | "RUNNING" | "SUCCEEDED" | "FAILED";
    message?: string;
  };
};
export type Span = {
  start: number;
  end: number;
  startLine: number;
  endLine: number;
};
export type KnowledgePoint = { statement: string; quote: string } & (
  | { type?: undefined; origin?: "TABLE" }
  | { type: "ENTITY"; subject: string }
  | { type: "RELATION"; subject: string; predicate: string; object: string; condition?: string }
  | { type: "RULE"; subject: string; effect: string; condition?: string }
  | { type: "CONDITION"; subject: string; condition: string; effect: string }
  | { type: "EXCEPTION"; subject: string; exception: string; effect: string; condition?: string }
);
export type Fragment = {
  localId: string;
  kind: string;
  span: Span;
  table?: string;
  column?: string;
  sqlType?: string;
  nullable?: boolean;
  comment?: string;
  titlePath?: string[];
  knowledge?: KnowledgePoint[];
  constraintType?: string;
  columns?: string[];
  refTable?: string;
  refColumns?: string[];
  expression?: string;
};
export type Version = Summary & {
  rawContent: string;
  parsedContent: {
    issues: { code: string; message: string; span?: Span }[];
    fragments: Fragment[];
  };
};
