// SPDX-License-Identifier: MIT

package ai.jev.examples.payment;

import ai.jev.resilience.annotation.SemanticCircuitBreaker;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.core.publisher.Mono;

@Service
public class PaymentService {
    private final WebClient client;

    public PaymentService(WebClient.Builder builder,
                          @Value("${example.downstream-base-url}") String downstreamBaseUrl) {
        this.client = builder.baseUrl(downstreamBaseUrl).build();
    }

    @SemanticCircuitBreaker
    public Mono<String> fetchStatus(String id) {
        return client.get().uri("/fake-downstream/payments/{id}", id).retrieve().bodyToMono(String.class);
    }
}
