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

package io.dapr.springboot.workflows;

import io.dapr.testcontainers.*;
import io.github.microcks.testcontainers.MicrocksContainersEnsemble;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.core.env.Environment;
import org.springframework.test.context.DynamicPropertyRegistrar;
import org.testcontainers.DockerClientFactory;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.Network;
import org.testcontainers.kafka.ConfluentKafkaContainer;
import org.testcontainers.utility.DockerImageName;

import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

@TestConfiguration()
public class DaprTestContainersConfig {

  // Dapr runtime image tag. CI passes DAPR_IMAGE_TAG; the default is the version in the README.
  private static final String DAPR_TAG = System.getenv().getOrDefault("DAPR_IMAGE_TAG", "1.19.2");

  // Bumped by hand: Dependabot does not see image tags in Java code.
  private static final String KAFKA_IMAGE = "confluentinc/cp-kafka:7.5.0";
  private static final String ZIPKIN_IMAGE = "openzipkin/zipkin:3.5.1";
  private static final String MICROCKS_IMAGE = "quay.io/microcks/microcks-uber:1.11.2";

  @Bean
  public Network getDaprNetwork(Environment env) {
    boolean reuse = env.getProperty("reuse", Boolean.class, false);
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
  ConfluentKafkaContainer kafkaContainer(Network network) {
    ConfluentKafkaContainer kafkaContainer = new ConfluentKafkaContainer(DockerImageName.parse(KAFKA_IMAGE))
            .withNetwork(network)
            .withNetworkAliases("kafka")
            .withListener("kafka:19092");
    return kafkaContainer;
  }

  @Bean
  @ConditionalOnProperty(prefix = "tests", name = "dapr.local", havingValue = "true")
  GenericContainer zipkinContainer(Network network) {
    GenericContainer zipkinContainer = new GenericContainer(DockerImageName.parse(ZIPKIN_IMAGE))
            .withNetwork(network)
            .withExposedPorts(9411)
            .withNetworkAliases("zipkin");

    return zipkinContainer;
  }



  @Bean
  MicrocksContainersEnsemble microcksEnsemble(Network network) {
    DockerImageName myImage = DockerImageName.parse(MICROCKS_IMAGE);
    MicrocksContainersEnsemble ensemble = new MicrocksContainersEnsemble(network, myImage)
            .withAccessToHost(true)   // We need this to access our webapp while it runs
            .withMainArtifacts("third-parties/remote-http-service.yaml");
    return ensemble;
  }

  @Bean
  public DynamicPropertyRegistrar endpointsProperties(MicrocksContainersEnsemble ensemble) {
    // We need to replace the default endpoints with those provided by Microcks.
    return (properties) -> {
      properties.add("application.validation-base-url", () -> ensemble.getMicrocksContainer()
              .getRestMockEndpoint("API Payment Validator", "1.0.0"));
    };
  }


  @Bean
  @ServiceConnection
  @ConditionalOnProperty(prefix = "tests", name = "dapr.local", havingValue = "true")
  public DaprContainer daprContainer(Network daprNetwork, ConfluentKafkaContainer kafkaContainer,
                                     GenericContainer zipkinContainer) {

    Map<String, String> kafkaProperties = new HashMap<>();
    kafkaProperties.put("brokers", "kafka:19092");
    kafkaProperties.put("authType", "none");


//    * If you want to use custom images you can do so like this:
//    DockerImageName myDaprImage = DockerImageName.parse("salaboy/daprd:1.15.4")
//            .asCompatibleSubstituteFor("daprio/daprd:1.15.4");
//    DockerImageName myDaprPlacementImage = DockerImageName.parse("salaboy/placement:1.15.4")
//            .asCompatibleSubstituteFor("daprio/placement:1.15.4");
//    DockerImageName myDaprSchedulerImage = DockerImageName.parse("salaboy/scheduler:1.15.4")
//            .asCompatibleSubstituteFor("daprio/scheduler:1.15.4");


    DockerImageName myDaprImage = DockerImageName.parse("daprio/daprd:" + DAPR_TAG)
            .asCompatibleSubstituteFor(DaprContainerConstants.DAPR_RUNTIME_IMAGE_TAG);
    return new DaprContainer(myDaprImage)
            .withAppName("workflows")
            .withNetwork(daprNetwork)
            .withPlacementImage(DockerImageName.parse("daprio/placement:" + DAPR_TAG)
                    .asCompatibleSubstituteFor(DaprContainerConstants.DAPR_PLACEMENT_IMAGE_TAG))
            .withSchedulerImage(DockerImageName.parse("daprio/scheduler:" + DAPR_TAG)
                    .asCompatibleSubstituteFor(DaprContainerConstants.DAPR_SCHEDULER_IMAGE_TAG))
            .withComponent(new Component("kvstore", "state.in-memory", "v1",
                    Collections.singletonMap("actorStateStore", "true")))
            .withComponent(new Component("pubsub", "pubsub.kafka", "v1", kafkaProperties))
            .withConfiguration(new Configuration("daprConfig",
                    new TracingConfigurationSettings("1", true, null,
                            new ZipkinTracingConfigurationSettings("http://zipkin:9411/api/v2/spans")), null))
            .withSubscription(new Subscription("app", "pubsub", "pubsubTopic", "/asyncpubsub/continue"))
//  Uncomment if you want to troubleshoot Dapr related problems
//            .withDaprLogLevel(DaprLogLevel.DEBUG)
//            .withLogConsumer(outputFrame -> System.out.println(outputFrame.getUtf8String()))
            .withAppPort(8080)
            .withAppHealthCheckPath("/actuator/health")
            .withAppChannelAddress("host.testcontainers.internal")
            .dependsOn(kafkaContainer)
            .dependsOn(zipkinContainer);
  }


}
