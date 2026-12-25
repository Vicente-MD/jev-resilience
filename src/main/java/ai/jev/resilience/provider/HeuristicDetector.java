// SPDX-License-Identifier: MIT

package ai.jev.resilience.provider;

import ai.jev.resilience.detector.SemanticContext;
import ai.jev.resilience.detector.SemanticFailureDetector;
import ai.jev.resilience.detector.SemanticVerdict;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import reactor.core.publisher.Mono;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

/** Classifies payloads locally using case-insensitive regular expressions. */
public class HeuristicDetector implements SemanticFailureDetector {
    private static final Logger log = LoggerFactory.getLogger(HeuristicDetector.class);

    private final List<Pattern> patterns;

    public HeuristicDetector(List<String> patterns) {
        warnIfEmptyPattern(patterns);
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

    private static void warnIfEmptyPattern(List<String> patterns) {
        int index = patterns.indexOf("");
        if (index >= 0) {
            log.warn("resilience.semantic.providers.heuristic.patterns[{}] is empty, so this rule matches "
                    + "every response and every outcome counts as a failure", index);
        }
    }

    @Override
    public Mono<SemanticVerdict> evaluate(String responseBody, SemanticContext context) {
        boolean matched = patterns.stream().anyMatch(pattern -> pattern.matcher(responseBody).find());
        return Mono.just(matched ? new SemanticVerdict(1, true, "Matched a failure pattern")
                : SemanticVerdict.fromScore(0));
    }
}
