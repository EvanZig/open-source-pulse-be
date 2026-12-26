package com.evan.opensourcepulsebe.issue;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;

import java.lang.reflect.Method;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class IssueSearchKeyGeneratorTest {

    private final IssueSearchKeyGenerator generator = new IssueSearchKeyGenerator();

    @Test
    @DisplayName("Normalizes language and search case-insensitively while preserving label case")
    void generate_normalizesFiltersAndIncludesPaging() throws Exception {
        Method method = IssueService.class.getMethod(
                "searchIssues", String.class, String.class, String.class, Pageable.class);
        Pageable pageable = PageRequest.of(1, 20, Sort.by(Sort.Direction.DESC, "githubCreatedAt"));

        Object key = generator.generate(new Object(), method, "  Java ", " Good First Issue ", "  Docker ", pageable);

        assertThat(key).isEqualTo("lang=java|label=Good First Issue|q=docker|page=1|size=20|sort=githubCreatedAt: DESC");
    }

    @Test
    @DisplayName("Treats null and blank filters identically")
    void generate_treatsNullAndBlankEqually() throws Exception {
        Method method = IssueService.class.getMethod(
                "searchIssues", String.class, String.class, String.class, Pageable.class);
        Pageable pageable = PageRequest.of(0, 10);

        Object nullKey = generator.generate(new Object(), method, null, null, null, pageable);
        Object blankKey = generator.generate(new Object(), method, "   ", "", " \t ", pageable);

        assertThat(nullKey)
                .isEqualTo(blankKey)
                .isEqualTo("lang=|label=|q=|page=0|size=10|sort=UNSORTED");
    }

    @Test
    @DisplayName("Throws IllegalStateException when invoked with unsupported method signature")
    void generate_invalidParams_throwsIllegalStateException() throws Exception {
        Object target = new Object();
        Method method = Object.class.getMethod("toString");

        assertThatThrownBy(() -> generator.generate(target, method, "java", "bug"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining(IssueSearchKeyGenerator.BEAN_NAME);

        assertThatThrownBy(() -> generator.generate(target, method, "java", "bug", "q", "not-a-pageable"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining(IssueSearchKeyGenerator.BEAN_NAME);
    }
}
