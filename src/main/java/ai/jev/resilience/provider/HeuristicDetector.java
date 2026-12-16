// SPDX-License-Identifier: MIT

package ai.jev.resilience.provider;

import ai.jev.resilience.detector.SemanticContext;
import ai.jev.resilience.detector.SemanticFailureDetector;
import ai.jev.resilience.detector.SemanticVerdict;
import reactor.core.publisher.Mono;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

/** Classifies payloads locally using case-insensitive regular expressions. */
public class HeuristicDetector implements SemanticFailureDetector {
    private final List<Pattern> patterns;

    public HeuristicDetector(List<String> patterns) {
        List<Pattern> compiled = new ArrayList<>(patterns.size());
        for (int i = 0; i < patterns.size(); i++) {
            try {
                compiled.add(Pattern.compile(patterns.get(i),
                        Pattern.CASE_INSENSITIVE | Pattern.MULTILINE));
            } catch (PatternSyntaxException invalid) {
                throw new IllegalArgumentException(
                        "Invalid regular expression at "
                                + "resilience.semantic.providers.heuristic.patterns[" + i + "]");
            }
        }
        this.patterns = List.copyOf(compiled);
    }

    @Override
    public Mono<SemanticVerdict> evaluate(String responseBody, SemanticContext context) {
        boolean matched = patterns.stream().anyMatch(pattern -> pattern.matcher(responseBody).find());
        return Mono.just(matched ? new SemanticVerdict(1, true, "Matched a failure pattern")
                : SemanticVerdict.fromScore(0));
    }
}
