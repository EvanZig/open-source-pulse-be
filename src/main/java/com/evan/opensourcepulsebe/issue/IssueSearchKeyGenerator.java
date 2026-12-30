package com.evan.opensourcepulsebe.issue;

import java.lang.reflect.Method;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.stream.Collectors;
import org.springframework.cache.interceptor.KeyGenerator;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Component;

/**
 * Builds cache keys for {@link IssueService#searchIssues}. Filters are normalized the same way
 * {@link IssueSpecification} applies them, so equivalent queries share one cache entry.
 */
@Component(IssueSearchKeyGenerator.BEAN_NAME)
public class IssueSearchKeyGenerator implements KeyGenerator {

    public static final String BEAN_NAME = "issueSearchKeyGenerator";

    @Override
    public Object generate(Object target, Method method, Object... params) {
        if (params.length != 2
                || !(params[0] instanceof IssueFilters filters)
                || !(params[1] instanceof Pageable pageable)) {
            throw new IllegalStateException("Unsupported method for " + BEAN_NAME + ": " + method);
        }

        return "lang=" + encode(filters.languages())
                + "|repo=" + encode(filters.repositories())
                + "|difficulty=" + encode(filters.difficulties())
                + "|type=" + encode(filters.issueTypes())
                + "|label=" + encode(filters.label())
                + "|q=" + encode(filters.search())
                + "|page=" + pageable.getPageNumber()
                + "|size=" + pageable.getPageSize()
                + "|sort=" + pageable.getSort();
    }

    private static String encode(List<String> values) {
        return values.stream().map(IssueSearchKeyGenerator::encode).collect(Collectors.joining(","));
    }

    private static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }
}
