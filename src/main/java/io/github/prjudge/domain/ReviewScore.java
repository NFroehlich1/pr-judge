package io.github.prjudge.domain;

/** Review order is independent of the wire codes used in reports and snapshots. */
public enum ReviewScore {
    DEFECT("0"), IMPROVEMENT("1"), UNVERIFIED("?"), PASS("2"), EXCELLENT("3"), NOT_APPLICABLE("N/A");

    private final String code;

    ReviewScore(String code) {
        this.code = code;
    }

    public String code() {
        return code;
    }

    public static ReviewScore fromCode(String code) {
        for (var score : values()) {
            if (score.code.equals(code)) return score;
        }
        throw new IllegalArgumentException("Invalid score");
    }

    public boolean finding() {
        return this == DEFECT || this == IMPROVEMENT;
    }

    public boolean moreSevereThan(ReviewScore other) {
        return compareTo(other) < 0;
    }
}
