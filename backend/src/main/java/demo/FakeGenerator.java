package demo;

import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.context.annotation.Profile;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;
import java.io.IOException;

@Component
@Profile("demo & !prod")
class FakeGenerator implements Generator {
    public byte[] generate(JsonNode context) throws IOException {
        return new ClassPathResource("fixtures/draft.json").getContentAsByteArray();
    }
}
