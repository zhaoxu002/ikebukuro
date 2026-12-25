import type { Source, Summary, Workspace } from "../../domain/contracts";

export function parsing(source: Source) {
  return source.parseJob?.status === "QUEUED" || source.parseJob?.status === "RUNNING";
}

export function choose(
  workspace: Workspace,
  history: Summary[],
  id?: string,
): Workspace {
  const ids = workspace.sourceVersionIds.slice();
  const old = ids.findIndex((x) => history.some((v) => v.versionId === x));
  ids.splice(old < 0 ? ids.length : old, old < 0 ? 0 : 1, ...(id ? [id] : []));
  return {
    sourceVersionIds: ids,
    allowPartial: workspace.allowPartial,
    decisions: [],
  };
}

export function decode(bytes: ArrayBuffer) {
  if (bytes.byteLength > 5 * 1024 * 1024 + 3) throw Error("文件超过 5 MiB");
  try {
    return new TextDecoder("utf-8", { fatal: true, ignoreBOM: true }).decode(
      bytes,
    );
  } catch {
    throw Error("无法解码，请选择 UTF-8 文件");
  }
}
