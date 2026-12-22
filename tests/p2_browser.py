"""Run with the local tests/p2.py --serve provider and isolated database only."""
import os
from playwright.sync_api import sync_playwright
from rdflib import Graph, RDF, OWL

if not __debug__ or os.getenv("P2_TEST_DB") != "1":
    raise SystemExit("Set P2_TEST_DB=1 only for an isolated test DB and mock API.")

with sync_playwright() as p:
    browser = p.chromium.launch(executable_path=os.getenv("CHROMIUM_PATH"))
    page = browser.new_page(viewport={"width": 1440, "height": 950})
    page.set_default_timeout(15000)
    errors = []
    page.on("pageerror", lambda error: errors.append(str(error)))
    page.goto(os.getenv("P2_UI_URL", "http://localhost:5173/ontologies"))

    def click(text):
        page.locator("button").filter(has_text=text).last.click()

    click("新建本体")
    page.get_by_placeholder("例如，采购管理").fill("采购 P2")
    page.get_by_placeholder("希望梳理哪些业务概念和关系？").fill("采购订单与供应商")
    click("创建并打开")
    click("下一步：澄清与生成")
    click("分析疑问")
    click("确认提交")
    click("查看依据 · G1")
    page.locator(".quote").get_by_text("采购订单与供应商").wait_for()
    page.get_by_placeholder("或输入回答").fill("作为子类")
    click("保存回答")
    page.get_by_text("已保存 · R2").wait_for()
    page.reload()
    assert page.get_by_placeholder("或输入回答").input_value() == "作为子类"
    click("生成初稿")
    click("确认提交")
    page.wait_for_url("**/versions/*")
    version = page.url.split("/")[-1]
    click("确认采用 #")
    page.get_by_text("已采用", exact=True).first.wait_for()
    with page.expect_download() as download:
        click("下载 TTL")
    assert download.value.suggested_filename == "ontology-" + version + ".ttl"
    graph = Graph().parse(download.value.path(), format="turtle")
    assert len(list(graph.subjects(RDF.type, OWL.Class))) == 3
    page.reload()
    page.get_by_text("已采用", exact=True).first.wait_for()
    page.locator(".versions summary").filter(has_text="G1").first.click()
    page.locator(".versions pre").filter(has_text="采购订单与供应商").first.wait_for()
    click("层级树")
    click("元素表")
    page.locator(".versions tbody").get_by_text("采购订单", exact=True).first.wait_for()
    assert not errors, errors
    print("PASS clarify, save and reload answers, generate, adopt directly, TTL, evidence and version deep link")
    browser.close()
