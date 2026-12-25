export type Item = {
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
