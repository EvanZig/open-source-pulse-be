package com.evan.opensourcepulsebe.github;

import static com.evan.opensourcepulsebe.repository.GitHubRepository.MIN_FEED_STARS;

import com.evan.opensourcepulsebe.exception.GitHubApiException;
import com.evan.opensourcepulsebe.exception.GitHubRateLimitException;
import com.evan.opensourcepulsebe.github.dto.GitHubIssueItem;
import com.evan.opensourcepulsebe.github.dto.GitHubRepositorySearchResponse;
import com.evan.opensourcepulsebe.github.dto.GitHubSearchResponse;
import com.evan.opensourcepulsebe.issue.IssueService;
import com.evan.opensourcepulsebe.repository.GitHubRepository;
import com.evan.opensourcepulsebe.repository.GitHubRepositoryService;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.*;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClientException;

@Slf4j
@Service
@RequiredArgsConstructor
public class GitHubSyncService {

    private final GitHubClient gitHubClient;
    private final GitHubRepositoryService repositoryService;
    private final IssueService issueService;

    @Value("${app.sync.stale-retention-days:7}")
    private int staleRetentionDays;

    private static final String REPOSITORY_QUERY = "stars:>=" + MIN_FEED_STARS + " archived:false is:public fork:false";
    private static final String ISSUE_QUERY = "is:issue is:open no:assignee comments:1..10 ";
    private static final int REPOSITORIES_PER_SEARCH = 10;

    private static final int MAX_PAGES = 10;
    private static final int PER_PAGE = 100;
    private static final long PAGE_DELAY_MS = 10_000;
    private static final Duration MAX_RATE_LIMIT_WAIT = Duration.ofMinutes(3);
    private static final int MAX_PAGE_RETRIES = 3;

    @Scheduled(fixedRate = 6 * 60 * 60 * 1000, initialDelay = 10_000)
    public void syncBeginnerFriendlyIssues() {
        Instant syncStartedAt = Instant.now();

        try {
            GitHubRepositorySearchResponse discovery = withRateLimitRetry(
                    () -> gitHubClient.searchRepositories(REPOSITORY_QUERY, "stars", "desc", PER_PAGE));
            if (discovery == null
                    || discovery.items() == null
                    || discovery.items().isEmpty()) {
                log.warn("No repositories discovered; keeping the previous feed.");
                return;
            }

            Map<String, GitHubRepository> repositories = new LinkedHashMap<>();
            for (GitHubRepository repo : repositoryService.refreshDiscovered(discovery.items())) {
                if (repo.getStars() >= MIN_FEED_STARS) {
                    String key = (repo.getOwner() + "/" + repo.getName()).toLowerCase(Locale.ROOT);
                    repositories.put(key, repo);
                }
            }
            FetchResult result = fetchIssues(new ArrayList<>(repositories.keySet()));
            if (result.issues().isEmpty()) {
                log.info("No eligible issues returned; keeping the previous feed.");
                return;
            }

            issueService.upsertAll(result.issues(), repositories, syncStartedAt);
            if (!discovery.incompleteResults() && result.complete()) {
                int pruned = issueService.deleteStaleIssues(syncStartedAt);
                log.info(
                        "Feed refreshed with {} issues; pruned {} outside the snapshot.",
                        result.issues().size(),
                        pruned);
            } else {
                Instant fallbackCutoff = syncStartedAt.minus(staleRetentionDays, ChronoUnit.DAYS);
                int pruned = issueService.deleteStaleIssues(fallbackCutoff);
                log.warn(
                        "Partial sync complete. Processed {} issues before stopping; pruned {} issues older than {} days.",
                        result.issues().size(),
                        pruned,
                        staleRetentionDays);
            }

        } catch (Exception e) {
            log.error("Scheduled GitHub sync failed: {}", e.getMessage(), e);
        }
    }

    private FetchResult fetchIssues(List<String> repositories) {
        // Search each group once before spending any remaining requests on later pages.
        Queue<IssueSearch> pending = new ArrayDeque<>();
        for (int start = 0; start < repositories.size(); start += REPOSITORIES_PER_SEARCH) {
            int end = Math.min(start + REPOSITORIES_PER_SEARCH, repositories.size());
            pending.add(new IssueSearch(repositories.subList(start, end), 1));
        }
        Map<Long, GitHubIssueItem> allIssues = new LinkedHashMap<>();
        boolean complete = true;

        for (int request = 1; request <= MAX_PAGES && !pending.isEmpty(); request++) {
            pauseBeforeNextPage(request);
            IssueSearch search = pending.remove();
            GitHubSearchResponse response;
            try {
                response = withRateLimitRetry(() ->
                        gitHubClient.searchOpenIssues(search.query(), "interactions", "desc", PER_PAGE, search.page()));
            } catch (GitHubRateLimitException e) {
                log.warn("Stopping issue searches after rate limit: {}", e.getMessage());
                complete = false;
                break;
            } catch (GitHubApiException | RestClientException e) {
                log.warn("Skipping failed issue search for {}: {}", search.repositories(), e.getMessage());
                complete = false;
                continue;
            }
            if (response == null || response.items() == null) {
                complete = false;
                continue;
            }
            if (Boolean.TRUE.equals(response.incompleteResults())) {
                complete = false;
            }
            for (GitHubIssueItem item : response.items()) {
                if (search.repositories().contains(item.repositoryKey())) {
                    allIssues.putIfAbsent(item.id(), item);
                } else {
                    complete = false;
                }
            }
            if (!response.items().isEmpty()
                    && (response.totalCount() == null || search.page() * PER_PAGE < response.totalCount())) {
                pending.add(new IssueSearch(search.repositories(), search.page() + 1));
            }
        }

        return new FetchResult(new ArrayList<>(allIssues.values()), complete);
    }

    private void pauseBeforeNextPage(int page) {
        if (page > 1) {
            log.info(
                    "Pausing {}s before fetching page {} to respect GitHub rate limits...", PAGE_DELAY_MS / 1000, page);
            sleep(PAGE_DELAY_MS);
        }
    }

    private record IssueSearch(List<String> repositories, int page) {
        String query() {
            return ISSUE_QUERY
                    + repositories.stream().map(repo -> "repo:" + repo).collect(Collectors.joining(" "));
        }
    }

    private <T> T withRateLimitRetry(Supplier<T> request) {
        int attempt = 0;
        while (true) {
            attempt++;
            try {
                return request.get();
            } catch (GitHubRateLimitException e) {
                if (attempt >= MAX_PAGE_RETRIES) {
                    log.warn("Exceeded max search attempts ({}): {}", MAX_PAGE_RETRIES, e.getMessage());
                    throw e;
                }
                Duration wait = Duration.between(Instant.now(), e.getRetryAt()).plusSeconds(2);
                if (wait.isNegative() || wait.isZero()) {
                    wait = Duration.ofSeconds(60);
                }
                if (wait.compareTo(MAX_RATE_LIMIT_WAIT) > 0) {
                    log.warn(
                            "Rate limit wait duration ({}s) exceeds maximum allowed ({}s).",
                            wait.toSeconds(),
                            MAX_RATE_LIMIT_WAIT.toSeconds());
                    throw e;
                }
                log.info(
                        "Rate limited (attempt {}/{}). Waiting {}s before retrying...",
                        attempt,
                        MAX_PAGE_RETRIES,
                        wait.toSeconds());
                sleep(wait.toMillis());
            }
        }
    }

    private record FetchResult(List<GitHubIssueItem> issues, boolean complete) {}

    void sleep(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
