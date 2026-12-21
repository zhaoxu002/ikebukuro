import React, { lazy, Suspense } from "react";
import { createRoot } from "react-dom/client";
import { QueryClient, QueryClientProvider } from "@tanstack/react-query";
import { ConfigProvider, Spin } from "antd";
import zhCN from "antd/locale/zh_CN";
import Studio from "./Studio";
import "./studio.css";

const Demo = lazy(async () => {
  await import("./style.css");
  return import("./App");
});
const client = new QueryClient({
  defaultOptions: {
    queries: {
      retry: false,
      refetchOnWindowFocus: false,
      refetchOnReconnect: false,
    },
  },
});
if (location.pathname === "/") history.replaceState(null, "", "/ontologies");
createRoot(document.getElementById("root")!).render(
  <QueryClientProvider client={client}>
    <ConfigProvider
      locale={zhCN}
      theme={{ token: { colorPrimary: "#087b73", borderRadius: 7 } }}
    >
      <Suspense fallback={<Spin />}>
        {location.pathname === "/demo" ? <Demo /> : <Studio />}
      </Suspense>
    </ConfigProvider>
  </QueryClientProvider>,
);
