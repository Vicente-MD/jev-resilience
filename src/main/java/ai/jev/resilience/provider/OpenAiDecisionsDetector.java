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

import java.util.List;
import java.util.Map;

/** Reads the probability from a named predicate in OpenAI's Decisions API. */
public final class OpenAiDecisionsDetector implements SemanticFailureDetector {
    private final WebClient client;
    private final String model;
    private final String question;
    private final List<Map<String, String>> questions;

    public OpenAiDecisionsDetector(WebClient client, String model, String question, String instructions) {
        this.client = client;
        this.model = model;
        this.question = question;
        this.questions = List.of(Map.of("type", "predicate", "name", question, "instructions", instructions));
    }

    @Override
    public Mono<SemanticVerdict> evaluate(String responseBody, SemanticContext context) {
        return client.post()
                .uri("/decisions")
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(Map.of("input", responseBody, "model", model, "questions", questions))
                .retrieve()
                .onStatus(status -> !status.is2xxSuccessful(), ClientResponse::createException)
                .bodyToMono(JsonNode.class)
                .map(response -> {
                    JsonNode answers = response.path("answers");
                    JsonNode answer = answers.path(0);
                    if (response.hasNonNull("error") || !answers.isArray() || answers.size() != 1
                            || !question.equals(answer.path("name").textValue())
                            || !"predicate".equals(answer.path("type").textValue())) {
                        throw new IllegalArgumentException("Expected a successful predicate answer");
                    }
                    return HttpVerdictReader.read(answer.path("probability"), null, null);
                });
    }
}
