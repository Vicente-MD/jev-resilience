// SPDX-License-Identifier: MIT

package ai.jev.examples.payment;

import ai.jev.resilience.exception.SemanticFailureException;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;
import reactor.core.publisher.Mono;

@RestController
class PaymentController {
    private static final String SETTLED_BODY = "{\"status\":\"settled\"}";
    private static final String DECLINED_BODY = "{\"status\":\"declined\",\"code\":\"LIMIT_EXCEEDED\"}";
    private static final String MAINTENANCE_BODY = "{\"status\":\"error\",\"message\":\"Payment system under maintenance\"}";

    private final PaymentService payments;

    PaymentController(PaymentService payments) {
        this.payments = payments;
    }

    @GetMapping(value = "/fake-downstream/payments/{id}", produces = MediaType.APPLICATION_JSON_VALUE)
    Mono<String> fakeDownstream(@PathVariable String id) {
        String body = switch (id) {
            case "settled" -> SETTLED_BODY;
            case "declined" -> DECLINED_BODY;
            default -> MAINTENANCE_BODY;
        };
        return Mono.just(body);
    }

    @GetMapping(value = "/payments/{id}", produces = MediaType.APPLICATION_JSON_VALUE)
    Mono<ResponseEntity<String>> status(@PathVariable String id) {
        return payments.fetchStatus(id)
                .map(ResponseEntity::ok)
                .onErrorResume(SemanticFailureException.class, error -> Mono.just(
                        ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                                .body("{\"error\":\"Downstream payment service unavailable\"}")));
    }
}