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

package io.dapr.springboot.examples.producer;

import io.dapr.client.DaprClient;
import io.dapr.springboot.DaprAutoConfiguration;
import io.dapr.springboot.examples.Payload;
import io.dapr.springboot.examples.producer.workflow.PayloadProcessingWorkflow;
import io.dapr.springboot.examples.producer.workflow.ProduceMessageActivity;
import io.dapr.testcontainers.DaprContainer;
import io.dapr.workflows.client.DaprWorkflowClient;
import io.dapr.workflows.client.WorkflowInstanceStatus;
import io.dapr.workflows.client.WorkflowRuntimeStatus;
import io.restassured.RestAssured;
import io.restassured.http.ContentType;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import java.time.Duration;

import static io.restassured.RestAssured.given;
import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;


@SpringBootTest(classes = {TestProducerApplication.class, DaprTestContainersConfig.class,
        DaprAutoConfiguration.class, PayloadProcessingWorkflow.class,
        ProduceMessageActivity.class, PayloadStore.class},
        webEnvironment = SpringBootTest.WebEnvironment.DEFINED_PORT)
class ProducerAppTests {


  @Autowired
  private PayloadStore customerStore;

  @Autowired
  private DaprClient daprClient;


  @Autowired
  private DaprWorkflowClient daprWorkflowClient;

  @Autowired
  private DaprContainer daprContainer;


  @BeforeEach
  void setUp() {
    RestAssured.baseURI = "http://localhost:" + 8080;
    org.testcontainers.Testcontainers.exposeHostPorts(8080);


  }


  @Test
  void testPayloadProcessingWorkflow() {

    Payload testContent = new Payload("123", "test content");
    String body = given().contentType(ContentType.JSON)
            .body(testContent)
            .when()
            .post("/start")
            .then()
            .statusCode(200)
            .extract().asString();

    // The response is plain text, exactly as before the Spring Boot 4 move.
    assertEquals("New Workflow Instance created for Payload: Payload{workflowId='null', content='test content'}",
            body);

    // The workflow ran its activity, which sends the payload to Kafka and marks it as sent.
    await().atMost(Duration.ofSeconds(20)).until(() -> {
      Payload stored = customerStore.getPayloadById("123");
      return stored != null && stored.isSentToKafka() && stored.getWorkflowId() != null;
    });
    String workflowId = customerStore.getPayloadById("123").getWorkflowId();
    assertNotNull(workflowId);

    // It now waits for the consumer app. Raise the event the consumer would raise: the workflow must complete.
    WorkflowInstanceStatus waiting = daprWorkflowClient.getInstanceState(workflowId, false);
    assertNotNull(waiting);
    assertEquals(WorkflowRuntimeStatus.RUNNING, waiting.getRuntimeStatus());

    Payload modified = new Payload("123", "MODIFIED PAYLOAD");
    modified.setWorkflowId(workflowId);
    String accepted = given().contentType(ContentType.JSON)
            .body(modified)
            .when()
            .post("/payload/modified")
            .then()
            .statusCode(200)
            .extract().asString();
    assertEquals("Payload modified accepted", accepted);

    await().atMost(Duration.ofSeconds(20)).until(() -> {
      WorkflowInstanceStatus status = daprWorkflowClient.getInstanceState(workflowId, false);
      return status != null && status.getRuntimeStatus() == WorkflowRuntimeStatus.COMPLETED;
    });
    assertTrue(customerStore.getPayloadById("123").isSentToKafka());
  }

}
