package com.evan.opensourcepulsebe.issue;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.lang.reflect.Method;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;

class IssueSearchKeyGeneratorTest {

    private final IssueSearchKeyGenerator generator = new IssueSearchKeyGenerator();

    @Test
    @DisplayName("Normalizes language and search case-insensitively while preserving label case")
    void generate_normalizesFiltersAndIncludesPaging() throws Exception {
        Method method = IssueService.class.getMethod("searchIssues", IssueFilters.class, Pageable.class);
        Pageable pageable = PageRequest.of(1, 20, Sort.by(Sort.Direction.DESC, "githubCreatedAt"));

        var filters = new IssueFilters(
                List.of("Rust", "  Java ", "rust"),
                List.of("Org/Repo"),
                List.of("Beginner"),
                List.of("Docs", " bug ", "BUG"),
                " Good First Issue ",
                "  Docker ");
        Object key = generator.generate(new Object(), method, filters, pageable);
        assertThat(key)
                .isEqualTo("lang=java,rust|repo=org%2Frepo|difficulty=beginner|type=bug,docs"
                        + "|label=Good+First+Issue|q=docker|page=1|size=20|sort=githubCreatedAt: DESC");
    }

    @Test
    @DisplayName("Treats null and blank filters identically")
    void generate_treatsNullAndBlankEqually() throws Exception {
        Method method = IssueService.class.getMethod("searchIssues", IssueFilters.class, Pageable.class);
        Pageable pageable = PageRequest.of(0, 10);

        var blank = new IssueFilters(List.of("   "), List.of(""), List.of(), List.of(" "), "", " \t ");
        Object nullKey = generator.generate(new Object(), method, IssueFilters.NONE, pageable);
        Object blankKey = generator.generate(new Object(), method, blank, pageable);

        assertThat(nullKey)
                .isEqualTo(blankKey)
                .isEqualTo("lang=|repo=|difficulty=|type=|label=|q=|page=0|size=10|sort=UNSORTED");
    }

    @Test
    @DisplayName("Throws IllegalStateException when invoked with unsupported method signature")
    void generate_invalidParams_throwsIllegalStateException() throws Exception {
        Object target = new Object();
        Method method = Object.class.getMethod("toString");

        assertThatThrownBy(() -> generator.generate(target, method, "java", "bug"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining(IssueSearchKeyGenerator.BEAN_NAME);

        assertThatThrownBy(() -> generator.generate(target, method, IssueFilters.NONE, "not-a-pageable"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining(IssueSearchKeyGenerator.BEAN_NAME);
    }
}
