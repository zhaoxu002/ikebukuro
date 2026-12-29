package demo;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.util.ArrayDeque;
import java.util.Map;
import org.springframework.core.io.ClassPathResource;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;

import static java.nio.charset.StandardCharsets.UTF_8;

/** Compile the immutable system messages once, from packaged project resources. */
final class InputsPrompt {
    private final Map<String,String> messages;

    InputsPrompt() throws IOException {
        var yaml=new Yaml(new SafeConstructor(new LoaderOptions()));
        Object contract=yaml.load(read("contracts/Ontology-Sources.openapi.yaml"));
        var models=new ObjectMapper().valueToTree(contract).at("/components/schemas");
        String common=read("prompts/common.md");
        String modeling=String.join("\n",common,read("prompts/rules.md"),read("prompts/coverage.md"));
        var draft=(ObjectNode)models.required("ModelDraft");
        var props=(ObjectNode)draft.required("properties");
        props.putObject("coverage").put("type","object").putObject("additionalProperties")
            .put("$ref","#/components/schemas/CoverageEntry");
        draft.withArray("required").add("schemaVersion").add("constraints").add("policies").add("coverage");
        var core=draft.deepCopy();
        core.remove("dependentRequired");
        core.putArray("required").add("concepts").add("relations").add("inheritances").add("dataProperties");
        ((ObjectNode)core.get("properties")).retain("concepts","relations","inheritances","dataProperties");
        var rules=draft.deepCopy();
        rules.remove("dependentRequired");
        rules.putArray("required").add("constraints").add("policies").add("coverage");
        ((ObjectNode)rules.get("properties")).retain("constraints","policies","coverage");
        ((ObjectNode)models).set("Core",core);
        ((ObjectNode)models).set("RuleStage",rules);
        messages=Map.of(
            "CORE_FIX",common+"\n"+read("prompts/core-fix.md"),
            "INSPECT",common+"\n"+read("prompts/inspect.md"),
            "AUDIT",common+"\n"+read("prompts/audit.md"),
            "REPAIR",String.join("\n",modeling,read("prompts/repair.md"),schema(models,"ModelDraft").toString()),
            "CORE",String.join("\n",common,
                "只生成本体骨架。逐个检查概念是否参与关系或继承。仅用于举例、界面展示或与业务对象作区分的背景名词，若无建模需要则不单独建类。重要独立概念可保留，禁止编造关联。围绕 goal 合并同义对象，结合 answers 和原文为业务规则准备概念、属性、关系和继承。key 使用英文字母开头的 ASCII 字母数字下划线串，中文名称写入 label。key 跨类型唯一，关系端点及 owner 必须已声明。每条关系的两个端点都要在 concepts 中声明，禁止为填补缺失端点而自关联。对于每个 X 只属于一个 Y 的规则，务必从 X 指向 Y，支持出向计数。例如“每个明细属于一个订单”用明细→订单，而非订单→明细。不得为了成对而额外添加逆向关系。knowledgeHints 仅供核实，evidenceIds 只填 fragments 或 items 的 id、明确回答的 id。严禁用 hintId、带 # 的编号、标题或原文。严格按 Schema 输出。",
                schema(models,"Core").toString()),
            "RULES",String.join("\n",modeling,
                "基于固定 skeleton 和原文生成 constraints、policies 和 coverage。不得修改骨架或复用已占用的 key。逐条核对规则、条件、例外，复杂计算和跨对象要求用有依据的文字政策保留。只返回这三个字段。",
                schema(models,"RuleStage").toString()),
            "CLARIFY", compile(common, "clarify", models,"Questions","questions"),
            "INCREMENT", String.join("\n",modeling,read("prompts/increment.md"),schema(models,"ModelDelta").toString()),
            "GENERATE", compile(modeling, "generate", models,"ModelDraft","draft"),
            "REVISE", compile(modeling+"\n"+read("prompts/generate.md"), "revise", models,"ModelDraft","draft"));
    }

    private static String read(String path) throws IOException {
        return new ClassPathResource(path).getContentAsString(UTF_8).strip();
    }

    private static String compile(String common,String task,JsonNode models,String name,String fixture)
        throws IOException {
        var contract=schema(models,name);
        return String.join("\n",common,read("prompts/"+task+".md"),
            "本次新增证据的短 ID 只来自用户消息 goal、fragments（含 items）和 answers 的 id 字段。",
            "章节的 knowledgeHints 是待核实提示，不能用作证据。请核对 text 原文，仅引用原文章节的 id。",
            "category 为 REFERENCE 的提示优先核对是否仅为出处。ENTITY 为实体，RELATION 按 subject → predicate → object 核对方向。",
            "RULE 为规则，CONDITION 为触发条件，EXCEPTION 为例外。核对 subject、condition、exception 和 effect 的作用范围，禁止把有条件的结果推广为普遍规则。",
            "输出 JSON Schema",contract.toString(),
            "以下示例仅说明格式，示例中的证据 ID 不属于本次输入。",name.equals("Questions") ? "{\"questions\":[]}" : read("fixtures/"+fixture+".json"));
    }

    // Copy only reachable definitions. The visited set is the result's own $defs,
    // so shared and recursive references stay local and cannot expand indefinitely.
    static ObjectNode schema(JsonNode models,String root) {
        ObjectNode result=JsonNodeFactory.instance.objectNode().put("$ref","#/$defs/"+root);
        var defs=result.putObject("$defs");
        var pending=new ArrayDeque<String>();
        pending.add(root);
        while (!pending.isEmpty()) {
            String name=pending.remove();
            if (defs.has(name)) continue;
            JsonNode type=models.required(name).deepCopy();
            defs.set(name,type);
            rewrite(type,pending);
        }
        return result;
    }

    private static void rewrite(JsonNode node,ArrayDeque<String> pending) {
        if (node.has("$ref")) {
            String pointer=node.get("$ref").asText();
            String base="#/components/schemas/";
            if (!pointer.startsWith(base)) throw new IllegalStateException("Nonlocal schema reference");
            String name=pointer.substring(base.length());
            pending.add(name);
            ((ObjectNode)node).put("$ref","#/$defs/"+name);
        }
        node.forEach(child->rewrite(child,pending));
    }

    ObjectNode payload(String model,String task,int output,ObjectNode input) {
        return chat(model,messages.get(task),output,input);
    }

    static ObjectNode chat(String model,String system,int output,ObjectNode input) {
        ObjectNode body=JsonNodeFactory.instance.objectNode().put("model",model)
            .put("stream",false).put("max_tokens",output);
        body.putObject("thinking").put("type","disabled");
        body.putObject("response_format").put("type","json_object");
        var turns=body.putArray("messages");
        turns.addObject().put("role","system").put("content",system);
        turns.addObject().put("role","user").put("content",input.toString());
        return body;
    }
}
