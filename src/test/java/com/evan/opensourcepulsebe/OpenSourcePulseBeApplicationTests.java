package com.evan.opensourcepulsebe;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.evan.opensourcepulsebe.config.CacheNames;
import com.evan.opensourcepulsebe.exception.ResourceNotFoundException;
import com.evan.opensourcepulsebe.github.dto.GitHubIssueItem;
import com.evan.opensourcepulsebe.github.dto.GitHubRepoItem;
import com.evan.opensourcepulsebe.issue.IssueFilters;
import com.evan.opensourcepulsebe.issue.IssueService;
import com.evan.opensourcepulsebe.repository.GitHubRepositoryService;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.cache.CacheManager;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.data.domain.PageRequest;
import org.testcontainers.containers.GenericContainer;

@Import(TestcontainersConfiguration.class)
@SpringBootTest(properties = "app.scheduling.enabled=false")
class OpenSourcePulseBeApplicationTests {

    @TestConfiguration(proxyBeanMethods = false)
    static class RedisConfiguration {
        @Bean
        @ServiceConnection(name = "redis")
        GenericContainer<?> redis() {
            return new GenericContainer<>("redis:7-alpine").withExposedPorts(6379);
        }
    }

    @Test
    void refreshingMetadataEvictsBothCachedResponsesWhenStarsDrop(
            @Autowired GitHubRepositoryService repositories,
            @Autowired IssueService issues,
            @Autowired CacheManager caches) {
        Instant now = Instant.now();
        var repo = repositories
                .refreshDiscovered(List.of(repository("project", 1000L)))
                .getFirst();
        var item = new GitHubIssueItem(
                42L,
                1,
                "Issue",
                "https://github.com/org/project/issues/1",
                "open",
                "body",
                2,
                "https://api.github.com/repos/org/project",
                now,
                now,
                List.of());
        issues.upsertAll(List.of(item), Map.of("org/project", repo), now);

        var request = PageRequest.of(0, 12);
        var page = issues.searchIssues(IssueFilters.NONE, request);
        var otherLanguage = new IssueFilters(List.of("TypeScript"), null, null, null, null, null);
        assertThat(issues.searchIssues(otherLanguage, request).totalElements()).isZero();
        var onlyBugs = new IssueFilters(null, null, null, List.of("Bug"), null, null);
        assertThat(issues.searchIssues(onlyBugs, request).totalElements()).isZero();
        Long id = page.content().getFirst().id();
        assertThat(issues.findById(id).repository().stars()).isEqualTo(1000L);
        assertThat(caches.getCache(CacheNames.ISSUE_BY_ID).get(id)).isNotNull();

        var refreshed = repositories
                .refreshDiscovered(List.of(repository("renamed", 999L)))
                .getFirst();
        assertThat(refreshed.getId()).isEqualTo(repo.getId());
        assertThat(refreshed.getName()).isEqualTo("renamed");
        assertThat(refreshed.getStars()).isEqualTo(999L);
        assertThat(issues.searchIssues(IssueFilters.NONE, request).totalElements())
                .isZero();
        assertThatThrownBy(() -> issues.findById(id)).isInstanceOf(ResourceNotFoundException.class);
    }

    private GitHubRepoItem repository(String name, long stars) {
        return new GitHubRepoItem(
                7L,
                name,
                "org/" + name,
                "https://github.com/org/" + name,
                "description",
                "Java",
                stars,
                1,
                new GitHubRepoItem.GitHubOwnerItem("org"));
    }
}
