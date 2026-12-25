package demo;

import com.fasterxml.jackson.databind.JsonNode;
import java.io.IOException;

interface Generator { byte[] generate(JsonNode context) throws IOException; }
