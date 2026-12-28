package demo;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.*;
import demo.sources.parser.MarkdownParser;
import java.util.*;
import org.junit.jupiter.api.Test;

import static demo.Store.parseJson;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class ExtractionTest {
    private static final String ONE="""
        {"id":"M1","type":"RULE","subject":"订单","effect":"需审批","statement":"订单需审批","quote":"订单需审批"}
        """;
    private static final String TEXT="# 采购📎\r\n订单需审批。\r\n# 例外\r\n加急免审。";
    private final Inputs inputs=mock(Inputs.class);
    private final DeepSeek client=mock(DeepSeek.class);
    private final List<JsonNode> calls=new ArrayList<>();

    private ObjectNode extract(String raw,JsonNode prior,String... replies) {
        var parsed=MarkdownParser.parse(raw);
        when(inputs.extractionBytes(any())).thenReturn(24000);
        when(inputs.extractionRequest(any(),any())).thenAnswer(inv->inv.getArgument(1));
        var queue=new ArrayDeque<>(List.of(replies));
        when(client.call(any())).thenAnswer(inv->{
            calls.add(inv.getArgument(0));
            var result=JsonNodeFactory.instance.objectNode();
            var reply=queue.remove();
            result.putArray("choices").addObject().put("finish_reason",reply.equals("length")?"length":"stop")
                .putObject("message").put("content",reply);
            return result;
        });
        new MarkdownKnowledge(inputs,client).enrich(raw,parsed,prior);
        assertTrue(queue.isEmpty());
        return parsed;
    }

    private static String points(String rows) { return "{\"points\":["+rows+"]}"; }

    @Test void retriesOnlyMissingChapterAndReportsExactOffsets() {
        var p=extract(TEXT,null,points(ONE),points(""));
        assertEquals(1,calls.get(1).get("sections").size());
        assertEquals("M2",calls.get(1).at("/sections/0/id").asText());
        assertEquals("MATCHED",p.at("/fragments/0/units/0/state").asText());
        JsonNode u=p.at("/fragments/1/units/0");
        assertEquals("UNPROCESSED",u.get("state").asText());
        assertEquals("加急免审。",SourceUnits.text(TEXT,u));
        assertEquals(4,u.at("/span/startLine").asInt());
        assertEquals("SOURCE_GAP",p.at("/issues/0/code").asText());
    }

    @Test void isolatesBadQuoteAndDeduplicatesRetry() {
        String rows=ONE+","+ONE.replace("订单需审批","虚构");
        var p=extract("订单需审批。",null,points(rows),points(rows));
        assertEquals(1,p.at("/fragments/0/knowledge").size());
        assertEquals("POINT_REJECTED",p.at("/issues/0/code").asText());
    }

    @Test void truncatedBatchDoesNotEraseEarlierSuccess() {
        var p=extract("订单需审批。"+"文".repeat(8200),null,points(ONE),"length","length");
        assertEquals(3,calls.size());
        assertEquals(calls.get(1).get("sections"),calls.get(2).get("sections"));
        assertTrue(calls.get(1).at("/sections/0/previousContext").isTextual());
        assertEquals("BATCH_FAILED",p.at("/issues/0/code").asText());
        assertEquals(1,p.at("/fragments/0/knowledge").size());
    }

    @Test void rejectsAlteredModalityAndHiddenSection() {
        String wrong=points(ONE.replace("订单需审批","订单必须审批").replace("\"quote\":\"订单必须审批\"","\"quote\":\"订单可审批\""));
        assertThrows(Store.Problem.class,()->extract("订单可审批。\n# 私密\npassword: secret",null,wrong,wrong));
        for (var c:calls) assertFalse(c.toString().contains("secret"));
    }

    @Test void tableFallbackAndOmittedException() {
        String raw="|活动|要求|\n|---|---|\n|下单|订单需审批。紧急订单免审。|";
        var p=extract(raw,null,points(""),points(""));
        assertEquals(2,p.at("/fragments/0/knowledge").size());
        assertEquals("TABLE",p.at("/fragments/0/knowledge/1/origin").asText());
        var whole=points(ONE.replace("\"quote\":\"订单需审批\"","\"quote\":\"|下单|订单需审批。紧急订单免审。|\""));
        var second=new ExtractionTest().extract(raw,null,whole);
        assertEquals("PARTIAL",second.at("/fragments/0/units/0/state").asText());
        assertTrue(second.at("/fragments/0/units/0/reason").asText().contains("限定词"));
    }

    @Test void unchangedSectionReusesFactsButRecomputesPositions() {
        String old="# 采购📎\r\n订单需审批。\r\n";
        var prior=JsonNodeFactory.instance.objectNode().put("rawContent",old);
        prior.set("parsedContent",extract(old,null,points(ONE)));
        var next=new ExtractionTest();
        String text="# 其他\n订单需审批。\n"+old;
        var result=next.extract(text,prior,points(ONE));
        assertEquals(1,next.calls.getFirst().path("sections").size());
        assertTrue(result.at("/fragments/1/reused").asBoolean());
        assertEquals(4,result.at("/fragments/1/units/0/span/startLine").asInt());
    }

    @Test void splitEscapedUnicodeAndEnforceCallLimitBeforeSending() {
        String text="🚚\"\\\r\n".repeat(1800);
        var plan=new ExtractionBatches(5000);
        plan.add((ObjectNode)MarkdownParser.parse(text).at("/fragments/0"),text);
        var chunks=plan.finish();
        assertTrue(chunks.size()>1);
        var actual=new StringBuilder();
        for (var batch:chunks) {
            String part=batch.getFirst().text();
            assertFalse(Character.isLowSurrogate(part.charAt(0)));
            assertFalse(part.endsWith("\r"));
            actual.append(part);
        }
        assertEquals(text,actual.toString());
        var ex=assertThrows(Store.Problem.class,()->extract("x".repeat(900000),null));
        assertEquals("CONTEXT_LIMIT",ex.finding.code());
        assertTrue(calls.isEmpty());
    }

    @Test void repeatedQuoteAndJustifiedSkipAreDistinct() {
        var p=extract("订单需审批。\n订单需审批。\n说明文字。",null,
            "{\"points\":["+ONE+"],\"skipped\":[{\"id\":\"M1\",\"quote\":\"说明文字。\",\"reason\":\"引言\"}]}");
        assertEquals("AMBIGUOUS",p.at("/fragments/0/units/0/state").asText());
        assertEquals("NO_FACT",p.at("/fragments/0/units/2/state").asText());
    }

    @Test void preservesLongTableHeadersAndRejectsNumericSubstrings() {
        String text="|名称|金额|\n|---|---|\n"+"|订单|1000元|\n".repeat(500);
        var plan=new ExtractionBatches(2000);
        plan.add((ObjectNode)MarkdownParser.parse(text).at("/fragments/0"),text);
        var batches=plan.finish();
        assertTrue(batches.get(1).getFirst().request().get("tableHeader").asText().startsWith("|名称|金额|"));
        var t=parseJson("""
            {"value":"100","op":"GT","unit":"元"}
            """);
        for (String invalid:List.of("超过1000元","超过100.5元","超过100万元","低于100元","不超过100元","至少100元","金额≥100元"))
            assertFalse(MarkdownKnowledge.matchesThreshold(invalid,t),invalid);
        assertTrue(MarkdownKnowledge.matchesThreshold("超过100元",t));
    }

    @Test void outputCanReach100kAndAdaptsWithoutTruncatingInput() throws Exception {
        var inputs=new Inputs(null,null,null,"mock",131072,100000);
        var data=(ObjectNode)parseJson("{}");
        assertEquals(100000,inputs.extractionRequest("prompt",data).at("/payload/max_tokens").asInt());
        data.put("text","x".repeat(80000));
        var req=inputs.extractionRequest("prompt",data);
        assertTrue(inputs.budget((ObjectNode)req.get("payload")).path("fits").asBoolean());
        assertTrue(req.at("/payload/max_tokens").asInt()<52000);
        assertEquals(data,parseJson(req.at("/payload/messages/1/content").asText()));
        data.put("text","x".repeat(124000));
        assertThrows(Store.Problem.class,()->inputs.extractionRequest("prompt",data));
    }
}
