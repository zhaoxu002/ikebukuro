"""Isolated HTTP acceptance. Same loopback backend and dummy settings as tests/p2.py."""
import json
import os
import threading
import time
from uuid import uuid4
from rdflib import Graph, URIRef, RDFS
from rdflib.compare import isomorphic

import p1
from p2 import Mock, api

TTL = """
@prefix ex: <https://external.example/commerce#> .
@prefix owl: <http://www.w3.org/2002/07/owl#> .
@prefix rdfs: <http://www.w3.org/2000/01/rdf-schema#> .
ex:Order a owl:Class ; rdfs:label "Order"@en, "订单"@zh ;
    rdfs:subClassOf [ a owl:Restriction ; owl:onProperty ex:customer ; owl:someValuesFrom ex:Customer ] .
ex:Customer a rdfs:Class ; rdfs:label "客户"@zh .
ex:customer a owl:ObjectProperty ; rdfs:domain ex:Order ; rdfs:range ex:Customer .
<manual> owl:imports <https://invalid.example/ignore> .
""" + "".join(f'ex:Other{i} a owl:Class ; rdfs:comment "保留在本地{i}" .\n' for i in range(100))


class LocalMock(Mock):
    def reply(self, request):
        status, response = super().reply(request)
        message = request["messages"][1]["content"]
        data = json.loads(message)
        assert "保留在本地" not in message and "owl:imports" not in message
        assert len(data["conceptIndex"]) == 100
        assert {c["key"] for c in data["baseModel"]["concepts"]} == {"Order", "Customer"}
        delta = {"questions": [], "update": [], "evidence": [], "notices": [], "coverage": {},
                 "add": {"concepts": [{"key": "Refund", "label": "退款", "evidenceIds": ["S1.M1"]}],
                         "relations": [{"key": "refundOrder", "label": "关联订单", "source": "Refund",
                                        "target": "Order", "evidenceIds": ["S1.M1"]}]}}
        if self.mode == "hidden":
            delta["update"] = [{"target": "K/Other1", "description": "错误", "evidenceIds": ["S1.M1"]}]
        response["choices"][0]["message"]["content"] = json.dumps(delta)
        return status, response


def check(server):
    create = {"name": "P6-" + uuid4().hex, "goal": "管理交易履行"}
    o = p1.call("POST", p1.O, 201, create)
    path = p1.O + "/" + o["ontologyId"]
    versions = path + "/model-versions"
    endpoint = versions + "/import-turtle"
    req = {"revision": 1, "content": TTL, "previewOnly": True, "baseIri": "https://external.example/docs/"}
    assert api(endpoint, req)["concepts"] == 102
    api(endpoint, dict(req, content="<broken"), 422, code="INVALID_TURTLE")
    api(endpoint, dict(req, revision=2, previewOnly=False), 409, code="STALE_REVISION")
    assert api(versions) == [] and not server.requests
    only = api(endpoint, dict(req, content="<a> <b> [ <c> 7 ] .", previewOnly=False))
    assert not api(versions + "/" + only["modelVersionId"])["model"]["concepts"]
    saved = api(endpoint, dict(req, previewOnly=False))
    mid = saved["modelVersionId"]
    imported = api(versions + "/" + mid)
    assert isomorphic(Graph().parse(data=TTL, publicID=req["baseIri"], format="turtle"),
                      Graph().parse(data=imported["turtle"], format="turtle"))
    assert "adoptedVersionId" not in p1.get(path) and not server.requests
    assert api(versions+"/"+mid+"/evidence/T1")["quote"] == TTL
    doc = p1.call("POST", path+"/sources", 201, {"name": "退款", "type": "MARKDOWN", "content": "退款关联订单"})
    ws = dict(p1.EMPTY, sourceVersionIds=[doc["current"]["versionId"]])
    p1.call("PUT", path, 200, dict(create, revision=1, workspace=ws))
    task = {"task": "INCREMENT", "revision": 2, "baseVersionId": mid}
    estimates = path+"/context-estimates"
    full = api(estimates, dict(task, contextMode="FULL"))
    auto = api(estimates, task)
    assert auto["inputTokens"] < full["inputTokens"]
    assert auto == api(estimates, dict(task, contextMode="LOCAL"))
    api(estimates, dict(task, contextMode="UNKNOWN"), 422)
    for mode in ("hidden", "normal"):
        server.mode = mode
        rid = api(path+"/runs", task, 202, uuid4().hex)["runId"]
        deadline = time.monotonic()+30
        while True:
            run = api(path+"/runs/"+rid)
            if run["status"] in ("FAILED","SUCCEEDED"):
                break
            assert time.monotonic()<deadline
            time.sleep(.2)
        if mode == "hidden":
            assert run["findings"][-1]["code"] == "OUTSIDE_CONTEXT", run
        else:
            assert run["status"] == "SUCCEEDED", run
    new = versions+"/"+run["modelVersionId"]
    result = api(new)
    assert len(result["model"]["concepts"]) == 103
    assert api(new+"/evidence/B1")["quote"] == TTL
    graph = Graph().parse(data=result["turtle"], format="turtle")
    edge = URIRef(o["namespace"]+"refundOrder")
    assert (edge, RDFS.range, URIRef("https://external.example/commerce#Order")) in graph
    graph.remove((edge, None, None))
    graph.remove((URIRef(o["namespace"]+"Refund"), None, None))
    assert isomorphic(graph, Graph().parse(data=imported["turtle"], format="turtle"))
    print("PASS RDF preservation, import, context isolation, complete merge, input estimates",
          full["inputTokens"], auto["inputTokens"])
    p1.call("DELETE", path+"?revision=2", 204)


if __name__ == "__main__":
    if not __debug__ or os.getenv("P6_TEST_DB") != "1":
        raise SystemExit("Set P6_TEST_DB=1 only for isolated PostgreSQL and the local mock")
    with LocalMock() as mock:
        threading.Thread(target=mock.serve_forever, daemon=True).start()
        try:
            check(mock)
        finally:
            mock.shutdown()
