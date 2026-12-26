"""Use isolated PostgreSQL and the loopback backend settings from p2.py."""
import json
import os
import threading
import time
from uuid import uuid4

import p1
from p2 import CLARIFY, Mock, api, draft


class IncrementMock(Mock):
    def reply(self, request):
        status, response = super().reply(request)
        data = json.loads(request["messages"][1]["content"])
        ref = data["fragments"][0]["id"]
        if self.mode == "increment_review" and "problems" in data:
            result = {"upsert":{"relations":[{"key":"refundOrder","source":"Refund","target":"PurchaseOrder",
                "label":"关联订单","evidenceIds":[ref]}]},"remove":[],"coverage":{}}
        elif self.mode == "increment_review" and "candidate" in data:
            result = {"issues":[]}
        elif self.mode == "increment_review" and "逐条检查业务条件" in request["messages"][0]["content"]:
            result = {"checked":{f["id"]:f["text"][:20] for f in data["fragments"] if "text" in f},"changes":[]}
        elif CLARIFY in request["messages"][0]["content"]:
            questions = [{"questionId": "Q"+str(i), "question": f"业务范围{i}适用吗？",
                          "reason": "影响边界", "options": [], "evidenceIds": [ref]} for i in range(6)]
            result = {"questions": questions + [dict(questions[0], questionId="Q7")]}
        elif "baseModel" not in data:
            result = draft([ref])
        elif not data["answers"] and not data.get("deferredQuestions") and self.mode == "conflict":
            result = {"questions": [{"questionId": "Q1", "question": "退款申请是否关联原订单？",
                      "reason": "两份流程对关联方式的要求不同", "options": ["关联", "不关联"], "evidenceIds": [ref]}]}
        else:
            result = {"questions": [], "add": {"concepts": [
                {"key": "Refund", "label": "退款申请", "evidenceIds": [ref]}]},
                "update": [], "evidence": [], "coverage": {}, "notices": []}
            if self.mode == "conflict" and data["answers"]:
                result["add"]["relations"] = [{"key": "refundOrder", "label": "关联订单", "source": "Refund",
                                               "target": "PurchaseOrder", "evidenceIds": ["A1"]}]
            if self.mode != "increment_review" and data.get("deferredQuestions"):
                del result["coverage"]
            elif data["answers"]:
                result["coverage"] = []
            if self.mode == "bad":
                result["add"]["concepts"][0]["evidenceIds"] = ["B1"]
        response["choices"][0]["message"]["content"] = json.dumps(result)
        return status, response


def check(server):
    create = {"name": "P5-" + uuid4().hex, "goal": "采购履行"}
    path = p1.O + "/" + p1.call("POST", p1.O, 201, create)["ontologyId"]
    models = path + "/model-versions"
    def source(text):
        return p1.call("POST", path + "/sources", 201, {"name": "流程", "type": "MARKDOWN",
                       "content": text})["current"]["versionId"]

    def save(revision, ids, **extra):
        ws = dict(p1.EMPTY, sourceVersionIds=ids, **extra)
        p1.call("PUT", path, 200, dict(create, revision=revision, workspace=ws))

    def run(body, expected="SUCCEEDED"):
        rid = api(path+"/runs", body, 202, uuid4().hex)["runId"]
        deadline = time.monotonic()+30
        while time.monotonic() < deadline:
            r = api(path+"/runs/"+rid)
            if r["status"] in ("SUCCEEDED", "FAILED"):
                assert r["status"] == expected, r
                return r
            time.sleep(.15)
        raise AssertionError("timeout")

    old = source("采购订单与供应商")
    save(1, [old])
    asked = run({"task": "CLARIFY", "revision": 2})
    assert len(asked["result"]["questions"]) == 6
    base = run({"task": "GENERATE", "revision": 2})["modelVersionId"]
    inc = {"task": "INCREMENT", "revision": 3, "baseVersionId": base}
    new = source("客户可以提交退款申请")
    save(2, [old, new])
    server.mode = "bad"
    assert run(inc, "FAILED")["findings"][-1]["code"] == "INVALID_EVIDENCE"
    server.mode = "conflict"
    question = run(inc)
    assert len(question["result"]["questions"]) == 1 and len(api(models)) == 1
    assert api(path+"/runs/"+question["runId"]+"/evidence/S1.M1")["versionId"] == new
    save(3, [old, new], clarificationRunId=question["runId"],
         decisions=[{"questionId": "Q1", "state": "ANSWERED", "text": "关联"}])
    result = run(dict(inc, revision=4))
    assert "COVERAGE_IGNORED" in {f["code"] for f in result["findings"]}
    candidate = result["modelVersionId"]
    request = json.loads(server.requests[-1]["messages"][1]["content"])
    assert [f["text"] for f in request["fragments"]] == ["客户可以提交退款申请"]
    version = models + "/" + candidate
    preview = api(version)
    assert "Refund" in preview["turtle"] and "refundOrder" in preview["turtle"]
    assert api(version+"/evidence/B1")["versionId"] == old
    assert api(version+"/evidence/A1")["quote"].endswith("关联")
    assert "Refund" not in api(models+"/"+base)["turtle"]
    save(4, [source("客户可以提交退款申请")])
    api(path+"/context-estimates", dict(inc, revision=5, baseVersionId=candidate), 422, code="NO_INCREMENT")
    save(5, [new])
    question = run(dict(inc, revision=6))
    save(6, [new], clarificationRunId=question["runId"], decisions=[{"questionId": "Q1", "state": "SKIPPED"}])
    skipped = run(dict(inc, revision=7))
    request = json.loads(server.requests[-1]["messages"][1]["content"])
    assert request["answers"] == [] and request["deferredQuestions"] == ["退款申请是否关联原订单？"]
    skipped_version = models + "/" + skipped["modelVersionId"]
    assert api(skipped_version+"/evidence/B1")["versionId"] == old
    assert "refundOrder" not in api(skipped_version)["turtle"]
    server.mode = "increment_review"
    built = run(dict(inc, revision=7, harness=True))
    assert any("已采用修复" in f["message"] for f in built["findings"]), built["findings"]
    revised = api(models+"/"+built["modelVersionId"])
    assert "refundOrder" in revised["turtle"] and "Refund" not in api(models+"/"+base)["turtle"]
    assert api(models+"/"+built["modelVersionId"]+"/evidence/B1")["versionId"]==old
    print("PASS automatic incremental repair preserves inherited evidence and original version")
    p1.call("DELETE", path+"?revision=7", 204)
    print("PASS incremental isolation, clarification, inherited evidence, TTL and duplicate suppression")


if __name__ == "__main__":
    if not __debug__ or os.getenv("P5_TEST_DB") != "1":
        raise SystemExit("Set P5_TEST_DB=1 only for isolated PostgreSQL and local mock")
    with IncrementMock() as mock:
        threading.Thread(target=mock.serve_forever, daemon=True).start()
        try:
            check(mock)
        finally:
            mock.shutdown()
