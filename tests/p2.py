"""Run only against a fresh local test DB and a backend with these settings:

DEEPSEEK_BASE_URL=http://127.0.0.1:18990
DEEPSEEK_API_KEY=local-test-key
DEEPSEEK_MODEL=test-model

P2_TEST_DB=1 python tests/p2.py        # starts/stops its own mock
python tests/p2.py --serve            # stand-alone browser mock instead
"""
import argparse
import json
import os
import re
import threading
import time
from concurrent.futures import ThreadPoolExecutor
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from urllib.error import HTTPError
from urllib.request import Request, urlopen
from uuid import uuid4

import p1
from jsonschema import Draft202012Validator, FormatChecker
from rdflib import Graph, RDF, OWL, URIRef

p1.BASE = os.getenv("P2_URL", p1.BASE).rstrip("/")
FIXTURES = p1.ROOT / "fixtures"
QUESTION = json.loads((FIXTURES / "questions.json").read_text(encoding="utf8"))["questions"][0]
QUESTION["evidenceIds"] = ["G1"]
CLARIFY = (p1.ROOT / "prompts/clarify.md").read_text(encoding="utf8").strip()
GENERATE = (p1.ROOT / "prompts/generate.md").read_text(encoding="utf8").strip()


def draft(refs):
    model = json.loads((FIXTURES / "draft.json").read_text(encoding="utf8"))
    for group in model.values():
        for item in group:
            item["evidenceIds"] = refs
    model.update(schemaVersion=2, constraints=[], policies=[])
    return model


class Mock(ThreadingHTTPServer):
    def __init__(self):
        super().__init__(("127.0.0.1", 18990), Handler)
        self.requests = []
        self.mode = "normal"
        self.entered = threading.Event()
        self.release = threading.Event()

    def reply(self, request):
        mode = self.mode
        self.requests.append(request)
        if mode == "block":
            self.entered.set()
            if not self.release.wait(20):
                return 503, {}
        if mode in ("429", "503"):
            return int(mode), {"error": {"message": "synthetic failure"}}

        system, user = request["messages"]
        if "sections" in json.loads(user["content"]):
            payload = {"points": [{"id": "M1", "type": "RULE", "subject": "订单", "effect": "需审批", "statement": "订单需要审批",
                                   "quote": "虚构" if mode == "bad_quote" else "需审批"}]}
        elif CLARIFY in system["content"]:
            questions = [QUESTION]
            if mode == "zero":
                questions = []
            if mode == "duplicate":
                questions *= 2
            payload = {"questions": questions}
        else:
            refs = ["G1"]
            if mode == "evidence":
                refs += ["A1", self.file_ref]
            if mode == "unknown":
                refs = ["S999.Z1"]
            payload = draft(refs)
            if mode == "harness":
                data = json.loads(user["content"])
                section = data["fragments"][0]["id"]
                key = section + "#0"
                if "errors" in data:
                    assert "previous" not in data and "skeleton" not in data and len(data["rows"]) == 2
                    assert {e["value"] for e in data["errors"]} == {"S99.M1", section+"#999"}
                    payload = {"fixes":[{"path":e["path"],"value":section} for e in data["errors"]]}
                elif "problems" in data:
                    payload = {"upsert":{"policies":[dict(key="Approval", scope="PurchaseOrder",
                        when=[], modality="MUST", requirement="审批", exceptions=[], evidenceIds=[section])]},
                        "remove":[], "coverage":{key:{"status":"LINKED","targets":["K/Approval"]}}}
                elif "candidate" in data:
                    payload = {"issues":[] if data["candidate"]["policies"] else [
                        {"target":key,"problem":"缺少审批要求","source":section,"human":False}]}
                elif "skeleton" in data:
                    payload = {"constraints":[], "policies":[], "coverage":{key:"K/PurchaseOrder"}}
                elif "只生成本体骨架" in system["content"]:
                    payload = {k:v for k,v in draft([section]).items() if k not in ("schemaVersion","constraints","policies")}
                    payload["concepts"][0]["evidenceIds"] = [key]
                    payload["concepts"][1]["evidenceIds"] = ["S99.M1"]
                    payload["relations"][0]["evidenceIds"] = [section+"#999"]
                else:
                    payload = {"checked":{f["id"]:f["text"][:20] for f in data["fragments"] if "text" in f},"changes":[]}
            if mode == "staged":
                data = json.loads(user["content"])
                section = data["fragments"][0]["id"]
                if "skeleton" in data:
                    key = data["fragments"][0]["knowledgeHints"][0]["hintId"]
                    payload = {"constraints": [], "policies": [dict(key="Approval", scope="PurchaseOrder",
                        when=[], modality="MUST", requirement="审批", exceptions=[], evidenceIds=[section])],
                        "coverage": {key: {"status": "LINKED", "targets": ["K/PurchaseOrder", "K/Approval"]}}}
                else:
                    payload = {k:v for k,v in draft([section]).items() if k not in ("schemaVersion","constraints","policies")}
            if mode == "mixed_coverage":
                section = json.loads(user["content"])["fragments"][0]["id"]
                payload = draft([section])
                payload["coverage"] = {section + "#0": "K/PurchaseOrder", section + "#1": "K/Supplier"}
            if mode == "partial_rules":
                policy = dict(key="GoodPolicy", scope=payload["concepts"][0]["key"], when=[],
                              modality="MUST", requirement="审批", evidenceIds=["A1"])
                exception = dict(effect="免审", evidenceIds=[self.file_ref])
                payload["policies"] = [policy, dict(policy, key="BadPolicy", exceptions=[exception])]
        content = {"empty": "", "json": "{"}.get(mode, json.dumps(payload, ensure_ascii=False))
        reason = {"length": "length", "interrupt": "content_filter"}.get(mode, "stop")
        return 200, {"choices": [{"index": 0, "finish_reason": reason,
                                  "message": {"role": "assistant", "content": content}}],
                     "usage": {"prompt_tokens": 101, "completion_tokens": 23, "total_tokens": 124}}


class Handler(BaseHTTPRequestHandler):
    def log_message(self, *_):
        pass

    def read_body(self):
        if self.headers.get("Transfer-Encoding", "").lower() != "chunked":
            return self.rfile.read(int(self.headers["Content-Length"]))
        chunks = []
        while True:
            size = int(self.rfile.readline().split(b";")[0], 16)
            if not size:
                return b"".join(chunks)
            chunks.append(self.rfile.read(size))
            self.rfile.read(2)

    def do_POST(self):
        if self.path != "/chat/completions":
            return self.send_error(404)
        if self.headers.get("Authorization") != "Bearer local-test-key":
            return self.send_error(401)
        if self.headers.get_content_type() != "application/json":
            return self.send_error(415)
        request = json.loads(self.read_body())
        if request.get("model") != "test-model":
            return self.send_error(400)
        status, body = self.server.reply(request)
        data = json.dumps(body, ensure_ascii=False).encode()
        self.send_response(status)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(data)))
        self.end_headers()
        self.wfile.write(data)


def api(path, body=None, expected=200, key=None, code=None):
    headers = {"Content-Type": "application/json"}
    if key is not None:
        headers["Idempotency-Key"] = key
    req = Request(p1.BASE + path, json.dumps(body).encode() if body is not None else None, headers)
    try:
        response = urlopen(req, timeout=30)
    except HTTPError as e:
        response = e
    with response:
        status, raw = response.status, response.read()
    assert status in (expected if isinstance(expected, tuple) else (expected,)), (path, expected, status, raw[:350])
    route = next(k for k in p1.API["paths"] if re.fullmatch(re.sub(r"{\w+}", r"[^/]+", k), path))
    contract = p1.API["paths"][route][req.get_method().lower()]["responses"][str(status)]
    schema = contract["content"]["application/json"]["schema"]
    result = json.loads(raw)
    Draft202012Validator({"components": p1.API["components"], **schema},
                         format_checker=FormatChecker()).validate(result)
    if code:
        assert code in [f["code"] for f in result["findings"]], result
    return result


def wait(ontology, queued, error=None):
    deadline = time.monotonic() + 30
    path = ontology + "/runs/" + queued["runId"]
    while True:
        result = api(path)
        assert result["task"] == queued["task"] and result["runId"] == queued["runId"]
        state = result["status"]
        if state in ("FAILED", "SUCCEEDED"):
            break
        assert time.monotonic() < deadline, result
        time.sleep(.15)
    assert state == ("FAILED" if error else "SUCCEEDED"), result
    if error:
        assert error in {f["code"] for f in result["findings"]}, result
    assert ("result" in result) == (not error and result["task"] == "CLARIFY")
    assert ("modelVersionId" in result) == (not error and result["task"] == "GENERATE")
    return result


def check_request(request, prompt, budget):
    assert request["stream"] is False and request["response_format"] == {"type": "json_object"}
    assert request["max_tokens"] == budget["reservedOutput"]
    system, user = request["messages"]
    assert system["role"] == "system" and user["role"] == "user"
    assert prompt in system["content"] and "properties" in system["content"]
    inputs = json.loads(user["content"])
    assert inputs.keys() == {"goal", "fragments", "answers"}
    assert inputs["goal"] == {"id": "G1", "text": "采购订单与供应商"}
    assert isinstance(inputs["fragments"], list) and isinstance(inputs["answers"], list)
    for private in ("sourceVersionId", "ontologyId", "sourceId", "versionId", "rawContent"):
        assert private not in user["content"]
    return inputs


def run(server):
    create = {"name": "P2-" + uuid4().hex, "goal": "采购订单与供应商"}
    a, b = [p1.O + "/" + p1.call("POST", p1.O, 201, create)["ontologyId"] for _ in range(2)]
    models, runs, estimates = a + "/model-versions", a + "/runs", a + "/context-estimates"
    generate = {"task": "GENERATE", "revision": 1}
    clarify = {"task": "CLARIFY", "revision": 1}

    def execute(body, mode="normal", error=None):
        server.mode = mode
        count = len(server.requests)
        result = wait(a, api(runs, body, 202, uuid4().hex), error)
        assert len(server.requests) == count + 1, (mode, len(server.requests), count)
        return result

    budget = api(estimates, generate)
    assert budget["fits"] and budget["inputTokens"] > 1024
    assert "ESTIMATE_APPROXIMATE" in {f["code"] for f in budget["findings"]}
    api(runs, generate, (400, 422))
    api(runs, generate, (400, 422), "not.valid")
    api(estimates, dict(generate, goal="override"), 422)
    assert not server.requests and api(models) == []
    assert "lastRunId" not in p1.get(a)
    assert execute(clarify, "zero")["result"] == {"questions": []}
    print("PASS estimates, strict input, zero questions")

    server.mode = "block"
    reordered = {"revision": 1, "task": "GENERATE"}
    try:
        with ThreadPoolExecutor(max_workers=2) as pool:
            pair = list(pool.map(lambda data: api(runs, data, 202, "first"), [generate, reordered]))
        first = pair[0]
        assert first["runId"] == pair[1]["runId"]
        assert server.entered.wait(10), api(runs + "/" + first["runId"])
        assert p1.get(a)["activeRunId"] == first["runId"]
        api(runs, clarify, 409, "first", "IDEMPOTENCY_CONFLICT")
        api(runs, generate, 409, "busy", "RUN_ACTIVE")
        p1.call("PUT", a, 409, dict(create, revision=1, workspace=p1.EMPTY), "RUN_ACTIVE")
        p1.call("DELETE", a + "?revision=1", 409, code="RUN_ACTIVE")
    finally:
        server.release.set()
    done = wait(a, first)
    assert len(server.requests) == 2
    check_request(server.requests[-1], GENERATE, budget)
    v1 = models + "/" + done["modelVersionId"]
    assert "adoptedVersionId" not in p1.get(a)
    adopted = api(v1 + "/adopt", {"revision": 1})
    assert adopted["revision"] == 2 and adopted["adoptedVersionId"] == done["modelVersionId"]
    assert api(v1 + "/adopt", {"revision": 2}) == adopted
    api(v1 + "/adopt", {"revision": 1}, 409, code="STALE_REVISION")
    preview = api(v1)
    graph = Graph().parse(data=preview["turtle"], format="turtle")
    assert (URIRef(adopted["namespace"] + "PurchaseOrder"), RDF.type, OWL.Class) in graph
    assert "reviewStatus" not in json.dumps(preview) and "G1" not in preview["turtle"]
    assert api(runs, generate, 202, "first") == done
    api(runs, dict(generate, revision=2), 409, "first", "IDEMPOTENCY_CONFLICT")
    api(estimates, generate, 409, code="STALE_REVISION")
    assert len(server.requests) == 2
    print("PASS concurrent idempotency, active-run locks, direct adoption and TTL (A09)")

    md = "# 采购📎\r\n订单须关联供应商。\r\n## 备注\r\n按时交付。"
    src = p1.call("POST", a + "/sources", 201, {"name": "采购.md", "type": "MARKDOWN", "content": md})
    source = a + "/sources/" + src["sourceId"]
    vid = src["current"]["versionId"]
    parts, quotes = p1.inspect_version(source, src, md, "SUCCESS")
    server.file_ref, unused = ["S1." + f["localId"] for f in parts]
    ddl = "CREATE TABLE orders (id bigint, ref int); INSERT INTO orders VALUES (1,2);"
    sql = p1.call("POST", a + "/sources", 201, {"name": "订单.sql", "type": "SQL", "content": ddl})
    sql_vid = sql["current"]["versionId"]
    selected = dict(p1.EMPTY, sourceVersionIds=[vid, sql_vid], allowPartial=True)
    saved = p1.call("PUT", a, 200, dict(create, revision=2, workspace=selected))
    assert saved["revision"] == 3
    clarify["revision"] = 3
    ask_budget = api(estimates, clarify)
    asked = execute(clarify)
    assert asked["result"]["questions"] == [QUESTION]
    ask_input = check_request(server.requests[-1], CLARIFY, ask_budget)
    assert ask_input["answers"] == []
    first_md, second_md, table = ask_input["fragments"]
    assert first_md["text"] == quotes[0] and second_md["id"] == unused
    assert table["table"] == "orders"
    assert [x["kind"] for x in table["items"]] == ["TABLE", "COLUMN", "COLUMN"]
    assert all(x["id"].startswith("S2.") for x in table["items"])
    assert "INSERT" not in json.dumps(ask_input) and "CREATE TABLE" not in json.dumps(ask_input)
    qpath = runs + "/" + asked["runId"]
    assert api(qpath + "/evidence/G1")["quote"] == create["goal"]
    api(qpath + "/evidence/" + unused, expected=404)
    answer = {"questionId": "Q1", "state": "ANSWERED", "text": "按子类建模"}
    workspace = dict(selected, decisions=[answer], clarificationRunId=asked["runId"])
    save = dict(create, revision=3, workspace=workspace)
    p1.call("PUT", a, 422, dict(save, goal="改变目标"), "STALE_QUESTIONS")
    for bad in ([answer, answer], [dict(answer, state="UNSURE")], [dict(answer, text=" ")]):
        p1.call("PUT", a, 422, dict(save, workspace=dict(workspace, decisions=bad)))
    assert p1.call("PUT", a, 200, save)["workspace"] == workspace
    generate["revision"] = 4
    estimate = api(estimates, generate)
    generated = execute(generate, "evidence")
    inputs = check_request(server.requests[-1], GENERATE, estimate)
    assert inputs["answers"] == [{"id": "A1", "question": QUESTION["question"], "answer": answer["text"]}]
    assert inputs["fragments"] == ask_input["fragments"]
    assert server.file_ref in json.dumps(inputs["fragments"])
    v2 = models + "/" + generated["modelVersionId"]
    assert api(v2 + "/evidence/A1")["quote"] == QUESTION["question"] + "\n" + answer["text"]
    evidence = api(v2 + "/evidence/" + server.file_ref)
    assert evidence["quote"] == quotes[0] and evidence["versionId"] == vid and evidence["fragment"] == parts[0]
    api(v2 + "/evidence/" + unused, expected=404)
    api(v1 + "/evidence/A1", expected=404)
    for path in (qpath, qpath + "/evidence/G1", v2, v2 + "/evidence/" + server.file_ref):
        api(b + path[len(a):], expected=404)
    versions = api(models)
    assert [v["modelVersionId"] for v in versions] == [generated["modelVersionId"], done["modelVersionId"]]
    assert not versions[0]["adopted"] and not versions[0]["needsReview"]
    assert versions[1]["adopted"] and versions[1]["needsReview"]
    assert p1.get(a)["adoptedVersionId"] == done["modelVersionId"]
    print("PASS selected files, clarification, answers, evidence isolation and version history")

    clarify["revision"] = 4
    execute(clarify, "duplicate", "INVALID_SHAPE")
    for mode, error in [("empty", "MODEL_EMPTY"), ("interrupt", "MODEL_INTERRUPTED"),
                        ("length", "OUTPUT_TRUNCATED"), ("json", "INVALID_SHAPE"),
                        ("unknown", "INVALID_EVIDENCE"), ("503", "MODEL_UPSTREAM"),
                        ("429", "MODEL_RATE_LIMITED")]:
        failed = execute(generate, mode, error)
        assert failed["modelName"] == "test-model" and failed["durationMs"] >= 0
        assert ("usage" in failed) == (mode not in ("503", "429"))
        assert api(models) == versions and api(v1) == preview
    retried = execute(generate, "partial_rules")
    partial = models + "/" + retried["modelVersionId"]
    candidate = api(partial)
    issue, = [f for f in candidate["findings"] if f["code"] == "RULE_REVIEW"]
    assert issue in retried["findings"] and issue["path"] == "/policies/1/exceptions/0/when"
    assert issue["review"]["original"]["exceptions"][0]["effect"] == "免审"
    assert issue["review"]["evidenceIds"] == ["A1", server.file_ref]
    policy, = candidate["model"]["policies"]
    assert policy["key"] == "GoodPolicy" and policy["exceptions"] == []
    assert "BadPolicy" not in candidate["turtle"]
    assert api(partial + "/evidence/" + server.file_ref) == evidence
    api(partial + "/evidence/" + unused, expected=404)
    api(b + partial[len(a):] + "/evidence/" + server.file_ref, expected=404)
    print("PASS partial rules, original exception, evidence isolation and TTL exclusion")
    assert retried["runId"] != failed["runId"] and len(api(models)) == 3
    print("PASS invalid questions, empty, interrupted, truncated, malformed, unknown evidence, 503/429, retry")

    newer = p1.call("POST", source + "/versions", 201, {"baseVersionId": vid, "content": "新版"})
    p1.call("DELETE", source + "?baseVersionId=" + newer["current"]["versionId"], 204)
    assert api(v2 + "/evidence/" + server.file_ref) == evidence
    assert p1.get(a)["workspace"] == dict(p1.EMPTY, sourceVersionIds=[sql_vid], allowPartial=True)
    assert all(v["needsReview"] for v in api(models) if v["modelVersionId"] != done["modelVersionId"])
    large = p1.call("POST", a + "/sources", 201, {"name": "超限", "type": "MARKDOWN", "content": "x" * 160000})
    oversized = dict(p1.EMPTY, sourceVersionIds=[large["current"]["versionId"]])
    saved = p1.call("PUT", a, 200, dict(create, revision=5, workspace=oversized))
    generate["revision"] = saved["revision"]
    calls = len(server.requests)
    assert not api(estimates, generate)["fits"]
    api(runs, generate, 422, "big", "CONTEXT_LIMIT_EXCEEDED")
    assert p1.get(a)["lastRunId"] == retried["runId"] and len(server.requests) == calls
    p1.call("DELETE", a + "?revision=" + str(saved["revision"]), 204)
    api(v2, expected=404)
    api(runs, generate, 404, "first")
    p1.call("DELETE", b + "?revision=1", 204)
    print("PASS immutable snapshots after archive, context refusal without model calls")


def markdown(server):
    create = {"name": "Markdown-" + uuid4().hex, "goal": "采购订单与供应商"}
    a = p1.O + "/" + p1.call("POST", p1.O, 201, create)["ontologyId"]
    path = a + "/sources"
    raw = "# 订单📎\r\n需审批\r\n# 受限\r\npassword: private-value"
    body = {"name": "流程", "content": raw, "type": "MARKDOWN", "parseMode": "LLM"}
    server.mode = "normal"
    count = len(server.requests)
    for bad in ({"type": "SQL"}, {"parseMode": "AUTO"}, {"content": "password: secret"},
                {"content": "x" * 900000}):
        p1.call("POST", path, 422, {**body, **bad})
    assert len(server.requests) == count and not p1.get(path)
    doc = p1.call("POST", path, 201, body)
    assert len(server.requests) == count + 1
    sent = json.loads(server.requests[-1]["messages"][1]["content"])
    assert sent == {"sections": [{"id": "M1", "titlePath": ["订单📎"], "text": raw.split("# 受限")[0]}]}
    source = path + "/" + doc["sourceId"]
    sections, quotes = p1.inspect_version(source, doc, raw, "PARTIAL")
    hint = {"type": "RULE", "subject": "订单", "effect": "需审批", "statement": "订单需要审批"}
    assert sections[0]["knowledge"] == [dict(hint, quote="需审批")]
    vid = doc["current"]["versionId"]
    versions = source + "/versions"
    replace = {"baseVersionId": vid, "content": raw, "parseMode": "LLM"}
    server.mode = "bad_quote"
    p1.call("POST", versions, 422, replace, "INVALID_KNOWLEDGE")
    server.mode = "503"
    p1.call("POST", versions, 502, replace, "MODEL_UPSTREAM")
    assert p1.get(source) == doc and len(p1.get(versions)) == 1
    count = len(server.requests)
    newer = p1.call("POST", versions, 201, dict(replace, parseMode="STATIC"))
    assert newer["current"]["parserVersion"] == "markdown-1"
    p1.call("POST", versions, 409, replace, "VERSION_CONFLICT")
    assert len(server.requests) == count
    server.mode = "block"
    server.entered.clear()
    server.release.clear()
    base = newer["current"]["versionId"]
    with ThreadPoolExecutor(max_workers=1) as pool:
        pending = pool.submit(p1.call, "POST", versions, 409, dict(replace, baseVersionId=base), "VERSION_CONFLICT")
        try:
            assert server.entered.wait(10)
            winning = p1.call("POST", versions, 201, {"baseVersionId": base, "content": raw})
        finally:
            server.release.set()
        pending.result()
    assert p1.get(source) == winning
    server.mode = "normal"
    latest = p1.call("POST", versions, 201, dict(replace, baseVersionId=winning["current"]["versionId"]))
    assert latest["current"]["parserVersion"] == "markdown-llm-4"
    assert latest["current"]["versionNo"] == 4
    ws = dict(p1.EMPTY, sourceVersionIds=[vid], allowPartial=True)
    saved = p1.call("PUT", a, 200, dict(create, revision=1, workspace=ws))
    server.mode = "mixed_coverage"
    result = wait(a, api(a + "/runs", {"task": "GENERATE", "revision": saved["revision"]}, 202, uuid4().hex))
    assert {"COVERAGE_IGNORED", "KNOWLEDGE_GAP"} <= {f["code"] for f in result["findings"]}
    preview = api(a + "/model-versions/" + result["modelVersionId"])
    assert "coverage" not in preview["model"] and "PurchaseOrder" in preview["turtle"]
    server.mode = "normal"
    section = json.loads(server.requests[-1]["messages"][1]["content"])["fragments"][0]
    assert section["text"] == quotes[0] and section["knowledgeHints"] == [dict(hint, hintId=section["id"] + "#0", category="RULE")]
    server.mode = "staged"
    before = len(server.requests)
    req = {"task":"GENERATE","revision":saved["revision"],"staged":True}
    staged = wait(a, api(a + "/runs", req, 202, uuid4().hex))
    assert len(server.requests) == before + 2 and staged["usage"]["totalTokens"] == 248
    preview = api(a + "/model-versions/" + staged["modelVersionId"])
    linked, = [f["mapping"] for f in preview["findings"] if f["code"] == "KNOWLEDGE_LINKED"]
    assert linked["verified"] == ["K/PurchaseOrder", "K/Approval"]
    assert preview["model"]["policies"][0]["key"] == "Approval"
    server.mode = "harness"
    before = len(server.requests)
    req = {"task":"GENERATE","revision":saved["revision"],"harness":True}
    assert any(f["code"]=="HARNESS" for f in api(a+"/context-estimates",req)["findings"])
    done = wait(a,api(a + "/runs",req,202,uuid4().hex))
    assert len(server.requests)==before+7 and done["usage"]["totalTokens"]==868
    preview = api(a + "/model-versions/" + done["modelVersionId"])
    assert preview["model"]["policies"][0]["key"]=="Approval"
    assert any("已采用修复" in f["message"] for f in preview["findings"])
    assert any("已采用局部修复" in f["message"] for f in preview["findings"])
    assert any("自动校正" in f["message"] for f in preview["findings"])
    assert any(f.get("step",{}).get("total_tokens")==124 for f in preview["findings"] if isinstance(f.get("step"),dict))
    server.mode = "block"
    server.entered.clear()
    server.release.clear()
    before = len(server.requests)
    queued = api(a + "/runs",req,202,uuid4().hex)
    try:
        assert server.entered.wait(10)
        api(a+"/runs/"+queued["runId"]+"/stop",{},200,code="STOP_REQUESTED")
    finally:
        server.release.set()
    cancelled = wait(a,queued,"HARNESS_STOPPED")
    assert len(server.requests)==before+1 and cancelled["usage"]["totalTokens"]==124
    print("PASS semantic correction, independent review, trace, metering and cooperative stop")
    server.mode = "normal"
    small = "# 订单\n需审批"
    src = p1.call("POST", path, 201, dict(body, content=small))
    endpoint = path + "/" + src["sourceId"]
    text = "# 新订单\n需审批\n" + small
    changed = p1.call("POST", endpoint + "/versions", 201,
                      {"baseVersionId": src["current"]["versionId"], "content": text, "parseMode": "LLM"})
    parts, _ = p1.inspect_version(endpoint, changed, text, "SUCCESS")
    assert parts[1]["reused"] and parts[1]["units"][0]["span"]["startLine"] == 4
    assert [part["id"] for part in json.loads(server.requests[-1]["messages"][1]["content"])["sections"]] == ["M1"]
    p1.call("DELETE", a + "?revision=" + str(saved["revision"]), 204)
    print("PASS Markdown knowledge, safe excerpts, version atomicity, section reuse and generation hints")


def batch_markdown(server):
    create = {"name": "Batch-" + uuid4().hex, "goal": "采购订单与供应商"}
    a = p1.O + "/" + p1.call("POST", p1.O, 201, create)["ontologyId"]
    path = a + "/sources"
    jobs = a + "/markdown-jobs"
    count = len(server.requests)

    def add(name, kind="MARKDOWN"):
        return p1.call("POST", path, 201, {"name": name, "type": kind, "content": "# 订单\r\n需审批"})

    def status(doc, expected):
        deadline = time.monotonic() + 15
        while True:
            result = p1.get(path + "/" + doc["sourceId"])
            if result.get("parseJob", {}).get("status") == expected:
                return result
            assert time.monotonic() < deadline, result
            time.sleep(.15)

    first, second = add("一"), add("二")
    one, two = [doc["current"]["versionId"] for doc in (first, second)]
    sql = add("DDL", "SQL")
    for invalid in ([], [one, one], [one, sql["current"]["versionId"]]):
        api(jobs, {"versionIds": invalid}, 422)
    assert all("parseJob" not in doc for doc in p1.get(path))
    assert len(server.requests) == count
    server.entered.clear()
    server.release.clear()
    server.mode = "block"
    try:
        batch = {"versionIds": [one, two]}
        assert api(jobs, batch, 202) == {"accepted": 2}
        assert server.entered.wait(10)
        status(first, "RUNNING")
        status(second, "QUEUED")
        assert api(jobs, batch, 202) == {"accepted": 0}
        api(a + "/runs", {"task": "GENERATE", "revision": 1}, 409, uuid4().hex, "PARSE_ACTIVE")
        third = add("三")
        assert third["current"]["versionNo"] == 1
        server.mode = "bad_quote"
    finally:
        server.release.set()
    success = status(first, "SUCCEEDED")
    assert success["current"]["versionId"] == success["parseJob"]["outputVersionId"]
    assert success["current"]["versionNo"] == 2
    failed = status(second, "FAILED")
    assert failed["current"] == second["current"] and failed["parseJob"]["message"]
    assert len(server.requests) == count + 3
    api(jobs, batch, 409, code="VERSION_CONFLICT")
    server.mode = "normal"
    assert api(jobs, {"versionIds": [two]}, 202)["accepted"] == 1
    assert status(second, "SUCCEEDED")["current"]["versionNo"] == 2
    assert len(server.requests) == count + 4
    server.mode = "block"
    server.entered.clear()
    server.release.clear()
    third_path = path + "/" + third["sourceId"]
    old = third["current"]["versionId"]
    try:
        assert api(jobs, {"versionIds": [old]}, 202)["accepted"] == 1
        assert server.entered.wait(10)
        replacement = p1.call("POST", third_path + "/versions", 201,
                              {"baseVersionId": old, "content": "新内容"})
        new = replacement["current"]["versionId"]
        api(jobs, {"versionIds": [new]}, 409, code="PARSE_ACTIVE")
    finally:
        server.release.set()
    deadline = time.monotonic() + 10
    while "parseJob" in p1.get(third_path):
        assert time.monotonic() < deadline
        time.sleep(.1)
    assert p1.get(third_path)["current"]["versionId"] == new
    assert len(p1.get(third_path + "/versions")) == 2
    assert p1.get(a)["workspace"] == p1.EMPTY
    p1.call("DELETE", a + "?revision=1", 204)
    print("PASS batch opt-in, non-blocking import, duplicate suppression, isolated failure and retry")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--serve", action="store_true", help="Run just the local provider mock")
    args = parser.parse_args()
    with Mock() as server:
        if args.serve:
            print("Mock listening on http://127.0.0.1:18990", flush=True)
            server.serve_forever()
        else:
            if not __debug__ or os.getenv("P2_TEST_DB") != "1":
                raise SystemExit("Confirm an isolated DB and mock provider with P2_TEST_DB=1. Keep assertions enabled.")
            threading.Thread(target=server.serve_forever, daemon=True).start()
            try:
                run(server)
                markdown(server)
                batch_markdown(server)
            finally:
                server.shutdown()
