// SPDX-License-Identifier: MIT

package ai.jev.resilience.detector;

/**
 * Metadata available to a detector. The aspect does not have access to the original HTTP exchange.
 *
 * @param operation the annotated method signature
 */
public record SemanticContext(String operation) {}
