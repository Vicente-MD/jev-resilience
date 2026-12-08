// SPDX-License-Identifier: MIT

package ai.jev.resilience.provider;

import ai.jev.resilience.detector.SemanticContext;
import ai.jev.resilience.detector.SemanticFailureDetector;
import ai.jev.resilience.detector.SemanticVerdict;
import reactor.core.publisher.Mono;

import java.util.List;
import java.util.regex.Pattern;

/** Classifies payloads locally using case-insensitive regular expressions. */
public class HeuristicDetector implements SemanticFailureDetector {
    private final List<Pattern> patterns;

    public HeuristicDetector(List<String> patterns) {
        this.patterns = patterns.stream()
                .map(pattern -> Pattern.compile(pattern, Pattern.CASE_INSENSITIVE | Pattern.MULTILINE))
                .toList();
    }

    @Override
    public Mono<SemanticVerdict> evaluate(String responseBody, SemanticContext context) {
        boolean matched = patterns.stream().anyMatch(pattern -> pattern.matcher(responseBody).find());
        return Mono.just(matched ? new SemanticVerdict(1, true, "Matched a failure pattern")
                : SemanticVerdict.fromScore(0));
    }
}
