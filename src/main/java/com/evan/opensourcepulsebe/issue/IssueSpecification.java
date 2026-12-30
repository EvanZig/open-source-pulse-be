package com.evan.opensourcepulsebe.issue;

import static com.evan.opensourcepulsebe.repository.GitHubRepository.MIN_FEED_STARS;

import jakarta.persistence.criteria.CriteriaBuilder;
import jakarta.persistence.criteria.Expression;
import jakarta.persistence.criteria.Predicate;
import java.util.List;
import java.util.Locale;
import java.util.stream.Collectors;
import org.springframework.data.jpa.domain.Specification;

public final class IssueSpecification {

    private IssueSpecification() {}

    public static Specification<Issue> withFilters(IssueFilters filters) {
        return Specification.where(isOpen())
                .and((root, query, cb) -> cb.ge(root.get("repository").get("stars"), MIN_FEED_STARS))
                .and(hasLanguage(filters.languages()))
                .and(inRepositories(filters.repositories()))
                .and(hasDifficulty(filters.difficulties()))
                .and(hasIssueType(filters.issueTypes()))
                .and(hasLabel(filters.label()))
                .and(containsSearchText(filters.search()));
    }

    public static Specification<Issue> isOpen() {
        return (root, query, cb) -> cb.equal(cb.lower(root.get("state")), "open");
    }

    public static Specification<Issue> hasLanguage(List<String> languages) {
        if (languages.isEmpty()) return Specification.unrestricted();
        return (root, query, cb) ->
                cb.lower(root.get("repository").get("language")).in(languages);
    }

    private static Specification<Issue> inRepositories(List<String> repositories) {
        if (repositories.isEmpty()) return Specification.unrestricted();
        return (root, query, cb) -> {
            var repo = root.get("repository");
            Expression<String> fullName = cb.concat(cb.concat(repo.get("owner"), "/"), repo.get("name"));
            return cb.lower(fullName).in(repositories);
        };
    }

    private static Specification<Issue> hasDifficulty(List<String> difficulties) {
        if (difficulties.isEmpty()) return Specification.unrestricted();
        String pattern = difficulties.stream()
                .map(level -> switch (level) {
                    case "beginner" -> "good[ -]first[ -]issue|(difficulty[:/] *)?beginner";
                    case "intermediate" -> "(difficulty[:/] *)?intermediate";
                    case "advanced" -> "(difficulty[:/] *)?advanced";
                    default -> throw new IllegalArgumentException("Unknown difficulty: " + level);
                })
                .collect(Collectors.joining("|", "^(", ")$"));
        return matchesLabelPattern(pattern);
    }

    private static Specification<Issue> hasIssueType(List<String> types) {
        if (types.isEmpty()) return Specification.unrestricted();
        String aliases = types.stream()
                .map(type -> switch (type) {
                    case "bug" -> "bug([ _-]?report|:behavior)?|defect";
                    case "feature" -> "(new )?feature([ _-]?request)?|enhancement";
                    case "docs" -> "docs|documentation|api docs";
                    default -> throw new IllegalArgumentException("Unknown issue type: " + type);
                })
                .collect(Collectors.joining("|"));
        // Accept common namespaces and emoji prefixes, but not arbitrary substrings like "debugging".
        String prefix = "((type|kind|category|issue|site|idea|sweeper|c|d) *[:/-] *|[^[:alnum:][:space:]]+ +)?";
        return matchesLabelPattern("^" + prefix + "(" + aliases + ")$");
    }

    private static Specification<Issue> matchesLabelPattern(String pattern) {
        // PostgreSQL's 'in' flags match case-insensitively, one complete label per line.
        return (root, query, cb) -> cb.isTrue(cb.function(
                "regexp_like",
                Boolean.class,
                cb.function("array_to_string", String.class, root.get("labels"), cb.literal("\n")),
                cb.literal(pattern),
                cb.literal("in")));
    }

    /**
     * Filters issues having the specified label in their PostgreSQL text[] array.
     * Uses PostgreSQL's array_position(labels, ?) function.
     */
    public static Specification<Issue> hasLabel(String label) {
        return (root, query, cb) -> {
            if (label == null || label.isBlank()) {
                return null;
            }
            Expression<Integer> pos =
                    cb.function("array_position", Integer.class, root.get("labels"), cb.literal(label.trim()));
            return cb.greaterThan(pos, 0);
        };
    }

    public static Specification<Issue> containsSearchText(String search) {
        return (root, query, cb) -> {
            if (search == null || search.isBlank()) {
                return null;
            }
            String pattern = likePattern(search);
            var repo = root.get("repository");
            Expression<String> fullName = cb.concat(cb.concat(repo.get("owner"), "/"), repo.get("name"));
            Expression<String> labels =
                    cb.function("array_to_string", String.class, root.get("labels"), cb.literal("\n"));
            return cb.or(
                    like(cb, root.get("title"), pattern),
                    like(cb, root.get("bodySnippet"), pattern),
                    like(cb, fullName, pattern),
                    like(cb, labels, pattern));
        };
    }

    private static String likePattern(String search) {
        String escaped = search.trim()
                .toLowerCase(Locale.ROOT)
                .replace("\\", "\\\\")
                .replace("%", "\\%")
                .replace("_", "\\_");
        return "%" + escaped + "%";
    }

    private static Predicate like(CriteriaBuilder cb, Expression<String> value, String pattern) {
        return cb.like(cb.lower(value), pattern, '\\');
    }
}
