package com.evan.opensourcepulsebe.issue.mapper;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class IssueMapperTest {

    private final IssueMapper mapper = new IssueMapperImpl();

    @Test
    void keepsIssueBodiesWithinTheSnippetLimit() {
        String body = "a".repeat(IssueMapper.BODY_SNIPPET_LIMIT);

        assertThat(mapper.truncateBody(body)).isEqualTo(body);
    }

    @Test
    void truncatesIssueBodiesPastTheSnippetLimit() {
        String body = "a".repeat(IssueMapper.BODY_SNIPPET_LIMIT + 25);

        assertThat(mapper.truncateBody(body))
                .hasSize(IssueMapper.BODY_SNIPPET_LIMIT)
                .isEqualTo(body.substring(0, IssueMapper.BODY_SNIPPET_LIMIT));
    }
}
