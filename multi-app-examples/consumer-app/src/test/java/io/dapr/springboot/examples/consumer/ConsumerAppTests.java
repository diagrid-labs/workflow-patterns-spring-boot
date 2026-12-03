/*
 * Copyright 2025 The Dapr Authors
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *     http://www.apache.org/licenses/LICENSE-2.0
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
limitations under the License.
*/

package io.dapr.springboot.examples.consumer;

import io.dapr.client.DaprClient;
import io.dapr.springboot.DaprAutoConfiguration;
import io.dapr.springboot.examples.Payload;
import io.dapr.testcontainers.DaprContainer;
import io.restassured.RestAssured;
import io.restassured.http.ContentType;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.kafka.core.KafkaTemplate;
import org.testcontainers.containers.wait.strategy.Wait;

import java.io.IOException;
import java.time.Duration;

import static io.restassured.RestAssured.given;
import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;


@SpringBootTest(classes = {TestConsumerApplication.class, DaprTestContainersConfig.class,
         DaprAutoConfiguration.class},
        webEnvironment = SpringBootTest.WebEnvironment.DEFINED_PORT)
class ConsumerAppTests {



  @Autowired
  private SubscriberRestController subscriberRestController;

  @Autowired
  private KafkaTemplate<String, Object> kafkaTemplate;

  @Autowired
  private DaprClient daprClient;

  @Autowired
  private DaprContainer daprContainer;

  @BeforeAll
  public static void setup() {
    org.testcontainers.Testcontainers.exposeHostPorts(8081);
  }

  @BeforeEach
  void setUp() {
    RestAssured.baseURI = "http://localhost:" + 8081;
  }


  @Test
  void testMessageConsumer() throws InterruptedException, IOException {

    given().contentType(ContentType.JSON)
            .when()
            .get("/events")
            .then()
            .statusCode(200);

  }

  /*
   * Sends a JSON message to the topic the app listens on, the way the producer app does, and checks that the
   * @KafkaListener received it as a Payload and changed it. The consumer starts at the latest offset, so the
   * message is sent again until the listener has joined its group.
   * The listener then raises an event for a workflow instance that does not exist, which only logs an error.
   */
  @Test
  void testKafkaMessageReachesTheListener() {
    Payload payload = new Payload("kafka-1", "original content");
    payload.setWorkflowId("no-such-workflow");

    await().atMost(Duration.ofSeconds(60)).pollInterval(Duration.ofSeconds(1)).until(() -> {
      kafkaTemplate.send("topic", payload).get();
      return given().when().get("/events").then().statusCode(200).extract()
              .jsonPath().getList("id").contains("kafka-1");
    });

    String content = given().when().get("/events").then().statusCode(200).extract()
            .jsonPath().getString("find { it.id == 'kafka-1' }.content");
    assertEquals("MODIFIED PAYLOAD", content);
    assertTrue(given().when().get("/events").then().extract().asString().contains("\"workflowId\":\"no-such-workflow\""));
  }

}
