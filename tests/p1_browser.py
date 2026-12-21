"""Optional browser smoke test against a dedicated P1 database and Vite server."""
import os
from playwright.sync_api import sync_playwright

if not __debug__ or os.getenv("P1_TEST_DB") != "1":
    raise SystemExit("Use an isolated database, set P1_TEST_DB=1 and enable assertions.")

with sync_playwright() as p:
    browser = p.chromium.launch(executable_path=os.getenv("CHROMIUM_PATH"))
    page = browser.new_page(viewport={"width": 1400, "height": 900})
    page.set_default_timeout(15000)
    page.goto(os.getenv("P1_UI_URL", "http://localhost:5173/"))

    def click(name):
        page.locator("button").filter(has_text=name).last.click()

    click("新建本体")
    page.get_by_placeholder("例如，采购管理").fill("采购测试")
    page.get_by_placeholder("希望梳理哪些业务概念和关系？").fill("供应链")
    click("创建并打开")
    click("导入资料")
    ddl = b"CREATE TABLE orders (id bigint PRIMARY KEY);"
    page.locator("[type=file]").set_input_files(
        dict(name="orders.sql", mimeType="text/plain", buffer=ddl)
    )
    click("导入并解析")
    page.locator("mark").wait_for()
    assert "version=" in page.url
    page.reload()
    assert page.locator("mark").inner_text() == ddl.decode()
    click("选入此版本")
    click("保存工作区")
    page.get_by_text("已保存 · R2").wait_for()
    page.reload()
    page.get_by_text("已保存 · R2").wait_for()
    page.get_by_text("已选 v1", exact=False).wait_for()
    click("导入资料")
    text = "# 采购📎\r\n订单\r\n## 供应商\r\n公司"
    page.locator("[type=file]").set_input_files(
        dict(name="guide.md", mimeType="text/markdown", buffer=text.encode())
    )
    click("导入并解析")
    click("采购📎 / 供应商")
    assert page.locator("mark").text_content() == "## 供应商\r\n公司"
    click("选入此版本")
    click("保存工作区")
    page.get_by_text("已保存 · R3").wait_for()
    page.reload()
    page.get_by_text("已选 2 份资料", exact=False).wait_for()
    print("PASS browser creation, SQL and Markdown upload, deep link, UTF-16 highlight, save and reload")
    browser.close()
