# Multi App Example

This example shows two dapr-enabled applications that can be started locally and connect using shared infrastructure. 

Application A uses Dapr workflow to orchestrate application logic, including producing Kafka Messages that will be consumed by Application B. 

Application B consumes Kafka Messages produced by Application A and raise events for workflow instances.

## Running the apps

You need Java 21 or newer and Docker. Each app includes the Maven Wrapper (`./mvnw`).

```
cd producer-app/
./mvnw -Dspring-boot.run.arguments="--reuse=true" spring-boot:test-run
```

```
cd consumer-app/
./mvnw -Dspring-boot.run.arguments="--reuse=true" spring-boot:test-run
```

Start `producer-app` first, then `consumer-app`. With `--reuse=true` both apps use the same Kafka container, which is how the message gets from one to the other.

Start a workflow in the producer app:

```
curl -X POST localhost:8080/start -H 'Content-Type: application/json' -d '{"id":"1","content":"hello"}'
```

The consumer app receives the Kafka message, which you can see at `http://localhost:8081/events`. Its `PayloadModified` event for the producer's workflow does not reach the workflow: the consumer's Dapr sidecar can't find the workflow instance, which belongs to the producer app, and keeps retrying. This is also how it behaved on Dapr 1.15.4. The producer's `POST /payload/modified` endpoint raises the same event from inside the producer app and does complete the workflow.
