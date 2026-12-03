package io.dapr.springboot.workflows.wire;

import io.dapr.springboot.DaprAutoConfiguration;
import io.dapr.springboot.workflows.DaprTestContainersConfig;
import io.dapr.springboot.workflows.TestWorkflowsApplication;
import io.dapr.workflows.client.DaprWorkflowClient;
import io.restassured.RestAssured;
import io.restassured.http.ContentType;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Order;
import org.springframework.beans.factory.annotation.Autowired;
import org.junit.jupiter.api.Test;
import org.skyscreamer.jsonassert.JSONAssert;
import org.skyscreamer.jsonassert.JSONCompareMode;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.TestPropertySource;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static io.restassured.RestAssured.given;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

/*
 * Pins the raw HTTP response bodies, not the Java objects they deserialize to. The expected bodies in
 * src/test/resources/wire-format/ were captured from the app before the Spring Boot 4 / Jackson 3 move
 * (commit e1b3b1f), so they are the contract: null fields are written, dates are epoch milliseconds,
 * and the workflowInstanceId is the only value that changes per run. Key order is ignored.
 *
 * The test starts every workflow once, which changes state shared with the other test classes through the cached
 * Spring context (the in-memory stores and the call counter of the Microcks mock). So it uses its own payment ids,
 * terminates the workflows it starts, and runs last (class order is set in junit-platform.properties).
 *
 * To re-record, run with -Dwire.record.dir=<dir> and copy the files over.
 */
@SpringBootTest(classes = {TestWorkflowsApplication.class, DaprTestContainersConfig.class,
        DaprAutoConfiguration.class},
        webEnvironment = SpringBootTest.WebEnvironment.DEFINED_PORT)
@TestPropertySource(properties = {"tests.dapr.local=true"})
@Order(Integer.MAX_VALUE) // runs last, see the class comment
class HttpWireFormatTests {

  private static final String PAYMENT = "{\"id\":\"wire-1\",\"customer\":\"salaboy\",\"amount\":10}";

  private static final List<String> START_ENDPOINTS = List.of(
          "/versions/start", "/simplehttp/start", "/asynckafka/start", "/asyncpubsub/start",
          "/simpletimer/start", "/compensateonerror/start", "/asynctasks/start", "/fireandforget/start",
          "/suspendresume/start", "/suspendresume/timer/start", "/zoneddatetime/start", "/savestate/start",
          "/terminate/start", "/raisemultievent/start", "/performance/start", "/multiretry/start",
          "/timeoutevent/start");

  private static final Pattern INSTANCE_ID = Pattern.compile("\"workflowInstanceId\"\\s*:\\s*\"([^\"]+)\"");

  @Autowired
  private DaprWorkflowClient daprWorkflowClient;

  private final Map<String, String> bodies = new LinkedHashMap<>();

  @BeforeEach
  void setUp() {
    RestAssured.baseURI = "http://localhost:" + 8080;
    org.testcontainers.Testcontainers.exposeHostPorts(8080);
  }

  private String post(String name, String path, ContentType type, String body) {
    String response = given().contentType(type).body(body)
            .when().post(path)
            .then().statusCode(200).extract().asString();
    bodies.put(name, response);
    return response;
  }

  @Test
  void responseBodiesMatchThePreUpgradeFormat() throws IOException {
    try {
      callEndpointsAndCompare();
    } finally {
      for (String body : bodies.values()) {
        Matcher matcher = INSTANCE_ID.matcher(body);
        if (matcher.find()) {
          try {
            daprWorkflowClient.terminateWorkflow(matcher.group(1), null);
          } catch (RuntimeException e) {
            // The workflow may already have completed.
          }
        }
      }
    }
  }

  private void callEndpointsAndCompare() throws IOException {
    for (String path : START_ENDPOINTS) {
      post("start" + path.replace("/", "_"), path, ContentType.JSON, PAYMENT);
    }
    // Missing fields in the request: customer and amount must be written as null.
    post("start_missing-fields", "/simpletimer/start", ContentType.JSON, "{\"id\":\"wire-2\"}");
    // Dates go in as epoch milliseconds and must come back as epoch milliseconds.
    String withDates = "{\"id\":\"wire-3\",\"customer\":\"salaboy\",\"amount\":10,"
            + "\"updatedAt\":[1700000000000,1700000010000]}";
    post("start_dates", "/suspendresume/start", ContentType.JSON, withDates);
    post("continue_dates", "/suspendresume/continue", ContentType.JSON, withDates);
    // Plain text response.
    post("versions_event", "/versions/event", ContentType.TEXT, "hello");

    String recordDir = System.getProperty("wire.record.dir");
    if (recordDir != null) {
      Files.createDirectories(Path.of(recordDir));
      for (Map.Entry<String, String> e : bodies.entrySet()) {
        Files.writeString(Path.of(recordDir, e.getKey() + ".body"), e.getValue());
      }
      return;
    }

    List<String> failures = new ArrayList<>();
    for (Map.Entry<String, String> e : bodies.entrySet()) {
      String expected = fixture(e.getKey());
      String actual = e.getValue().replaceAll("\"workflowInstanceId\"\\s*:\\s*\"[^\"]+\"",
              "\"workflowInstanceId\":\"<id>\"");
      try {
        if (expected.trim().startsWith("{")) {
          JSONAssert.assertEquals(expected, actual, JSONCompareMode.NON_EXTENSIBLE);
        } else {
          assertEquals(expected, actual);
        }
      } catch (AssertionError | org.json.JSONException ex) {
        failures.add(e.getKey() + ": " + ex.getMessage() + "\n  actual body: " + e.getValue());
      }
    }
    assertEquals(List.of(), failures, "response bodies differ from the pre-upgrade format");
  }

  private static String fixture(String name) throws IOException {
    try (InputStream in = HttpWireFormatTests.class.getResourceAsStream("/wire-format/" + name + ".body")) {
      assertNotNull(in, "missing fixture " + name);
      return new String(in.readAllBytes(), StandardCharsets.UTF_8);
    }
  }
}
