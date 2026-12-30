package com.evan.opensourcepulsebe.github;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.evan.opensourcepulsebe.exception.GitHubApiException;
import com.evan.opensourcepulsebe.exception.GitHubRateLimitException;
import com.evan.opensourcepulsebe.github.dto.GitHubIssueItem;
import com.evan.opensourcepulsebe.github.dto.GitHubRepoItem;
import com.evan.opensourcepulsebe.github.dto.GitHubRepositorySearchResponse;
import com.evan.opensourcepulsebe.github.dto.GitHubSearchResponse;
import com.evan.opensourcepulsebe.issue.IssueService;
import com.evan.opensourcepulsebe.repository.GitHubRepository;
import com.evan.opensourcepulsebe.repository.GitHubRepositoryService;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

@ExtendWith(MockitoExtension.class)
class GitHubSyncServiceTest {

    @Mock
    private GitHubClient gitHubClient;

    @Mock
    private GitHubRepositoryService repositoryService;

    @Mock
    private IssueService issueService;

    private final List<Long> recordedSleeps = new ArrayList<>();
    private GitHubSyncService syncService;

    @BeforeEach
    void setUp() {
        recordedSleeps.clear();
        syncService = new GitHubSyncService(gitHubClient, repositoryService, issueService) {
            @Override
            void sleep(long millis) {
                recordedSleeps.add(millis);
            }
        };
        ReflectionTestUtils.setField(syncService, "staleRetentionDays", 7);
    }

    private void discover(GitHubRepository... repositories) {
        List<GitHubRepoItem> items = List.of(repositories).stream()
                .map(repo -> new GitHubRepoItem(
                        repo.getGithubId(),
                        repo.getName(),
                        repo.getOwner() + "/" + repo.getName(),
                        repo.getHtmlUrl(),
                        null,
                        repo.getLanguage(),
                        repo.getStars(),
                        10,
                        new GitHubRepoItem.GitHubOwnerItem(repo.getOwner())))
                .toList();
        when(gitHubClient.searchRepositories("stars:>=1000 archived:false is:public fork:false", "stars", "desc", 100))
                .thenReturn(new GitHubRepositorySearchResponse(false, items));
        when(repositoryService.refreshDiscovered(items)).thenReturn(List.of(repositories));
    }

    @Test
    void emptyDiscovery_neverSearchesAllGitHubOrPrunes() {
        when(gitHubClient.searchRepositories(anyString(), anyString(), anyString(), anyInt()))
                .thenReturn(new GitHubRepositorySearchResponse(false, List.of()));
        syncService.syncBeginnerFriendlyIssues();
        verify(gitHubClient, never()).searchOpenIssues(anyString(), anyString(), anyString(), anyInt(), anyInt());
        verifyNoInteractions(repositoryService, issueService);
    }

    @Test
    @DisplayName("Full single-page sync resolves unique repos, upserts issues, and prunes using sync start time")
    void fullSync_singlePage_prunesAtSyncStartedAt() {
        GitHubIssueItem item1 = issueItem(1L, "spring-projects/spring-boot");
        GitHubIssueItem item2 = issueItem(2L, "spring-projects/spring-boot");
        GitHubRepository repo = repo("spring-projects", "spring-boot");

        discover(repo);
        when(gitHubClient.searchOpenIssues(
                        "is:issue is:open no:assignee comments:1..10 repo:spring-projects/spring-boot",
                        "interactions",
                        "desc",
                        100,
                        1))
                .thenReturn(new GitHubSearchResponse(2, false, List.of(item1, item2)));
        when(issueService.deleteStaleIssues(any(Instant.class))).thenReturn(4);

        Instant before = Instant.now();
        syncService.syncBeginnerFriendlyIssues();
        Instant after = Instant.now();

        verify(repositoryService).refreshDiscovered(anyList());

        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<GitHubIssueItem>> issuesCaptor = ArgumentCaptor.forClass(List.class);
        @SuppressWarnings("unchecked")
        ArgumentCaptor<Map<String, GitHubRepository>> repoCacheCaptor = ArgumentCaptor.forClass(Map.class);
        ArgumentCaptor<Instant> syncTimeCaptor = ArgumentCaptor.forClass(Instant.class);
        verify(issueService).upsertAll(issuesCaptor.capture(), repoCacheCaptor.capture(), syncTimeCaptor.capture());

        assertThat(issuesCaptor.getValue()).containsExactly(item1, item2);
        assertThat(repoCacheCaptor.getValue()).containsEntry("spring-projects/spring-boot", repo);
        assertThat(syncTimeCaptor.getValue()).isBetween(before, after);

        ArgumentCaptor<Instant> pruneCutoffCaptor = ArgumentCaptor.forClass(Instant.class);
        verify(issueService).deleteStaleIssues(pruneCutoffCaptor.capture());
        assertThat(pruneCutoffCaptor.getValue()).isEqualTo(syncTimeCaptor.getValue());
        assertThat(recordedSleeps).isEmpty();
    }

    @Test
    @DisplayName("Multi-page sync pauses between pages, deduplicates by issue id, and stops when total reached")
    void fullSync_multiPage_deduplicatesAndPausesBetweenPages() {
        discover(repo("facebook", "react"));
        GitHubIssueItem page1Item = issueItem(10L, "facebook/react");
        GitHubIssueItem duplicateItem = issueItem(10L, "facebook/react");
        GitHubIssueItem page2Item = issueItem(11L, "facebook/react");

        when(gitHubClient.searchOpenIssues(anyString(), anyString(), anyString(), eq(100), eq(1)))
                .thenReturn(new GitHubSearchResponse(150, false, List.of(page1Item)));
        when(gitHubClient.searchOpenIssues(anyString(), anyString(), anyString(), eq(100), eq(2)))
                .thenReturn(new GitHubSearchResponse(150, false, List.of(duplicateItem, page2Item)));

        syncService.syncBeginnerFriendlyIssues();

        assertThat(recordedSleeps).containsExactly(10_000L);

        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<GitHubIssueItem>> issuesCaptor = ArgumentCaptor.forClass(List.class);
        verify(issueService).upsertAll(issuesCaptor.capture(), anyMap(), any(Instant.class));
        assertThat(issuesCaptor.getValue()).extracting(GitHubIssueItem::id).containsExactly(10L, 11L);
    }

    @Test
    @DisplayName("Empty first page preserves the previous issue snapshot")
    void emptyFirstPage_exitsEarly() {
        discover(repo("owner", "repo"));
        when(gitHubClient.searchOpenIssues(anyString(), anyString(), anyString(), eq(100), eq(1)))
                .thenReturn(new GitHubSearchResponse(0, false, List.of()));

        syncService.syncBeginnerFriendlyIssues();

        verifyNoInteractions(issueService);
    }

    @Test
    @DisplayName("API failure on page 1 aborts sync without persisting or pruning")
    void apiFailureOnFirstPage_abortsWithoutPersisting() {
        discover(repo("owner", "repo"));
        when(gitHubClient.searchOpenIssues(anyString(), anyString(), anyString(), eq(100), eq(1)))
                .thenThrow(new GitHubApiException("502 Bad Gateway"));

        syncService.syncBeginnerFriendlyIssues();

        verifyNoInteractions(issueService);
    }

    @Test
    @DisplayName("API failure on later page persists already fetched issues and prunes with retention fallback")
    void partialSync_usesFallbackRetentionCutoff() {
        GitHubIssueItem item = issueItem(20L, "torvalds/linux");
        when(gitHubClient.searchOpenIssues(anyString(), anyString(), anyString(), eq(100), eq(1)))
                .thenReturn(new GitHubSearchResponse(200, false, List.of(item)));
        when(gitHubClient.searchOpenIssues(anyString(), anyString(), anyString(), eq(100), eq(2)))
                .thenThrow(new GitHubApiException("503 Service Unavailable"));
        discover(repo("torvalds", "linux"));

        syncService.syncBeginnerFriendlyIssues();

        ArgumentCaptor<Instant> syncStartedCaptor = ArgumentCaptor.forClass(Instant.class);
        verify(issueService).upsertAll(anyList(), anyMap(), syncStartedCaptor.capture());

        ArgumentCaptor<Instant> pruneCutoffCaptor = ArgumentCaptor.forClass(Instant.class);
        verify(issueService).deleteStaleIssues(pruneCutoffCaptor.capture());

        Duration delta = Duration.between(pruneCutoffCaptor.getValue(), syncStartedCaptor.getValue());
        assertThat(delta).isEqualTo(Duration.ofDays(7));
    }

    @Test
    @DisplayName("Rate limit retry waits until retryAt + buffer and succeeds on next attempt")
    void rateLimit_retriesWithinWindowAndSucceeds() {
        GitHubIssueItem item = issueItem(30L, "owner/repo");
        when(gitHubClient.searchOpenIssues(anyString(), anyString(), anyString(), eq(100), eq(1)))
                .thenThrow(new GitHubRateLimitException(
                        "rate limited", Instant.now().plusSeconds(10)))
                .thenReturn(new GitHubSearchResponse(1, false, List.of(item)));
        discover(repo("owner", "repo"));

        syncService.syncBeginnerFriendlyIssues();

        verify(gitHubClient, times(2)).searchOpenIssues(anyString(), anyString(), anyString(), eq(100), eq(1));
        assertThat(recordedSleeps).hasSize(1);
        assertThat(recordedSleeps.getFirst()).isBetween(9_000L, 15_000L);
        verify(issueService).upsertAll(anyList(), anyMap(), any(Instant.class));
    }

    @Test
    @DisplayName("Rate limit with past retryAt falls back to 60 second wait")
    void rateLimit_pastRetryAt_fallsBackToSixtySeconds() {
        GitHubIssueItem item = issueItem(31L, "owner/repo");
        when(gitHubClient.searchOpenIssues(anyString(), anyString(), anyString(), eq(100), eq(1)))
                .thenThrow(new GitHubRateLimitException(
                        "rate limited", Instant.now().minusSeconds(10)))
                .thenReturn(new GitHubSearchResponse(1, false, List.of(item)));
        discover(repo("owner", "repo"));

        syncService.syncBeginnerFriendlyIssues();

        assertThat(recordedSleeps).containsExactly(60_000L);
        verify(issueService).upsertAll(anyList(), anyMap(), any(Instant.class));
    }

    @Test
    @DisplayName("Rate limit wait exceeding max allowed duration aborts page without sleeping")
    void rateLimit_waitTooLong_abortsPage() {
        when(gitHubClient.searchRepositories(anyString(), anyString(), anyString(), eq(100)))
                .thenThrow(new GitHubRateLimitException(
                        "rate limited", Instant.now().plusSeconds(600)));

        syncService.syncBeginnerFriendlyIssues();

        assertThat(recordedSleeps).isEmpty();
        verifyNoInteractions(repositoryService, issueService);
    }

    @Test
    @DisplayName("Rate limit exceeding max retries stops retrying after 3 attempts")
    void rateLimit_exceedsMaxRetries_abortsPage() {
        discover(repo("owner", "repo"));
        when(gitHubClient.searchOpenIssues(anyString(), anyString(), anyString(), eq(100), eq(1)))
                .thenThrow(new GitHubRateLimitException(
                        "rate limited", Instant.now().plusSeconds(5)));

        syncService.syncBeginnerFriendlyIssues();

        verify(gitHubClient, times(3)).searchOpenIssues(anyString(), anyString(), anyString(), eq(100), eq(1));
        assertThat(recordedSleeps).hasSize(2);
        verifyNoInteractions(issueService);
    }

    @Test
    @DisplayName("Rejects out-of-scope issues and excludes repositories below the inclusive star floor")
    void onlyEligibleRepositoriesAreSearchedAndPersisted() {
        GitHubIssueItem goodItem = issueItem(40L, "GOOD/repo");
        GitHubIssueItem badItem = issueItem(41L, "bad/repo");
        GitHubRepository goodRepo = repo("good", "repo");
        goodRepo.setStars(1000L);
        GitHubRepository smallRepo = repo("bad", "repo");
        smallRepo.setStars(999L);
        discover(goodRepo, smallRepo);
        when(gitHubClient.searchOpenIssues(
                        "is:issue is:open no:assignee comments:1..10 repo:good/repo", "interactions", "desc", 100, 1))
                .thenReturn(new GitHubSearchResponse(2, false, List.of(goodItem, badItem)));

        syncService.syncBeginnerFriendlyIssues();

        @SuppressWarnings("unchecked")
        ArgumentCaptor<Map<String, GitHubRepository>> repoCacheCaptor = ArgumentCaptor.forClass(Map.class);
        verify(issueService).upsertAll(eq(List.of(goodItem)), repoCacheCaptor.capture(), any(Instant.class));
        assertThat(repoCacheCaptor.getValue()).containsOnlyKeys("good/repo").containsEntry("good/repo", goodRepo);
    }

    @Test
    void searchesEveryGroupBeforeLaterPagesAndRetainsOldIssuesOnIncompleteResults() {
        discover(IntStream.rangeClosed(1, 11)
                .mapToObj(i -> repo("org", "repo" + i))
                .toArray(GitHubRepository[]::new));
        GitHubIssueItem first = issueItem(1L, "org/repo1");
        GitHubIssueItem second = issueItem(2L, "org/repo11");
        when(gitHubClient.searchOpenIssues(anyString(), anyString(), anyString(), anyInt(), anyInt()))
                .thenReturn(new GitHubSearchResponse(101, false, List.of(first)))
                .thenReturn(new GitHubSearchResponse(1, true, List.of(second)))
                .thenReturn(new GitHubSearchResponse(101, false, List.of(first)));

        syncService.syncBeginnerFriendlyIssues();

        ArgumentCaptor<String> queries = ArgumentCaptor.forClass(String.class);
        verify(gitHubClient, times(3))
                .searchOpenIssues(queries.capture(), anyString(), anyString(), anyInt(), anyInt());
        assertThat(queries.getAllValues().getFirst())
                .contains("repo:org/repo10")
                .doesNotContain("repo:org/repo11");
        assertThat(queries.getAllValues().get(1)).endsWith(" repo:org/repo11");
        assertThat(queries.getAllValues().getLast())
                .isEqualTo(queries.getAllValues().getFirst());
        ArgumentCaptor<Instant> started = ArgumentCaptor.forClass(Instant.class);
        ArgumentCaptor<Instant> cutoff = ArgumentCaptor.forClass(Instant.class);
        verify(issueService).upsertAll(eq(List.of(first, second)), anyMap(), started.capture());
        verify(issueService).deleteStaleIssues(cutoff.capture());
        assertThat(Duration.between(cutoff.getValue(), started.getValue())).isEqualTo(Duration.ofDays(7));
    }

    @Test
    @DisplayName("Stops pagination when subsequent page returns null items")
    void pagination_stopsWhenItemsNull() {
        GitHubIssueItem page1Item = issueItem(50L, "owner/repo");
        when(gitHubClient.searchOpenIssues(anyString(), anyString(), anyString(), eq(100), eq(1)))
                .thenReturn(new GitHubSearchResponse(null, false, List.of(page1Item)));
        when(gitHubClient.searchOpenIssues(anyString(), anyString(), anyString(), eq(100), eq(2)))
                .thenReturn(new GitHubSearchResponse(null, false, null));
        discover(repo("owner", "repo"));

        syncService.syncBeginnerFriendlyIssues();

        verify(gitHubClient, times(2)).searchOpenIssues(anyString(), anyString(), anyString(), anyInt(), anyInt());
        verify(issueService).upsertAll(anyList(), anyMap(), any(Instant.class));
        verify(issueService, never()).deleteStaleIssues(null);
    }

    private static GitHubIssueItem issueItem(Long id, String ownerAndName) {
        Instant now = Instant.parse("2026-10-12T12:00:00Z");
        return new GitHubIssueItem(
                id,
                1,
                "Issue " + id,
                "https://github.com/" + ownerAndName + "/issues/1",
                "open",
                "body",
                2,
                "https://api.github.com/repos/" + ownerAndName,
                now,
                now,
                List.of());
    }

    private static GitHubRepository repo(String owner, String name) {
        return GitHubRepository.builder()
                .githubId(100L)
                .owner(owner)
                .name(name)
                .htmlUrl("https://github.com/" + owner + "/" + name)
                .stars(5000L)
                .language("Java")
                .build();
    }
}
