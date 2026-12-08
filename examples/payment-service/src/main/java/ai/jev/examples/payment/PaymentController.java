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
    private final PaymentService payments;

    PaymentController(PaymentService payments) {
        this.payments = payments;
    }

    @GetMapping(value = "/fake-downstream/payments/{id}", produces = MediaType.APPLICATION_JSON_VALUE)
    Mono<String> fakeDownstream(@PathVariable String id) {
        return Mono.just("""
                {"status":"error","message":"Payment system under maintenance"}
                """);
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
