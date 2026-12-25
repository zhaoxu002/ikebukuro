package demo;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.List;

record Preview(JsonNode model,String turtle,List<Finding> findings) {}
