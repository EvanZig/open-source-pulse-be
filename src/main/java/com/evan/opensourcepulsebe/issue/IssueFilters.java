package com.evan.opensourcepulsebe.issue;

import java.util.List;
import java.util.Locale;

/** Canonical values shared by the database query and the Redis cache key. */
public record IssueFilters(
        List<String> languages,
        List<String> repositories,
        List<String> difficulties,
        List<String> issueTypes,
        String label,
        String search) {

    public static final IssueFilters NONE = new IssueFilters(null, null, null, null, null, null);

    public IssueFilters {
        languages = normalize(languages);
        repositories = normalize(repositories);
        difficulties = normalize(difficulties);
        issueTypes = normalize(issueTypes);
        label = label == null ? "" : label.trim();
        search = search == null ? "" : search.trim().toLowerCase(Locale.ROOT);
    }

    private static List<String> normalize(List<String> values) {
        if (values == null) return List.of();
        return values.stream()
                .map(String::trim)
                .filter(value -> !value.isBlank())
                .map(value -> value.toLowerCase(Locale.ROOT))
                .distinct()
                .sorted()
                .toList();
    }
}
