// SPDX-License-Identifier: MIT

package ai.jev.resilience.provider;

import ai.jev.resilience.detector.SemanticContext;
import ai.jev.resilience.detector.SemanticFailureDetector;
import ai.jev.resilience.detector.SemanticVerdict;
import com.fasterxml.jackson.core.JsonPointer;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.databind.node.TextNode;
import org.springframework.http.MediaType;
import org.springframework.util.StringUtils;
import org.springframework.web.reactive.function.client.ClientResponse;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.core.publisher.Mono;

import java.net.URI;
import java.util.Map;

/** Sends a mapped JSON POST and extracts the verdict with JSON Pointers. */
public class CustomHttpDetector implements SemanticFailureDetector {
    private final WebClient client;
    private final URI endpoint;
    private final JsonNode requestTemplate;
    private final JsonPointer scorePointer;
    private final JsonPointer failurePointer;
    private final JsonPointer reasonPointer;

    public CustomHttpDetector(WebClient.Builder builder, URI endpoint, String apiKey,
                              String apiKeyHeader, String apiKeyPrefix, JsonNode requestTemplate,
                              String scorePointer, String failurePointer, String reasonPointer) {
        WebClient.Builder configured = builder.clone().defaultHeaders(headers -> headers.clear())
                .defaultCookies(Map::clear);
        if (StringUtils.hasText(apiKey)) {
            configured.defaultHeaders(headers -> headers.set(apiKeyHeader, apiKeyPrefix + apiKey));
        }
        this.client = configured.build();
        this.endpoint = endpoint;
        this.requestTemplate = requestTemplate.deepCopy();
        this.scorePointer = pointer("score-pointer", scorePointer);
        this.failurePointer = failurePointer == null ? null : pointer("failure-pointer", failurePointer);
        this.reasonPointer = reasonPointer == null ? null : pointer("reason-pointer", reasonPointer);
    }

    /**
     * Compiles one configured pointer. On bad syntax the error names the property but not the
     * value, which may be part of a private mapping, so Jackson's exception is not kept as cause.
     */
    private static JsonPointer pointer(String property, String value) {
        try {
            return JsonPointer.compile(value);
        } catch (IllegalArgumentException invalid) {
            throw new IllegalArgumentException("resilience.semantic.providers.custom." + property
                    + " is not a valid JSON Pointer; it must start with '/',"
                    + " for example /classification/score");
        }
    }

    @Override
    public Mono<SemanticVerdict> evaluate(String responseBody, SemanticContext context) {
        return client.post()
                .uri(endpoint)
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(bind(requestTemplate.deepCopy(), responseBody, context))
                .retrieve()
                .onStatus(status -> !status.is2xxSuccessful(), ClientResponse::createException)
                .bodyToMono(JsonNode.class)
                .map(response -> HttpVerdictReader.read(response.at(scorePointer),
                        failurePointer == null ? null : response.at(failurePointer),
                        reasonPointer == null ? null : response.at(reasonPointer)));
    }

    private static JsonNode bind(JsonNode node, String body, SemanticContext context) {
        if (node instanceof ObjectNode object) {
            object.fields().forEachRemaining(field -> field.setValue(bind(field.getValue(), body, context)));
        } else if (node instanceof ArrayNode array) {
            for (int index = 0; index < array.size(); index++) {
                array.set(index, bind(array.get(index), body, context));
            }
        } else if (node.isTextual()) {
            return switch (node.textValue()) {
                case "{{responseBody}}" -> TextNode.valueOf(body);
                case "{{operation}}" -> TextNode.valueOf(context.operation());
                default -> node;
            };
        }
        return node;
    }
}
