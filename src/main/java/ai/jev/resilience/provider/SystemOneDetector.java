// SPDX-License-Identifier: MIT

package ai.jev.resilience.provider;

import ai.jev.resilience.detector.SemanticContext;
import ai.jev.resilience.detector.SemanticFailureDetector;
import ai.jev.resilience.detector.SemanticVerdict;
import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.http.MediaType;
import org.springframework.web.reactive.function.client.ClientResponse;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.core.publisher.Mono;

import java.util.HashMap;
import java.util.Map;
import java.util.function.UnaryOperator;

/** Reads the probability of yes from one named System One Noul answer. */
public final class SystemOneDetector implements SemanticFailureDetector {
    public static final String DEFAULT_QUESTION = "is_silent_failure";
    public static final String DEFAULT_INSTRUCTIONS =
            "Does this payload represent a silent failure, a maintenance window, or an error state disguised as a success?";

    private final WebClient client;
    private final String path;
    private final String model;
    private final String question;
    private final Map<String, Map<String, String>> questions;
    private final UnaryOperator<JsonNode> unwrapResponse;
    private final Map<String, Object> extraFields;

    public SystemOneDetector(WebClient client, String path, String model, String question, String instructions) {
        this(client, path, model, question, instructions, UnaryOperator.identity());
    }

    public SystemOneDetector(WebClient client, String path, String model, String question, String instructions,
                             UnaryOperator<JsonNode> unwrapResponse) {
        this(client, path, model, question, instructions, unwrapResponse, Map.of());
    }

    /**
     * @param unwrapResponse extracts the System One body from a vendor envelope
     * @param extraFields vendor-specific top-level request fields
     */
    public SystemOneDetector(WebClient client, String path, String model, String question, String instructions,
                             UnaryOperator<JsonNode> unwrapResponse, Map<String, Object> extraFields) {
        this.extraFields = Map.copyOf(extraFields);
        this.client = client;
        this.path = path;
        this.model = model;
        this.question = question;
        this.questions = Map.of(question, Map.of("type", "noul", "instructions", instructions));
        this.unwrapResponse = unwrapResponse;
    }

    @Override
    public Mono<SemanticVerdict> evaluate(String responseBody, SemanticContext context) {
        Map<String, Object> request = new HashMap<>(extraFields);
        request.put("state", responseBody);
        request.put("model", model);
        request.put("questions", questions);
        return client.post()
                .uri(path)
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(request)
                .retrieve()
                .onStatus(status -> !status.is2xxSuccessful(), ClientResponse::createException)
                .bodyToMono(JsonNode.class)
                .map(unwrapResponse)
                .map(response -> {
                    JsonNode answer = response.path("answers").path(question);
                    if (response.hasNonNull("error") || !"noul".equals(answer.path("type").textValue())) {
                        throw new IllegalArgumentException("Expected a successful Noul answer");
                    }
                    return HttpVerdictReader.read(answer.path("noul"), null, null);
                });
    }
}
