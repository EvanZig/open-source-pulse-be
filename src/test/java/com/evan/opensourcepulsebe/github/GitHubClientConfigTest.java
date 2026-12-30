package com.evan.opensourcepulsebe.github;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.within;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.headerDoesNotExist;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import com.evan.opensourcepulsebe.exception.GitHubApiException;
import com.evan.opensourcepulsebe.exception.GitHubRateLimitException;
import com.evan.opensourcepulsebe.github.dto.GitHubRepoItem;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

class GitHubClientConfigTest {

    private final GitHubClientConfig config = new GitHubClientConfig();

    @Test
    void repositorySearchMapsStarCountsAndOwner() {
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        GitHubClient client = config.createGitHubClient(builder, "");
        server.expect(request -> {
                    assertThat(request.getURI().getPath()).isEqualTo("/search/repositories");
                    assertThat(request.getURI().getQuery())
                            .contains("q=stars:>=1000 archived:false", "sort=stars", "order=desc", "per_page=100");
                })
                .andRespond(withSuccess("""
                {"total_count": 1, "incomplete_results": false, "items": [
                  {"id": 7, "owner":{"login":"org"}, "name":"project", "stargazers_count":1000}
                ]}
                """, MediaType.APPLICATION_JSON));

        var result = client.searchRepositories("stars:>=1000 archived:false", "stars", "desc", 100);
        assertThat(result.incompleteResults()).isFalse();
        assertThat(result.items().getFirst().stargazersCount()).isEqualTo(1000L);
        assertThat(result.items().getFirst().owner().login()).isEqualTo("org");
        server.verify();
    }

    @Test
    @DisplayName("Sends Bearer Authorization and GitHub API headers when token is configured")
    void withToken_sendsAuthorizationAndStandardHeaders() {
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        GitHubClient client = config.createGitHubClient(builder, "ghp_secret_token");

        server.expect(requestTo("https://api.github.com/repos/spring-projects/spring-boot"))
                .andExpect(method(HttpMethod.GET))
                .andExpect(header("Authorization", "Bearer ghp_secret_token"))
                .andExpect(header("Accept", "application/vnd.github+json"))
                .andExpect(header("X-GitHub-Api-Version", "2022-11-28"))
                .andExpect(header("User-Agent", "OpenSourcePulse-BE"))
                .andRespond(withSuccess("""
                        {"id":1,"name":"spring-boot","full_name":"spring-projects/spring-boot",
                         "html_url":"https://github.com/spring-projects/spring-boot",
                         "description":"Spring Boot","language":"Java","stargazers_count":75000,
                         "open_issues_count":500,"owner":{"login":"spring-projects"}}
                        """, MediaType.APPLICATION_JSON));

        GitHubRepoItem repo = client.fetchRepository("spring-projects", "spring-boot");

        server.verify();
        assertThat(repo.fullName()).isEqualTo("spring-projects/spring-boot");
    }

    @Test
    @DisplayName("Omits Authorization header when token is blank")
    void withoutToken_omitsAuthorizationHeader() {
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        GitHubClient client = config.createGitHubClient(builder, "  ");

        server.expect(requestTo("https://api.github.com/repos/foo/bar"))
                .andExpect(headerDoesNotExist("Authorization"))
                .andRespond(withSuccess("""
                        {"id":2,"name":"bar","full_name":"foo/bar",
                         "html_url":"https://github.com/foo/bar","owner":{"login":"foo"}}
                        """, MediaType.APPLICATION_JSON));

        GitHubRepoItem repo = client.fetchRepository("foo", "bar");

        server.verify();
        assertThat(repo.name()).isEqualTo("bar");
    }

    @Test
    @DisplayName("403 with Retry-After header throws GitHubRateLimitException with future retryAt")
    void forbiddenWithRetryAfter_throwsRateLimitException() {
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        GitHubClient client = config.createGitHubClient(builder, "");

        HttpHeaders headers = new HttpHeaders();
        headers.add("Retry-After", "45");

        server.expect(requestTo("https://api.github.com/repos/foo/bar"))
                .andRespond(withStatus(HttpStatus.FORBIDDEN).headers(headers).body("rate limited"));

        Instant expected = Instant.now().plusSeconds(45);
        assertThatThrownBy(() -> client.fetchRepository("foo", "bar"))
                .isInstanceOf(GitHubRateLimitException.class)
                .satisfies(ex -> assertThat(((GitHubRateLimitException) ex).getRetryAt())
                        .isCloseTo(expected, within(5, ChronoUnit.SECONDS)));
    }

    @Test
    @DisplayName(
            "403 with x-ratelimit-remaining=0 and x-ratelimit-reset throws GitHubRateLimitException at reset epoch")
    void forbiddenWithPrimaryRateLimitHeaders_usesResetEpoch() {
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        GitHubClient client = config.createGitHubClient(builder, "");

        long resetEpoch = 1_800_000_000L;
        HttpHeaders headers = new HttpHeaders();
        headers.add("x-ratelimit-remaining", "0");
        headers.add("x-ratelimit-reset", String.valueOf(resetEpoch));

        server.expect(requestTo("https://api.github.com/repos/foo/bar"))
                .andRespond(withStatus(HttpStatus.FORBIDDEN).headers(headers).body("API rate limit exceeded"));

        assertThatThrownBy(() -> client.fetchRepository("foo", "bar"))
                .isInstanceOf(GitHubRateLimitException.class)
                .satisfies(ex -> assertThat(((GitHubRateLimitException) ex).getRetryAt())
                        .isEqualTo(Instant.ofEpochSecond(resetEpoch)));
    }

    @Test
    @DisplayName("403 with secondary rate limit body throws GitHubRateLimitException with 60s fallback")
    void forbiddenWithSecondaryRateLimitBody_fallsBackToSixtySeconds() {
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        GitHubClient client = config.createGitHubClient(builder, "");

        server.expect(requestTo("https://api.github.com/repos/foo/bar"))
                .andRespond(withStatus(HttpStatus.FORBIDDEN)
                        .body("{\"message\":\"You have exceeded a secondary rate limit.\"}"));

        Instant expected = Instant.now().plusSeconds(60);
        assertThatThrownBy(() -> client.fetchRepository("foo", "bar"))
                .isInstanceOf(GitHubRateLimitException.class)
                .satisfies(ex -> assertThat(((GitHubRateLimitException) ex).getRetryAt())
                        .isCloseTo(expected, within(5, ChronoUnit.SECONDS)));
    }

    @Test
    @DisplayName("429 without Retry-After throws GitHubRateLimitException with 60s fallback")
    void tooManyRequestsWithoutHeaders_fallsBackToSixtySeconds() {
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        GitHubClient client = config.createGitHubClient(builder, "");

        server.expect(requestTo("https://api.github.com/repos/foo/bar"))
                .andRespond(withStatus(HttpStatus.TOO_MANY_REQUESTS).body("slow down"));

        Instant expected = Instant.now().plusSeconds(60);
        assertThatThrownBy(() -> client.fetchRepository("foo", "bar"))
                .isInstanceOf(GitHubRateLimitException.class)
                .satisfies(ex -> assertThat(((GitHubRateLimitException) ex).getRetryAt())
                        .isCloseTo(expected, within(5, ChronoUnit.SECONDS)));
    }

    @Test
    @DisplayName("403 with unparseable Retry-After and non-rate-limit body throws GitHubApiException")
    void forbiddenWithoutValidRateLimit_throwsGitHubApiException() {
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        GitHubClient client = config.createGitHubClient(builder, "");

        HttpHeaders headers = new HttpHeaders();
        headers.add("Retry-After", "invalid");

        server.expect(requestTo("https://api.github.com/repos/foo/bar"))
                .andRespond(withStatus(HttpStatus.FORBIDDEN).headers(headers).body("Resource not accessible"));

        assertThatThrownBy(() -> client.fetchRepository("foo", "bar"))
                .isInstanceOf(GitHubApiException.class)
                .isNotInstanceOf(GitHubRateLimitException.class)
                .hasMessageContaining("403")
                .hasMessageContaining("Resource not accessible");
    }

    @Test
    @DisplayName("404 with empty body throws GitHubApiException with empty body placeholder")
    void notFoundWithEmptyBody_throwsGitHubApiException() {
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        GitHubClient client = config.createGitHubClient(builder, "");

        server.expect(requestTo("https://api.github.com/repos/foo/bar")).andRespond(withStatus(HttpStatus.NOT_FOUND));

        assertThatThrownBy(() -> client.fetchRepository("foo", "bar"))
                .isInstanceOf(GitHubApiException.class)
                .hasMessageContaining("404")
                .hasMessageContaining("(empty body)");
    }

    @Test
    @DisplayName("5xx with long body throws GitHubApiException with abbreviated message")
    void serverErrorWithLongBody_abbreviatesResponseBody() {
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        GitHubClient client = config.createGitHubClient(builder, "");

        String longBody = "x".repeat(400);
        server.expect(requestTo("https://api.github.com/repos/foo/bar"))
                .andRespond(withStatus(HttpStatus.BAD_GATEWAY).body(longBody));

        assertThatThrownBy(() -> client.fetchRepository("foo", "bar"))
                .isInstanceOf(GitHubApiException.class)
                .hasMessageContaining("502")
                .hasMessageEndingWith("...");
    }

    @Test
    @DisplayName("GitHubApiException preserves root cause when constructed with Throwable")
    void gitHubApiException_preservesCause() {
        IllegalStateException cause = new IllegalStateException("boom");
        GitHubApiException ex = new GitHubApiException("wrapper", cause);

        assertThat(ex.getMessage()).isEqualTo("wrapper");
        assertThat(ex.getCause()).isSameAs(cause);
    }
}
