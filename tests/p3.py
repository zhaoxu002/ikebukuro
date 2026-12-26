"""Run with the same isolated DB, loopback URL, test-model and dummy key as p2.py.

P3_TEST_DB=1 python tests/p3.py   # starts its own local HTTP mock
python tests/p3.py --serve       # serve the mock only for browser checks
"""
import argparse
import json
import os
import re
import threading
import time
from urllib.error import HTTPError
from urllib.request import Request, urlopen
from uuid import uuid4

from jsonschema import Draft202012Validator, FormatChecker
import p1
from p2 import GENERATE, Mock, api, draft, wait

p1.BASE = os.getenv("P3_URL", p1.BASE).rstrip("/")
REVISE = (p1.ROOT / "prompts/revise.md").read_text(encoding="utf8").strip()
ORDER = "K/PurchaseOrder"
EDGE = "I/UrgentPurchaseOrder/PurchaseOrder"


class RevisionMock(Mock):
    def reply(self, request):
        status, response = super().reply(request)
        if status != 200:
            return status, response
        data = json.loads(request["messages"][1]["content"])
        if "baseModel" in data:
            model = data["baseModel"]
            if self.mode != "unchanged":
                for item in model["concepts"]:
                    if item["key"] == "PurchaseOrder":
                        item["label"] = "采购单"
            if self.mode == "block":
                # Remove the requested edge and change one unrelated description.
                model["inheritances"] = []
                model["dataProperties"][0]["description"] = "供应商预计送达日"
            if self.mode == "unchanged":
                model["concepts"].reverse()
                model["coverage"] = None
        elif "questions" not in json.loads(response["choices"][0]["message"]["content"]):
            refs = ["G1"]
            if self.mode == "file":
                refs = [data["fragments"][0]["id"]]
            model = draft(refs)
        else:
            return status, response
        response["choices"][0]["message"]["content"] = json.dumps(model, ensure_ascii=False)
        return status, response


def request(method, path, expected=200, body=None, code=None):
    # The P2 helper only handles GET and POST without query strings.
    raw = None if body is None else json.dumps(body).encode()
    req = Request(p1.BASE + path, raw, {"Content-Type": "application/json"}, method=method)
    try:
        response = urlopen(req, timeout=30)
    except HTTPError as e:
        response = e
    with response:
        status, raw = response.status, response.read()
    assert status == expected, (path, status, raw[:300])
    route = next(k for k in p1.API["paths"]
                 if re.fullmatch(re.sub(r"{\w+}", r"[^/]+", k), path.split("?")[0]))
    contract = p1.API["paths"][route][method.lower()]["responses"][str(status)]
    if status == 204:
        assert not raw
        return
    schema = contract["content"]["application/json"]["schema"]
    data = json.loads(raw)
    Draft202012Validator({"components": p1.API["components"], **schema},
                         format_checker=FormatChecker()).validate(data)
    if code:
        assert code in {f["code"] for f in data["findings"]}, data
    return data


def run(server):
    create = dict(name="P3-" + uuid4().hex, goal="采购订单与供应商")
    a, b = [p1.O + "/" + api(p1.O, create, 201)["ontologyId"] for _ in range(2)]
    models, runs, estimates = a + "/model-versions/", a + "/runs", a + "/context-estimates"

    def workspace(ids):
        revision = api(a)["revision"]
        data = dict(create, revision=revision, workspace=dict(p1.EMPTY, sourceVersionIds=ids))
        return p1.call("PUT", a, 200, data)

    def revise(base, *comments):
        refs = [dict(feedbackId=f["feedbackId"], revision=f["revision"]) for f in comments]
        return dict(task="REVISE", revision=api(a)["revision"], baseVersionId=base, feedback=refs)

    def diff(old, new, status=200):
        return request("GET", models + new + "/diff?fromVersionId=" + old, status)

    def finish(req, queued=None, error=None):
        if queued is None:
            queued = api(runs, req, 202, uuid4().hex)
        deadline = time.monotonic() + 30
        while True:
            result = api(runs + "/" + queued["runId"])
            assert result["task"] == "REVISE" and result["baseVersionId"] == req["baseVersionId"]
            assert result["feedbackIds"] == [x["feedbackId"] for x in req["feedback"]]
            if result["status"] in ("SUCCEEDED", "FAILED"):
                break
            assert time.monotonic() < deadline, result
            time.sleep(.1)
        assert result["status"] == ("FAILED" if error else "SUCCEEDED"), result
        assert ("modelVersionId" in result) == (not error)
        if error:
            assert error in {f["code"] for f in result["findings"]}, result
        return result

    ids = [api(a + "/sources", dict(name="订单.md", type="MARKDOWN", content=text), 201)
           ["current"]["versionId"] for text in ["采购原始依据", "另一份资料"]]
    saved = workspace(ids)
    server.mode = "file"
    gen = dict(task="GENERATE", revision=saved["revision"])
    v1 = wait(a, api(runs, gen, 202, "first"))["modelVersionId"]
    server.mode = "normal"
    other = wait(b, api(b + "/runs", dict(gen, revision=1), 202, "other"))["modelVersionId"]
    original = api(models + v1)
    url = models + v1 + "/feedback"
    api(b + "/model-versions/" + v1 + "/feedback", expected=404)
    diff(other, v1, 404)
    api(url, dict(target="K/Missing", text="不存在"), 422, code="INVALID_TARGET")
    api(url, dict(target="MODEL", text=" "), 422, code="INVALID_INPUT")
    api(url, dict(target=ORDER, text="伪造", status="SUBMITTED"), 422)
    order = api(url, dict(target=ORDER, text="重命名"), 201)
    withdrawn = api(url, dict(target=EDGE, text="撤回"), 201)
    request("DELETE", url + "/" + withdrawn["feedbackId"] + "?revision=1", 204)
    edge = api(url, dict(target=EDGE, text="移除此继承关系"), 201)
    unused = api(url, dict(target="MODEL", text="保留草稿"), 201)
    edit = url + "/" + order["feedbackId"]
    renamed = request("PATCH", edit, 200, dict(revision=1, text="改称采购单"))
    assert renamed["revision"] == 2 and renamed["target"] == ORDER
    request("PATCH", edit, 409, dict(revision=1, text="旧编辑"))
    before = api(url)
    assert before[1]["status"] == "WITHDRAWN" and before[1]["revision"] == 2
    assert before[0] == renamed and before[2:] == [edge, unused] and original == api(models + v1)
    print("PASS A10 draft edit, stale write, withdrawal, recreation and isolation")

    api(estimates, revise(v1), 422, code="NOTHING_TO_REVISE")
    for refs in [(edge, order), (edge, edge), (edge, before[1])]:
        api(runs, revise(v1, *refs), 409, uuid4().hex, "FEEDBACK_CONFLICT")
        assert api(url) == before and len(server.requests) == 2
    req = revise(v1, edge, renamed)
    assert api(estimates, req)["fits"] and api(url) == before
    server.mode = "block"
    try:
        queued = api(runs, req, 202, "merge")
        assert server.entered.wait(10)
        locked = api(url)
        for i in [0, 2]:
            assert locked[i]["status"] == "LOCKED" and locked[i]["runId"] == queued["runId"]
            assert locked[i]["revision"] == before[i]["revision"] + 1
        assert locked[-1] == unused
        api(url, dict(target="MODEL", text="忙"), 409, code="RUN_ACTIVE")
        api(runs, dict(req, feedback=req["feedback"][::-1]), 409, "merge", "IDEMPOTENCY_CONFLICT")
    finally:
        server.release.set()
    result = finish(req, queued)
    assert api(runs, req, 202, "merge") == result
    v2 = result["modelVersionId"]
    system, user = server.requests[-1]["messages"]
    assert REVISE in system["content"] and GENERATE in system["content"]
    payload = json.loads(user["content"])
    assert payload["baseModel"] == original["model"]
    assert payload["feedback"] == [dict(target=f["target"], text=f["text"]) for f in [edge, renamed]]
    submitted = api(url)
    assert submitted[-1] == unused
    for i in [0, 2]:
        assert submitted[i]["status"] == "SUBMITTED" and submitted[i]["runId"] == result["runId"]
        assert submitted[i]["revision"] == before[i]["revision"] + 2
    request("PATCH", edit, 409, dict(revision=submitted[0]["revision"], text="已提交不可编辑"))
    api(runs, revise(v2, unused), 409, "wrong-base", "FEEDBACK_CONFLICT")
    assert api(url) == submitted
    d = diff(v1, v2)
    assert {f["feedbackId"] for f in d["feedback"]} == {edge["feedbackId"], renamed["feedbackId"]}
    changes = {c["target"]: c for c in d["changes"]}
    assert list(changes) == sorted([ORDER, EDGE, "K/expectedDate"])
    assert changes[ORDER]["change"] == "MODIFIED" and changes[ORDER]["fields"] == ["label"]
    assert changes[ORDER]["feedbackIds"] == [renamed["feedbackId"]]
    assert changes[EDGE]["change"] == "REMOVED" and changes[EDGE]["feedbackIds"] == [edge["feedbackId"]]
    assert changes["K/expectedDate"]["feedbackIds"] == []
    assert api(models + v1) == original and api(models[:-1])[0]["baseVersionId"] == v1
    print("PASS A11 atomic locks, stale batch rollback, selected feedback, traceable diff and stable keys")

    server.mode = "503"
    failed = finish(revise(v1, unused), error="MODEL_UPSTREAM")
    restored = api(url)[-1]
    assert restored["status"] == "DRAFT" and restored["revision"] == unused["revision"] + 2
    assert restored["text"] == unused["text"] and "runId" not in restored
    assert len(api(models[:-1])) == 2 and api(models + v1) == original
    server.mode = "unchanged"
    retried = finish(revise(v1, restored))
    v3 = retried["modelVersionId"]
    assert retried["runId"] != failed["runId"]
    assert {"COVERAGE_IGNORED", "NO_CHANGE"} <= {f["code"] for f in retried["findings"]}
    assert diff(v1, v3)["feedback"][0]["target"] == "MODEL"
    cross = diff(v2, v3)
    assert not cross["feedback"] and cross["changes"] and all(not c["feedbackIds"] for c in cross["changes"])
    print("PASS A12 retry with refreshed revisions, NO_CHANGE and cross-baseline diff")

    workspace(ids[::-1])
    moved = finish(revise(v1))
    moved_id = moved["modelVersionId"]
    assert "NO_CHANGE" in {f["code"] for f in moved["findings"]}
    assert diff(v1, moved_id)["changes"] == []
    moved_model = json.loads(server.requests[-1]["messages"][1]["content"])["baseModel"]
    ref = moved_model["concepts"][0]["evidenceIds"][0]
    assert ref.startswith("S2.") and api(models + moved_id + "/evidence/" + ref)["quote"] == "采购原始依据"
    workspace(ids[1:])
    dropped = finish(revise(v1))
    assert "EVIDENCE_DROPPED" in {f["code"] for f in dropped["findings"]}
    changed = diff(v1, dropped["modelVersionId"])["changes"]
    assert changed and all(x["fields"] == ["evidenceIds"] for x in changed)
    assert not json.loads(server.requests[-1]["messages"][1]["content"])["baseModel"]["concepts"][0]["evidenceIds"]
    assert "adoptedVersionId" not in api(a)
    for version in [v2, v1]:
        adopted = api(models + version + "/adopt", dict(revision=api(a)["revision"]))
        assert adopted["adoptedVersionId"] == version
    assert api(models + v1) == original and len(api(models[:-1])) == 5
    for path in [a, b]:
        p1.call("DELETE", path + "?revision=" + str(api(path)["revision"]), 204)
    print("PASS short-ID remapping, removed evidence, explicit adoption and rollback")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--serve", action="store_true")
    args = parser.parse_args()
    with RevisionMock() as server:
        if args.serve:
            print("Mock listening on http://127.0.0.1:18990", flush=True)
            server.serve_forever()
        else:
            if not __debug__ or os.getenv("P3_TEST_DB") != "1":
                raise SystemExit("Use a dedicated test database and loopback mock, with P3_TEST_DB=1.")
            threading.Thread(target=server.serve_forever, daemon=True).start()
            try:
                run(server)
            finally:
                server.shutdown()
