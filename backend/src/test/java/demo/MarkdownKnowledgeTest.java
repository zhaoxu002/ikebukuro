package demo;

import demo.sources.parser.MarkdownParser;
import demo.sources.parser.TableKnowledge;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import com.fasterxml.jackson.databind.node.ObjectNode;
import static org.mockito.Mockito.*;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import org.junit.jupiter.api.Test;

class MarkdownKnowledgeTest {
    @Test void recoversMissingSentencesAndRowsAfterOneModelCall() {
        String raw = """
            ## 基本信息
            流程名称：管理交易履行
            ## 关键业务活动
            | 序号 | 活动名称 | 活动说明 | 参与角色 | 关键动作 |
            |---|:---|---|---|---:|
            | 4 | 客户下单 | 客户选择要购买的相关的云服务，选择配置，下单。签约订购是客户购买旅程的核心环节。 | 客户、交易系统| 选配产品、询价、下单、续费退订|
            | 5 | 支付结算 | 客户打款给华为云，或者直接支付完成服务的购买。对按需产品，客户可以直接选择开通服务，采用事后（按小时）计费的方式，完成计费，支付。 |客户、交易系统 | 充值、支付 |
            | 6 | 资源开通 | 人工开通场景涉及到客户人工验收 | | |
            | 7 | 资源使用 | 客户通过官网或ＡＰＩ调用资源进行使用 | | |
            """.replace("\n","\r\n");
        var parsed = MarkdownParser.parse(raw);
        var response = JsonNodeFactory.instance.objectNode();
        response.putArray("choices").addObject().put("finish_reason","stop").putObject("message")
            .put("content","""
                {"points":[
                {"id":"M1","type":"ENTITY","subject":"管理交易履行","statement":"流程名称为管理交易履行","quote":"流程名称：管理交易履行"},
                {"id":"M2","type":"ENTITY","subject":"签约订购","statement":"签约订购是核心环节","quote":"签约订购是客户购买旅程的核心环节"},
                {"id":"M2","type":"RELATION","subject":"客户","predicate":"参与","object":"客户下单","statement":"下单角色与动作","quote":"客户、交易系统| 选配产品、询价、下单、续费退订"},
                {"id":"M2","type":"RULE","subject":"云服务","condition":"按需产品","effect":"按小时事后计费","statement":"按需产品按小时计费","quote":"对按需产品，客户可以直接选择开通服务，采用事后（按小时）计费的方式，完成计费，支付。"}
                ]}
                """);
        var client = mock(DeepSeek.class);
        var inputs=mock(Inputs.class);
        when(inputs.extractionBytes(any())).thenReturn(24000);
        when(client.call(any())).thenReturn(response);
        new MarkdownKnowledge(inputs,client).enrich(raw,parsed);
        verify(client).call(any());
        var points = parsed.at("/fragments/1/knowledge");
        assertThat(points).hasSize(9);
        assertThat(points.at("/1/object").asText()).isEqualTo("客户下单");
        assertThat(points.at("/2/condition").asText()).isEqualTo("按需产品");
        assertThat(points.at("/3/origin").asText()).isEqualTo("TABLE");
        assertThat(points.get(3).path("statement").asText()).isEqualTo("客户下单（活动说明）：客户选择要购买的相关的云服务，选择配置，下单。");
        assertThat(points.get(4).path("statement").asText()).isEqualTo("支付结算（活动说明）：客户打款给华为云，或者直接支付完成服务的购买。");
        assertThat(points.toString()).contains("支付结算（参与角色）：客户、交易系统","支付结算（关键动作）：充值、支付",
            "资源开通（活动说明）：人工开通场景涉及到客户人工验收","客户通过官网或ＡＰＩ调用资源进行使用");
        for (var point : points) assertThat(raw).contains(point.required("quote").asText());
    }

    @Test void respectsFencesEscapedPipesAndColumnBoundaries() {
        String text = """
            ~~~md
            名称|规则
            ---|---
            示例|忽略
            ~~~
            名称|规则|备注
            ---|---|---
            订单|甲\\|乙||
            错列|忽略
            """;
        var fragment = JsonNodeFactory.instance.objectNode();
        TableKnowledge.complete(text,fragment);
        assertThat(fragment.path("knowledge")).hasSize(1);
        assertThat(fragment.at("/knowledge/0/statement").asText()).isEqualTo("订单（规则）：甲\\|乙");
    }

    @Test void preservesUnquotedConditionsAndAlternativesWithinOneSentence() {
        String text = """
            | 活动 | 说明 |
            | --- | --- |
            | 资源开通 | 自动开通或人工开通（人工开通场景涉及到客户人工验收） |
            | 登录 | 使用账号密码或手机号验证码。 |
            """;
        var fragment = JsonNodeFactory.instance.objectNode();
        var points = fragment.putArray("knowledge");
        points.addObject().put("quote","自动开通或人工开通");
        points.addObject().put("quote","使用账号密码");
        TableKnowledge.complete(text,fragment);
        assertThat(points).hasSize(4);
        assertThat(points.get(2).path("quote").asText()).isEqualTo("自动开通或人工开通（人工开通场景涉及到客户人工验收）");
        assertThat(points.get(3).path("quote").asText()).isEqualTo("使用账号密码或手机号验证码。");
    }

    @Test void keepsScopedHintsInOrderWithoutDuplicatingEvidence() {
        String raw = "付款后开通。试用免付。";
        var parsed = MarkdownParser.parse(raw);
        var points = ((ObjectNode)parsed.at("/fragments/0")).putArray("knowledge");
        points.addObject().put("statement","旧版").put("quote","开通");
        var fact = JsonNodeFactory.instance.objectNode().put("id","M1").put("subject","服务")
            .put("type","CONDITION").put("condition","付款后").put("effect","开通")
            .put("statement","付款后开通").put("quote","付款后开通");
        points.add(MarkdownKnowledge.validate(fact));
        fact.remove("condition");
        points.add(MarkdownKnowledge.validate(fact.put("type","EXCEPTION").put("exception","试用")
            .put("effect","免付").put("statement","试用免付").put("quote","试用免付")));
        var json = JsonNodeFactory.instance;
        var input = json.arrayNode();
        Inputs.append(1,"50",raw,parsed.get("fragments"),json.objectNode(),input);
        var hints = input.at("/0/knowledgeHints");
        assertThat(hints.get(0).asText()).isEqualTo("旧版");
        assertThat(hints.at("/1/condition").asText()).isEqualTo("付款后");
        assertThat(hints.at("/2/exception").asText()).isEqualTo("试用");
        assertThat(hints.at("/2/effect").asText()).isEqualTo("免付");
        assertThat(hints.get(2).has("quote")).isFalse();
        assertThat(points.get(2).has("quote")).isTrue();
    }

    @Test void rejectsUnsupportedOrIncompleteStructures() {
        var point = JsonNodeFactory.instance.objectNode().put("id","M1").put("subject","订单")
            .put("statement","订单需审批").put("quote","需审批");
        for (String type : new String[]{"OTHER","RELATION","RULE","CONDITION","EXCEPTION"}) {
            point.put("type",type);
            assertThatThrownBy(() -> MarkdownKnowledge.validate(point)).isInstanceOf(Store.Problem.class);
        }
        point.put("type","ENTITY").put("effect","需审批");
        assertThatThrownBy(() -> MarkdownKnowledge.validate(point)).isInstanceOf(Store.Problem.class);
        point.put("type","RULE").put("condition"," ");
        assertThatThrownBy(() -> MarkdownKnowledge.validate(point)).isInstanceOf(Store.Problem.class);
    }
}
