package io.github.prjudge.domain;

public enum ReviewStatus {
    STALE(2), CANCELLED(2), ERROR(3), PENDING(2), RUNNING(2),
    FAILED(1), CHANGES_REQUIRED(1), UNVERIFIED(2), APPROVED(0);

    private final int exitCode;

    ReviewStatus(int exitCode) {
        this.exitCode = exitCode;
    }

    public int exitCode() {
        return exitCode;
    }

    public boolean allowsMerge() {
        return this == APPROVED;
    }

    public static ReviewStatus forAttempt(boolean current, String phase, ReviewStatus assessment) {
        if (!current) return STALE;
        return switch (phase) {
            case "QUEUED" -> PENDING;
            case "EXECUTING" -> RUNNING;
            case "CANCELLED" -> CANCELLED;
            case "COMPLETE" -> assessment == null ? UNVERIFIED : assessment;
            default -> ERROR;
        };
    }
}
