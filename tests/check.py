import json,re,yaml
from pathlib import Path
from jsonschema import Draft202012Validator
from openapi_spec_validator import validate
from rdflib import Graph,Namespace,Literal,RDF,RDFS,OWL,XSD
from rdflib.compare import isomorphic
root=Path(__file__).resolve().parents[1]
api=yaml.safe_load((root/'contracts/Ontology-Sources.openapi.yaml').read_text())
validate(api)
ops={op['operationId']:op for path in api['paths'].values() for op in path.values()}
assert len(ops)==sum(len(path) for path in api['paths'].values())==29
def valid(name,value):
    schema={'components':api['components'],'$ref':'#/components/schemas/'+name}
    Draft202012Validator(schema).validate(value)
def load(name):
    return json.loads((root/'fixtures'/(name+'.json')).read_text())
for req in load('requests'):
    op=ops[req['operation']]
    ref=op['requestBody']['content']['application/json']['schema']['$ref']
    valid(ref.split('/')[-1],req['body'])
    if req['operation']=='generate': assert req['key']
doc=(root/'docs/Ontology-Sources.md').read_text()
knowledge,parsed,samples=map(json.loads,re.findall(r'```json\n(.*?)```',doc,re.S))
valid("KnowledgePoint",knowledge)
valid("KnowledgePoint",dict(knowledge, actor="经理", action="审批", modality="MUST",
    threshold={"property":"金额","op":"GT","value":"100","unit":"元"}))
valid("KnowledgePoint",{"type":"ENTITY","subject":"采购订单","aliases":["采购单"],"quote":"采购订单又称采购单","statement":"采购订单又称采购单"})
valid("TurtleImport",{"content":"<a> <b> <c> .","revision":1,"previewOnly":True})
valid("RunRequest",{"task":"INCREMENT","revision":1,"baseVersionId":"1","contextMode":"LOCAL"})
valid("RunRequest",{"task":"INCREMENT","revision":1,"baseVersionId":"1"})
valid("ModelDelta",{"questions":[],"add":{},"update":[],"evidence":[],"coverage":{},"notices":[]})
valid('Parsed',parsed)
for t,x in zip(['CreateOntology','Import','UpdateOntology','RunRequest','NewFeedback','RunRequest'],samples,strict=True):valid(t,x)
valid('MarkdownBatch', {'versionIds':['10','20']})
q=load('questions');valid('Questions',q)
d=load('draft');valid('ModelDraft',d)
ids={i['id'] for i in load('context')['fragments']}
for arr in [*d.values(),q['questions']]:
    for item in arr:assert set(item['evidenceIds'])<=ids
g=Graph()
ns=Namespace('https://example.org/ontology/procurement#')
for kind,cls in [('concepts',OWL.Class),('dataProperties',OWL.DatatypeProperty),('relations',OWL.ObjectProperty)]:
    for x in d[kind]:
        u=ns[x['key']]
        g.add((u,RDF.type,cls));g.add((u,RDFS.label,Literal(x['label'],lang='zh')))
        if 'description' in x:g.add((u,RDFS.comment,Literal(x['description'],lang='zh')))
        if kind!='concepts':
            g.add((u,RDFS.domain,ns[x.get('source') or x['owner']]))
            g.add((u,RDFS.range,ns[x['target']] if 'target' in x else XSD[x['dataType']]))
for i in d['inheritances']:g.add((ns[i['child']],RDFS.subClassOf,ns[i['parent']]))
assert len(g)==16 and isomorphic(g,Graph().parse(root/'fixtures/expected.ttl',format='turtle'))
valid("RunRequest",{"task":"GENERATE","revision":1,"staged":True})
valid("CoverageEntry",{"status":"LINKED","targets":["K/Order","K/Pay"]})
valid("Finding",{"severity":"ERROR","code":"KNOWLEDGE_GAP","path":"/coverage/S1.M1#0",
      "message":"找不到目标元素","mapping":{"status":"INVALID","canonicalId":"S1.M1#0","verified":[],"raw":"K/Bad"}})

valid("RunRequest",{"task":"GENERATE","revision":1,"harness":True})
valid("RunRequest",{"task":"INCREMENT","revision":1,"harness":True,"baseVersionId":"7"})
print('PASS: 29 operations, request examples, evidence IDs, 16 RDF triples')
