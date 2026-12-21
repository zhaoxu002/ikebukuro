import React, { useEffect } from "react";
import { Alert, Button } from "antd";
export function useGuard(dirty: boolean) {
  useEffect(() => {
    if (!dirty) return;
    const guard = (e: BeforeUnloadEvent) => {
      e.preventDefault();
      e.returnValue = true;
    };
    window.addEventListener("beforeunload", guard);
    return () => window.removeEventListener("beforeunload", guard);
  }, [dirty]);
}
export function Failure({ error }: { error: Error | null }) {
  if (!error) return null;
  return (
    <Alert
      type="error"
      showIcon
      message={error.message}
      action={
        <Button size="small" onClick={() => location.reload()}>
          刷新页面
        </Button>
      }
    />
  );
}
