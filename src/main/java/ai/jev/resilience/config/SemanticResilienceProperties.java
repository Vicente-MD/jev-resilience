// SPDX-License-Identifier: MIT

package ai.jev.resilience.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.util.unit.DataSize;

import java.time.Duration;

/** Settings shared by all semantic detectors. */
@ConfigurationProperties("resilience.semantic")
public class SemanticResilienceProperties {
    private String provider = "jev";
    private double threshold = 0.85;
    private boolean failOpen = true;
    private Duration timeout;
    /** Maximum UTF-8 size of one serialized payload. Zero disables the limit. */
    private DataSize maxPayloadSize = DataSize.ofKilobytes(32);
    /** Whether to retain the screened payload in a downstream semantic failure exception. */
    private boolean includePayloadInException;
    private boolean observeOnly;

    /**
     * Maximum detector evaluations allowed at once across all requests. Zero means no limit.
     * When every permit is in use, further items pass through unscreened instead of queueing.
     */
    private int maxConcurrentDetectorCalls;

    public String getProvider() { return provider; }
    public void setProvider(String provider) { this.provider = provider; }
    public double getThreshold() { return threshold; }
    public void setThreshold(double threshold) { this.threshold = threshold; }
    public boolean isFailOpen() { return failOpen; }
    public void setFailOpen(boolean failOpen) { this.failOpen = failOpen; }
    public Duration getTimeout() { return timeout; }
    public void setTimeout(Duration timeout) { this.timeout = timeout; }
    public int getMaxConcurrentDetectorCalls() {
        return maxConcurrentDetectorCalls;
    }

    public void setMaxConcurrentDetectorCalls(int maxConcurrentDetectorCalls) {
        this.maxConcurrentDetectorCalls = maxConcurrentDetectorCalls;
    }

    public DataSize getMaxPayloadSize() { return maxPayloadSize; }
    public void setMaxPayloadSize(DataSize maxPayloadSize) { this.maxPayloadSize = maxPayloadSize; }
    public boolean isIncludePayloadInException() { return includePayloadInException; }
    public void setIncludePayloadInException(boolean includePayloadInException) {
        this.includePayloadInException = includePayloadInException;
    }
    public boolean isObserveOnly() { return observeOnly; }
    public void setObserveOnly(boolean observeOnly) { this.observeOnly = observeOnly; }
}
