package demo;

import static demo.Store.*;
import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.net.http.*;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;

@Component
@Profile("p1")
class DeepSeek {
    private final String key;
    private final URI endpoint;
    private final HttpClient http;
    private final int timeout;

    DeepSeek(@Value("${DEEPSEEK_API_KEY:}") String apiKey,
             @Value("${DEEPSEEK_BASE_URL:https://api.deepseek.com}") String base,
             @Value("${DEEPSEEK_CONNECT_SECONDS:10}") int connect,
             @Value("${DEEPSEEK_TIMEOUT_SECONDS:180}") int timeout) {
        this.key=apiKey.strip();
        this.timeout=timeout;
        URI uri;
        try { uri=URI.create(base.strip().replaceAll("/+$","")+"/chat/completions"); }
        catch (IllegalArgumentException e) { uri=null; }
        endpoint=uri;
        http=HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(connect))
            .version(HttpClient.Version.HTTP_1_1).followRedirects(HttpClient.Redirect.NEVER).build();
    }

    void check(JsonNode snapshot) {
        if (key.isBlank() || snapshot.at("/payload/model").asText().isBlank())
            throw fail(422,"MODEL_NOT_CONFIGURED","","请在后端配置 DEEPSEEK_API_KEY 和有效的模型名，再重启服务");
        if (endpoint==null || endpoint.getHost()==null || endpoint.getUserInfo()!=null
            || endpoint.getQuery()!=null || endpoint.getFragment()!=null ||
            !("https".equals(endpoint.getScheme()) || ("http".equals(endpoint.getScheme()) &&
                Set.of("127.0.0.1","localhost","[::1]").contains(endpoint.getHost()))))
            throw fail(422,"MODEL_NOT_CONFIGURED","","模型地址须使用 HTTPS，本地测试可用回环地址");
    }

    JsonNode call(JsonNode snapshot) {
        check(snapshot);
        var request=HttpRequest.newBuilder(endpoint).timeout(Duration.ofSeconds(timeout))
            .header("Authorization","Bearer "+key).header("Content-Type","application/json")
            .POST(HttpRequest.BodyPublishers.ofString(snapshot.get("payload").toString())).build();
        var pending=http.sendAsync(request,HttpResponse.BodyHandlers.ofString(java.nio.charset.StandardCharsets.UTF_8));
        HttpResponse<String> response;
        try {
            response=pending.get(timeout,TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            pending.cancel(true);
            Thread.currentThread().interrupt();
            throw fail(502,"MODEL_INTERRUPTED","","模型请求被中断");
        } catch (ExecutionException | TimeoutException e) {
            pending.cancel(true);
            if (e instanceof TimeoutException || e.getCause() instanceof HttpTimeoutException)
                throw fail(504,"MODEL_TIMEOUT","","模型请求超时，请确认用量后再重试");
            throw fail(502,"MODEL_UPSTREAM","","无法连接模型服务");
        }
        if (response.statusCode()==429) throw fail(429,"MODEL_RATE_LIMITED","","模型服务限流，请稍后重试");
        if (response.statusCode()!=200) throw fail(502,"MODEL_UPSTREAM","","模型请求失败，HTTP "+response.statusCode());
        try { return parseJson(response.body()); }
        catch (IllegalStateException e) { throw fail(502,"MODEL_UPSTREAM","","模型响应无法解析"); }
    }

    static JsonNode content(JsonNode response) {
        var choice=response.at("/choices/0");
        String finish=choice.path("finish_reason").asText();
        if (finish.equals("length")) throw fail(422,"OUTPUT_TRUNCATED","","输出达到长度上限，请精简建模范围");
        if (!finish.equals("stop")) throw fail(422,"MODEL_INTERRUPTED","","模型未正常完成");
        String text=choice.at("/message/content").asText("");
        if (text.isBlank()) throw fail(422,"MODEL_EMPTY","","模型未返回内容");
        try { return parseJson(text); }
        catch (IllegalStateException e) { throw invalid(""); }
    }
}
