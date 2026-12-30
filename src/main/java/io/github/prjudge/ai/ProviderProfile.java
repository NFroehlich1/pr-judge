package io.github.prjudge.ai;

import java.util.Objects;

/** Operational choices are independent of where the model runs. Engine IDs version cached results. */
public record ProviderProfile(String engine, Boundary boundary, Retry retry, History history) {
    public enum Boundary { LOCAL, PUBLIC_REPOSITORIES }
    public enum Retry { TRANSIENT_FAILURES, PUBLICATION_ONLY }
    public enum History { NONE, REVISION_STORE }

    public ProviderProfile {
        if (!engine.matches("[A-Za-z0-9._:/-]{1,120}")) throw new IllegalArgumentException("Invalid engine ID");
        Objects.requireNonNull(boundary);
        Objects.requireNonNull(retry);
        Objects.requireNonNull(history);
    }

    public static ProviderProfile local(String engine) {
        return new ProviderProfile(engine, Boundary.LOCAL, Retry.TRANSIENT_FAILURES, History.NONE);
    }
}
