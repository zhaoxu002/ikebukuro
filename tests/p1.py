"""P1 HTTP acceptance. Use only with an isolated test database.

P1_TEST_DB=1 P1_URL=http://127.0.0.1:8080 python tests/p1.py
The suite creates two ontologies and archives only those IDs. History remains.
"""
import hashlib
import json
import os
import re
import threading
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path
from urllib.error import HTTPError
from urllib.request import Request, urlopen
from uuid import uuid4

import yaml
from jsonschema import Draft202012Validator, FormatChecker

ROOT = Path(__file__).resolve().parents[1]
API = yaml.safe_load((ROOT / "contracts/Ontology-Sources.openapi.yaml").read_text(encoding="utf8"))
BASE = os.getenv("P1_URL", "http://127.0.0.1:8080").rstrip("/")
O = "/api/v1/ontologies"
EMPTY = {"sourceVersionIds": [], "allowPartial": False, "decisions": []}


def call(method, path, expected, body=None, code=None):
    data = body if isinstance(body, bytes) or body is None else json.dumps(body, ensure_ascii=False).encode()
    req = Request(BASE + path, data, {"Content-Type": "application/json"}, method=method)
    try:
        response = urlopen(req, timeout=30)
    except HTTPError as error:
        response = error
    with response:
        status, raw = response.status, response.read()
    allowed = expected if isinstance(expected, tuple) else (expected,)
    assert status in allowed, (method, path, expected, status, raw[:350])
    ids = iter(["ontologyId", "sourceId", "versionId"])
    route = re.sub(r"/\d+(?=/|$)", lambda _: "/{" + next(ids) + "}", path.split("?")[0])
    contract = API["paths"][route][method.lower()]["responses"][str(status)]
    if status == 204:
        assert not raw
        return
    result = json.loads(raw)
    schema = contract["content"]["application/json"]["schema"]
    Draft202012Validator({"components": API["components"], **schema},
                         format_checker=FormatChecker()).validate(result)
    if status >= 400:
        finding = result["findings"][0]
        assert finding["severity"] == "ERROR"
        assert not finding["path"] or finding["path"].startswith("/")
        if code:
            assert finding["code"] == code, finding
    return result


def get(path):
    return call("GET", path, 200)


def race(method, path, payloads, success, conflict):
    barrier = threading.Barrier(2)

    def send(body):
        barrier.wait(timeout=10)
        return call(method, path, (success, 409), body, code=conflict)

    with ThreadPoolExecutor(max_workers=2) as pool:
        results = list(pool.map(send, payloads))
    winners = [r for r in results if "findings" not in r]
    assert len(winners) == 1, results
    return winners[0]


def inspect_version(source_path, source, text, status):
    summary = source["current"]
    version = get(source_path + "/versions/" + summary["versionId"])
    assert version["sourceId"] == source["sourceId"]
    assert all(version[k] == v for k, v in summary.items())
    assert version["parseStatus"] == status, version["parsedContent"]["issues"]
    assert version["rawContent"] == text
    assert version["contentHash"] == hashlib.sha256(text.encode()).hexdigest()
    fragments = version["parsedContent"]["fragments"]
    assert len({f["localId"] for f in fragments}) == len(fragments) == version["fragmentCount"]
    assert len(version["parsedContent"]["issues"]) == version["issueCount"]
    assert bool(version["issueCount"]) == (status != "SUCCESS")
    assert bool(fragments) == (status != "FAILED")
    encoded = text.encode("utf-16-le")
    quotes = []
    for f in fragments:
        span = f["span"]
        start, end = span["start"] * 2, span["end"] * 2
        assert 0 <= start < end <= len(encoded)
        assert span["startLine"] == 1 + encoded[:start].decode("utf-16-le").count("\n")
        quotes.append(encoded[start:end].decode("utf-16-le"))
    return fragments, quotes


def run():
    create = {"name": "P1-" + uuid4().hex, "goal": "采购业务"}
    call("POST", O, 400, b"{")
    call("POST", O, (400, 422), b'{"name":"x","name":"y","goal":"z"}')
    for bad in ({"name": " "}, {"goal": None}, {"goal": 9}, {"revision": 1}, {"name": "x" * 121}):
        call("POST", O, 422, {**create, **bad})
    first, second = [call("POST", O, 201, create) for _ in range(2)]
    a, b = [O + "/" + obj["ontologyId"] for obj in (first, second)]
    assert a != b and first["namespace"] != second["namespace"]
    assert first["namespace"].endswith("#") and first["revision"] == 1
    assert first["workspace"] == EMPTY and first["sourceCount"] == 0
    assert first in get(O) and get(a) == first
    print("PASS ontology creation, strict JSON and defaults")

    md = "# 采购📎\r\n说明\r\n## 订单\r\n```sql\r\n# 非标题\r\n```"
    document = {"name": "样例", "type": "MARKDOWN", "content": "\ufeff" + md}
    for bad in ({"content": " \n"}, {"content": "a\0b"}, {"type": "TXT"}, {"name": None}):
        call("POST", a + "/sources", 422, {**document, **bad})
    call("POST", a + "/sources", 413, {**document, "content": "📎" * (5 * 1024 * 256 + 1)})
    assert get(a + "/sources") == []
    local, remote = [call("POST", p + "/sources", 201, document) for p in (a, b)]
    source = a + "/sources/" + local["sourceId"]
    remote_path = b + "/sources/" + remote["sourceId"]
    v1 = local["current"]["versionId"]
    assert local == get(source) and local != remote
    sections, quotes = inspect_version(source, local, md, "SUCCESS")
    assert [s["titlePath"] for s in sections] == [["采购📎"], ["采购📎", "订单"]]
    assert quotes[0].rstrip() == "# 采购📎\r\n说明"
    assert quotes[1].rstrip() == md[md.index("## 订单"):]
    assert get(b + "/sources") == [remote]
    for suffix in ("", "/versions", "/versions/" + v1):
        call("GET", b + "/sources/" + local["sourceId"] + suffix, 404)
    call("GET", source + "/versions/" + remote["current"]["versionId"], 404)
    print("PASS Markdown UTF-16 offsets, BOM, CRLF, byte limit and isolation")

    sql = ("CREATE TABLE orders (a bigint, b int, FOREIGN KEY (b,a) REFERENCES vendors (x,y));\n"
           "COMMENT ON TABLE orders IS '订单';\nINSERT INTO orders VALUES (1,2);")
    ddl = call("POST", a + "/sources", 201, {"name": "样例", "type": "SQL", "content": sql})
    ddl_path = a + "/sources/" + ddl["sourceId"]
    ddl_id = ddl["current"]["versionId"]
    parts, quotes = inspect_version(ddl_path, ddl, sql, "PARTIAL")
    fk, = [p for p in parts if p.get("constraintType") == "FK"]
    assert fk["columns"] == ["b", "a"] and fk["refColumns"] == ["x", "y"]
    assert any(p["kind"] == "RAW_DDL" and q.strip().startswith("COMMENT ON") for p, q in zip(parts, quotes))
    assert all("INSERT" not in quote for quote in quotes)
    current = get(a)
    assert current["workspace"] == EMPTY and current["sourceCount"] == 2 and current["revision"] == 1

    def update(revision, ids, partial=False, **changes):
        workspace = dict(EMPTY, sourceVersionIds=ids, allowPartial=partial, **changes)
        return dict(create, revision=revision, workspace=workspace)

    call("PUT", a, 404, update(1, [remote["current"]["versionId"]]))
    for bad in (update(1, [v1, v1]), update(1, [ddl_id]), update(1, [int(v1)]),
                update(1, [], "true"), update("1", []), update(1, [], unknown=True),
                update(1, [], decisions=[{"questionId": "Q1", "state": "SKIPPED"}])):
        call("PUT", a, 422, bad)
    save = update(1, [ddl_id, v1], True)
    winner = race("PUT", a, [dict(save, name="A"), dict(save, name="B")], 200, "STALE_REVISION")
    assert winner["revision"] == 2 and winner["namespace"] == first["namespace"]
    assert winner["workspace"] == save["workspace"] and winner == get(a)
    print("PASS composite FK, independent comment, partial consent, optimistic PUT")

    versions = source + "/versions"
    replacement = {"baseVersionId": v1, "content": md}
    latest = race("POST", versions, [replacement, replacement], 201, "VERSION_CONFLICT")
    v2 = latest["current"]["versionId"]
    assert v1 != v2 and latest["current"]["contentHash"] == local["current"]["contentHash"]
    assert get(versions) == [latest["current"], local["current"]]
    call("PUT", a, 422, update(2, [v1, v2]))
    call("DELETE", source + "?baseVersionId=" + v1, 409, code="VERSION_CONFLICT")
    only_insert = "INSERT INTO orders VALUES (3,4);"
    failed = call("POST", ddl_path + "/versions", 201, {"baseVersionId": ddl_id, "content": only_insert})
    inspect_version(ddl_path, failed, only_insert, "FAILED")
    inspect_version(ddl_path, ddl, sql, "PARTIAL")
    bad_id = failed["current"]["versionId"]
    call("PUT", a, 422, update(2, [bad_id], True))
    assert get(a)["workspace"] == save["workspace"]
    assert call("PUT", a, 200, update(2, [ddl_id, v1], True))["revision"] == 3
    print("PASS append-only versions, concurrent replacement, failed parse and historical selection")

    call("DELETE", source + "?baseVersionId=" + v2, 204)
    remaining = get(a)
    assert remaining["workspace"]["sourceVersionIds"] == [ddl_id]
    assert remaining["revision"] == 4 and remaining["sourceCount"] == 1
    assert get(a + "/sources") == [failed]
    call("PUT", a, (404, 422), update(4, [v1]))
    call("DELETE", a + "?revision=3", 409, code="STALE_REVISION")
    call("DELETE", a + "?revision=4", 204)
    for path in (a, a + "/sources", ddl_path, ddl_path + "/versions", ddl_path + "/versions/" + ddl_id):
        call("GET", path, 404)
    assert get(remote_path) == remote
    call("DELETE", b + "?revision=1", 204)
    assert all(x["ontologyId"] not in (first["ontologyId"], second["ontologyId"]) for x in get(O))
    print("PASS source and ontology archive, selection cleanup and visibility")


if __name__ == "__main__":
    if not __debug__ or os.getenv("P1_TEST_DB") != "1":
        raise SystemExit("Use a dedicated test database, set P1_TEST_DB=1 and keep assertions enabled.")
    run()
