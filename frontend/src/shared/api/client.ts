import { useQuery } from "@tanstack/react-query";

export async function api<T>(
  path: string,
  method = "GET",
  body?: unknown,
  requestKey?: string,
  timeout = 60000,
): Promise<T> {
  const response = await fetch("/api/v1/ontologies" + path, {
    method,
    headers: {
      ...(body ? { "Content-Type": "application/json" } : {}),
      ...(requestKey ? { "Idempotency-Key": requestKey } : {}),
    },
    body: JSON.stringify(body),
    signal: AbortSignal.timeout(timeout),
  });
  if (!response.ok) {
    const { findings } = await response.json().catch(() => ({}));
    const detail = findings
      ?.map((f: { path: string; message: string }) =>
        [f.path, f.message].join(" "),
      )
      .join("，");
    throw Error(
      (response.status === 409 ? "操作冲突，请保留本地输入并刷新页面。" : "") +
        (detail || "请求失败 " + response.status),
    );
  }
  return response.status === 204 ? (undefined as T) : response.json();
}
export function useRead<T>(path: string, enabled = true) {
  return useQuery<T>({
    queryKey: [path],
    queryFn: () => api<T>(path),
    enabled,
  });
}
