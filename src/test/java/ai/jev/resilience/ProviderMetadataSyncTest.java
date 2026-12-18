// SPDX-License-Identifier: MIT

package ai.jev.resilience;

import ai.jev.resilience.spi.SemanticDetectorProvider;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.io.Resource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** Verifies IDE metadata hints for {@code resilience.semantic.provider} stay in sync with registered beans. */
class ProviderMetadataSyncTest {
    private static final String METADATA_LOCATION = "classpath*:META-INF/spring-configuration-metadata.json";
    private static final String PROVIDER_PROPERTY = "resilience.semantic.provider";

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withUserConfiguration(TestApp.class)
            .withPropertyValues("resilience.semantic.provider=mock");

    @Test
    void providerMetadataHintsMatchRegisteredProviderBeans() {
        runner.run(context -> {
            assertThat(context).hasNotFailed();

            List<String> registeredIds = context.getBeansOfType(SemanticDetectorProvider.class)
                    .values()
                    .stream()
                    .map(SemanticDetectorProvider::id)
                    .toList();

            assertThat(registeredIds).isNotEmpty().doesNotHaveDuplicates();

            ObjectMapper mapper = context.getBean(ObjectMapper.class);
            JsonNode providerHint = loadProviderHint(mapper);

            List<String> suggestedIds = new ArrayList<>();
            for (JsonNode valueNode : providerHint.path("values")) {
                suggestedIds.add(valueNode.path("value").asText());
            }

            List<String> valueProviders = new ArrayList<>();
            for (JsonNode providerNode : providerHint.path("providers")) {
                valueProviders.add(providerNode.path("name").asText());
            }

            assertThat(suggestedIds)
                    .doesNotHaveDuplicates()
                    .containsExactlyInAnyOrderElementsOf(registeredIds);
            assertThat(valueProviders).contains("any");
        });
    }

    private static JsonNode loadProviderHint(ObjectMapper mapper) throws IOException {
        PathMatchingResourcePatternResolver resolver = new PathMatchingResourcePatternResolver();
        Resource[] resources = resolver.getResources(METADATA_LOCATION);
        List<JsonNode> matches = new ArrayList<>();

        for (Resource resource : resources) {
            try (InputStream stream = resource.getInputStream()) {
                JsonNode root = mapper.readTree(stream);
                for (JsonNode hint : root.path("hints")) {
                    if (PROVIDER_PROPERTY.equals(hint.path("name").asText())) {
                        matches.add(hint);
                    }
                }
            }
        }

        assertThat(matches)
                .as("hint entry for %s across %s", PROVIDER_PROPERTY, METADATA_LOCATION)
                .hasSize(1);
        return matches.get(0);
    }

    @Configuration(proxyBeanMethods = false)
    @EnableAutoConfiguration
    static class TestApp {
    }
}
