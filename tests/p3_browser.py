"""Run with the local tests/p3.py --serve provider and isolated database only."""
import os
from playwright.sync_api import sync_playwright

if not __debug__ or os.getenv("P3_TEST_DB") != "1":
    raise SystemExit("Set P3_TEST_DB=1 only for an isolated test DB and mock API.")

with sync_playwright() as p:
    browser = p.chromium.launch(executable_path=os.getenv("CHROMIUM_PATH"))
    page = browser.new_page(viewport={"width": 1440, "height": 950})
    page.set_default_timeout(15000)
    errors = []
    page.on("pageerror", lambda error: errors.append(str(error)))
    page.goto(os.getenv("P3_UI_URL", "http://localhost:5173/ontologies"))

    def click(text):
        page.locator("button").filter(has_text=text).last.click()

    click("新建本体")
    page.get_by_placeholder("例如，采购管理").fill("采购 P3")
    page.get_by_placeholder("希望梳理哪些业务概念和关系？").fill("采购订单与供应商")
    click("创建并打开")
    click("下一步：澄清与生成")
    click("生成初稿")
    click("确认提交")
    page.wait_for_url("**/versions/*")
    original = page.url
    click("确认采用 #")
    page.get_by_text("已采用", exact=True).first.wait_for()
    click("元素表")
    page.locator(".versions tbody").get_by_text("采购订单", exact=True).first.click()
    click("提意见")
    note = "将采购订单改为采购单"
    page.get_by_placeholder("描述希望改进的内容").fill(note)
    click("保存意见")
    page.get_by_text(note, exact=True).first.wait_for()
    page.reload()
    page.get_by_role("radio", name="继续改进").check()
    page.locator("#feedback").get_by_text(note, exact=True).first.wait_for()
    click("提交意见并修订")
    click("确认提交")
    page.wait_for_url(lambda url: "/versions/" in url and url != original)
    page.get_by_role("radio", name="版本比较").check()
    change = page.locator(".comparison-item").filter(has_text=note).first
    change.wait_for()
    assert "采购订单" in change.inner_text() and "采购单" in change.inner_text()
    click("确认采用 #")
    page.get_by_text("已采用", exact=True).first.wait_for()
    page.goto(original)
    click("确认采用 #")
    page.get_by_text("已采用", exact=True).first.wait_for()
    page.reload()
    page.get_by_text("已采用", exact=True).first.wait_for()
    assert not errors, errors
    print("PASS feedback reload, revision, comparison, adoption and rollback in Chromium")
    browser.close()
