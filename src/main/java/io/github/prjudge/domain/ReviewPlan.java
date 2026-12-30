package io.github.prjudge.domain;

import java.util.List;
import java.util.Set;

public record ReviewPlan(long repositoryId, int number, String base, String head,
                         List<String> files, ReviewPolicy policy) {
    public ReviewPlan {
        files = List.copyOf(files);
        if (repositoryId <= 0 || number <= 0 || policy == null ||
                !base.matches("[a-f0-9]{40}") || !head.matches("[a-f0-9]{40}") ||
                files.size() != Set.copyOf(files).size() || files.stream().anyMatch(String::isBlank)) {
            throw new IllegalArgumentException("Invalid revision or file list");
        }
    }
}
