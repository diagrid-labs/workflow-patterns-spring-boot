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

import com.redis.testcontainers.RedisContainer;
import io.dapr.testcontainers.Component;
import io.dapr.testcontainers.DaprContainer;
import io.dapr.testcontainers.DaprContainerConstants;
import io.dapr.testcontainers.DaprLogLevel;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.core.env.Environment;
import org.testcontainers.DockerClientFactory;
import org.testcontainers.containers.Network;
import org.testcontainers.kafka.KafkaContainer;
import org.testcontainers.utility.DockerImageName;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

@TestConfiguration(proxyBeanMethods = false)
public class DaprTestContainersConfig {

  // Dapr runtime image tag. CI passes DAPR_IMAGE_TAG; the default is the version in the README.
  private static final String DAPR_TAG = System.getenv().getOrDefault("DAPR_IMAGE_TAG", "1.19.2");

  // Bumped by hand: Dependabot does not see image tags in Java code.
  private static final String KAFKA_IMAGE = "apache/kafka-native:4.0.0";
  private static final String REDIS_IMAGE = "redis:7.4.2";

  @Bean
  public Network getDaprNetwork(Environment env) {
    boolean reuse = env.getProperty("reuse", Boolean.class, false);
    System.out.println("REUSE NETWORK: " + reuse);
    if (reuse) {
      Network defaultDaprNetwork = new Network() {
        @Override
        public String getId() {
          return "dapr-network";
        }

        @Override
        public void close() {

        }
      };

      List<com.github.dockerjava.api.model.Network> networks = DockerClientFactory.instance().client().listNetworksCmd()
          .withNameFilter("dapr-network").exec();
      if (networks.isEmpty()) {
        Network.builder().createNetworkCmdModifier(cmd -> cmd.withName("dapr-network")).build().getId();
        return defaultDaprNetwork;
      } else {
        return defaultDaprNetwork;
      }
    } else {
      return Network.newNetwork();
    }
  }

  @Bean
  @ServiceConnection
  org.testcontainers.kafka.KafkaContainer kafkaContainer(Environment env, Network network) {
    boolean reuse = env.getProperty("reuse", Boolean.class, false);
    System.out.println("REUSE KAFKA: " + reuse);
    return new KafkaContainer(DockerImageName.parse(KAFKA_IMAGE))
            .withNetwork(network)
            .withNetworkAliases("kafka")
            .withReuse(reuse);
    //.withListener(() -> "kafka:19092");
  }

  // No @ServiceConnection: Spring Boot 4 only offers Redis connection details when its Redis support is on the
  // classpath. The app does not use Redis itself, the container is only the Dapr state store.
  @Bean
  RedisContainer redisContainer(Environment env, Network network) {
    boolean reuse = env.getProperty("reuse", Boolean.class, false);
    System.out.println("REUSE REDIS: " + reuse);
    RedisContainer redisContainer = new RedisContainer(DockerImageName.parse(REDIS_IMAGE))
            .withNetwork(network)
            .withExposedPorts(6379)
            .withNetworkAliases("redis")
            .withReuse(reuse);
    return redisContainer;
  }

  @Bean
  @ServiceConnection
  // The Kafka container is a parameter so it is created before the Dapr container. Created later, it picks up
  // the host.testcontainers.internal entry, gets another reuse hash than the producer's Kafka container and the
  // two apps stop sharing one broker when started with --reuse=true.
  public DaprContainer daprContainer(Network daprNetwork, KafkaContainer kafkaContainer,
                                     RedisContainer redisContainer, Environment env) {
    boolean reuse = env.getProperty("reuse", Boolean.class, false);
    System.out.println("REUSE DAPR CP: " + reuse);
    Map<String, String> redisProperties = new HashMap<>();
    redisProperties.put("redisHost", "redis:6379");
    redisProperties.put("redisPassword", "");
    redisProperties.put("actorStateStore", "true");

    return new DaprContainer(DockerImageName.parse("daprio/daprd:" + DAPR_TAG)
                    .asCompatibleSubstituteFor(DaprContainerConstants.DAPR_RUNTIME_IMAGE_TAG))
            .withPlacementImage(DockerImageName.parse("daprio/placement:" + DAPR_TAG)
                    .asCompatibleSubstituteFor(DaprContainerConstants.DAPR_PLACEMENT_IMAGE_TAG))
            .withSchedulerImage(DockerImageName.parse("daprio/scheduler:" + DAPR_TAG)
                    .asCompatibleSubstituteFor(DaprContainerConstants.DAPR_SCHEDULER_IMAGE_TAG))
        .withAppName("consumer-app")
        .withNetwork(daprNetwork)
            .withComponent(new Component("kvstore", "state.redis", "v1",
                    redisProperties))
        .withDaprLogLevel(DaprLogLevel.INFO)
        .withLogConsumer(outputFrame -> System.out.println(outputFrame.getUtf8String()))
        .withAppPort(8081)
            .withAppChannelAddress("host.testcontainers.internal")
        .withReusablePlacement(reuse)
            .withReusableScheduler(reuse)
        .withAppHealthCheckPath("/actuator/health")
            .dependsOn(redisContainer);
  }

}
