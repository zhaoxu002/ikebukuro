package demo;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.*;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Profile;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Component;
import org.springframework.web.bind.annotation.*;
import java.io.IOException;
import java.util.*;

@SpringBootApplication
public class Application {
    public static void main(String[] args) { SpringApplication.run(Application.class,args); }
}

interface Generator { byte[] generate(JsonNode context) throws IOException; }

@Component
@Profile("demo & !prod")
class FakeGenerator implements Generator {
    public byte[] generate(JsonNode context) throws IOException {
        return new ClassPathResource("fixtures/draft.json").getContentAsByteArray();
    }
}

record Finding(String severity,String code,String path,String message) {}
record Preview(JsonNode model,String turtle,List<Finding> findings) {}

@RestController
@Profile("demo & !prod")
@RequestMapping("/api/demo")
class DemoController {
    private final ObjectMapper json = new ObjectMapper()
        .enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION)
        .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
    private final Generator generator;
    private final JsonNode context;

    DemoController(Generator generator) throws IOException {
        this.generator = generator;
        context = json.readTree(new ClassPathResource("fixtures/context.json").getContentAsByteArray());
    }

    @GetMapping("/context")
    JsonNode context() { return context; }

    @PostMapping("/generate")
    ResponseEntity<?> generate() throws IOException { return preview(generator.generate(context.deepCopy())); }

    @PostMapping("/preview")
    ResponseEntity<?> preview(@RequestBody(required=false) byte[] body) {
        JsonNode draft;
        try {
            draft = json.readTree(body == null ? new byte[0] : body);
            if (draft.isMissingNode()) throw new IOException();
        } catch (IOException e) {
            return error(400,"INVALID_SHAPE","","请提供单个 JSON 对象，字段不可重复");
        }
        try {
            var warnings = new Validation().check(draft,context);
            return ResponseEntity.ok(Codec.roundTrip(draft,warnings));
        } catch (Validation.Invalid e) {
            return error(422,e.code,e.path,e.getMessage());
        }
    }

    @ExceptionHandler(Exception.class)
    ResponseEntity<?> failed() { return error(500,"TTL_BUILD_FAILED","","无法构建或复核 Turtle"); }

    private ResponseEntity<?> error(int status,String code,String path,String message) {
        return ResponseEntity.status(status).body(Map.of("findings",List.of(new Finding("ERROR",code,path,message))));
    }
}
