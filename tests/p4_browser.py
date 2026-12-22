"""P4 rehearsal on an isolated DB and the local test provider only."""
import json
import os
import threading

from playwright.sync_api import sync_playwright
from rdflib import Graph, RDF, RDFS, OWL, Literal

import p1
from p2 import Mock, api

if not __debug__ or os.getenv("P4_TEST_DB") != "1":
    raise SystemExit("Requires an isolated database and the P2 local test provider settings.")

# Project-owned inputs. No rows, credentials, or production identifiers.
samples = p1.ROOT / "tests/samples"
ddl = (samples / "sources.sql").read_text(encoding="utf8")
guide = (samples / "guide.md").read_text(encoding="utf8")


class Provider(Mock):
    def reply(self, request):
        status, body = super().reply(request)
        data = json.loads(request["messages"][1]["content"])
        tables = {f["table"]: f["items"] for f in data["fragments"] if "table" in f}
        doc = next(f for f in data["fragments"] if f.get("kind") == "SECTION")
        assert "不可原地覆盖" in doc["text"]
        source, version = tables["knowledge_source"], tables["knowledge_source_version"]
        column = next(c for c in version if c.get("column") == "source_id")
        revised = "baseModel" in data
        model = dict(concepts=[
            dict(key="Source", label="资料", evidenceIds=[source[0]["id"], doc["id"]]),
            dict(key="Version", label="资料版本" if revised else "版本",
                 evidenceIds=[version[0]["id"], doc["id"]])],
            relations=[dict(key="belongsTo", label="所属资料", source="Version", target="Source",
                            evidenceIds=[column["id"]])], dataProperties=[], inheritances=[])
        body["choices"][0]["message"]["content"] = json.dumps(model)
        if revised:
            body["usage"] = {"prompt_tokens": 190, "completion_tokens": 34, "total_tokens": 224}
        return status, body


with Provider() as server, sync_playwright() as p:
    server.mode = "block"
    threading.Thread(target=server.serve_forever, daemon=True).start()
    browser = p.chromium.launch(executable_path=os.getenv("CHROMIUM_PATH"))
    page = browser.new_page(viewport={"width": 1440, "height": 950})
    page.set_default_timeout(20000)
    errors = []
    page.on("pageerror", lambda error: errors.append(str(error)))
    page.goto("http://localhost:5173/ontologies")

    def click(text):
        page.locator("button").filter(has_text=text).last.click()

    click("新建本体")
    page.get_by_placeholder("例如，采购管理").fill("P4 · 资料管理")
    page.get_by_placeholder("希望梳理哪些业务概念和关系？").fill("梳理资料和资料版本的归属关系")
    click("创建并打开")
    for revision, (name, text) in enumerate([("sources.sql", ddl), ("guide.md", guide)], 2):
        click("导入资料")
        page.locator("[type=file]").set_input_files(
            dict(name=name, mimeType="text/plain", buffer=text.encode()))
        click("导入并解析")
        click("选入此版本")
        click("保存工作区")
        page.get_by_text(f"已保存 · R{revision}").wait_for()
    page.reload()
    page.get_by_text("已选 2 份资料").wait_for()
    oid = page.url.split("?")[0].rstrip("/").split("/")[-1]
    base = p1.O + "/" + oid
    click("下一步：澄清与生成")
    click("生成初稿")
    click("确认提交")
    try:
        assert server.entered.wait(10)
        page.reload()
        page.get_by_text("工作区暂时只读", exact=False).first.wait_for()
        running = api(base + "/runs/" + api(base)["activeRunId"])
        assert "durationMs" not in running and "usage" not in running
    finally:
        server.mode = "normal"
        server.release.set()
    page.wait_for_url("**/versions/*")
    first = page.url.split("/")[-1]
    print("PASS project SQL + Markdown, reload during generation")
    for layout in ("grid", "cose", "circle"):
        page.get_by_label("节点布局").select_option(layout)
        page.locator(".versions .graph canvas").first.wait_for()
    click("元素表")
    page.locator(".versions tbody").get_by_text("版本", exact=True).click()
    page.locator(".versions summary").filter(has_text="S2.").first.click()
    page.locator(".versions pre").filter(has_text="不可原地覆盖").first.wait_for()
    click("提意见")
    note = "版本含义不明确，请改为资料版本"
    page.get_by_placeholder("描述希望改进的内容").fill(note)
    click("保存意见")
    page.get_by_role("radio", name="继续改进").check()
    page.locator("#feedback").get_by_text(note, exact=True).first.wait_for()
    click("提交意见并修订")
    click("确认提交")
    page.wait_for_url(lambda u: "/versions/" in u and not u.endswith("/" + first))
    second = page.url.split("/")[-1]
    page.reload()
    page.get_by_role("radio", name="版本比较").check()
    page.locator(".comparison-item").filter(has_text=note).first.wait_for()
    for vid, label, tokens in [(first, "版本", 124), (second, "资料版本", 224)]:
        page.get_by_label("版本历史").select_option(vid)
        page.wait_for_url("**/versions/" + vid)
        page.get_by_text("模型版本 #" + vid, exact=True).wait_for()
        page.locator(".versions .run-metrics").filter(has_text=f"合计 {tokens}").wait_for()
        candidate = api(base + "/model-versions/" + vid)
        run = api(base + "/runs/" + candidate["runId"])
        assert run["modelName"] == "test-model" and run["durationMs"] >= 0
        assert run["usage"]["totalTokens"] == tokens and "snapshot" not in run
        with page.expect_download() as download:
            click("下载 TTL")
        assert download.value.suggested_filename == "ontology-" + vid + ".ttl"
        ttl = download.value.path().read_text(encoding="utf8")
        assert ttl == candidate["turtle"] and "CREATE TABLE" not in ttl
        graph = Graph().parse(data=ttl, format="turtle")
        assert len(graph) == 8
        rel = graph.value(predicate=RDF.type, object=OWL.ObjectProperty)
        assert (graph.value(rel, RDFS.domain), RDFS.label, Literal(label, lang="zh")) in graph
        assert (graph.value(rel, RDFS.range), RDFS.label, Literal("资料", lang="zh")) in graph
        with page.expect_download() as report:
            click("下载复核记录")
        assert report.value.suggested_filename == "review-" + vid + ".json"
        review = json.loads(report.value.path().read_text(encoding="utf8"))
        assert review["ontologyId"] == oid and review["modelVersionId"] == vid
        for field in ["runId", "modelName", "durationMs", "usage", "createdAt"]:
            assert review[field] == run[field]
        assert not ({"snapshot", "payload", "turtle", "model"} & review.keys())
        if vid == first:
            assert review["feedback"][0]["text"] == note and "comparison" not in review
        else:
            assert review["comparison"]["feedback"][0]["text"] == note
            assert review["comparison"]["changes"][0]["fields"] == ["label"]
        print("PASS candidate TTL and review", vid, run["modelName"], run["usage"], run["durationMs"], "ms")
    assert "adoptedVersionId" not in api(base) and len(server.requests) == 2
    assert not errors, errors
    browser.close()
    server.shutdown()
