package com.evan.opensourcepulsebe.github;

import com.evan.opensourcepulsebe.exception.GitHubApiException;
import com.evan.opensourcepulsebe.exception.GitHubRateLimitException;
import com.evan.opensourcepulsebe.github.dto.GitHubIssueItem;
import com.evan.opensourcepulsebe.github.dto.GitHubSearchResponse;
import com.evan.opensourcepulsebe.issue.IssueService;
import com.evan.opensourcepulsebe.repository.GitHubRepository;
import com.evan.opensourcepulsebe.repository.GitHubRepositoryService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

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
        ReflectionTestUtils.setField(syncService, "githubApiToken", "ghp_test_token");
        ReflectionTestUtils.setField(syncService, "staleRetentionDays", 7);
    }

    @Test
    @DisplayName("Full single-page sync resolves unique repos, upserts issues, and prunes using sync start time")
    void fullSync_singlePage_prunesAtSyncStartedAt() {
        GitHubIssueItem item1 = issueItem(1L, "spring-projects/spring-boot");
        GitHubIssueItem item2 = issueItem(2L, "spring-projects/spring-boot");
        GitHubRepository repo = repo("spring-projects", "spring-boot");

        when(gitHubClient.searchOpenIssues(anyString(), eq("interactions"), eq("desc"), eq(100), eq(1)))
                .thenReturn(new GitHubSearchResponse(2, false, List.of(item1, item2)));
        when(repositoryService.findOrFetchByOwnerAndName("spring-projects", "spring-boot"))
                .thenReturn(repo);
        when(issueService.deleteStaleIssues(any(Instant.class))).thenReturn(4);

        Instant before = Instant.now();
        syncService.syncBeginnerFriendlyIssues();
        Instant after = Instant.now();

        verify(repositoryService, times(1)).findOrFetchByOwnerAndName("spring-projects", "spring-boot");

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
        ReflectionTestUtils.setField(syncService, "githubApiToken", "");
        GitHubIssueItem page1Item = issueItem(10L, "facebook/react");
        GitHubIssueItem duplicateItem = issueItem(10L, "facebook/react");
        GitHubIssueItem page2Item = issueItem(11L, "facebook/react");

        when(gitHubClient.searchOpenIssues(anyString(), anyString(), anyString(), eq(100), eq(1)))
                .thenReturn(new GitHubSearchResponse(150, false, List.of(page1Item)));
        when(gitHubClient.searchOpenIssues(anyString(), anyString(), anyString(), eq(100), eq(2)))
                .thenReturn(new GitHubSearchResponse(150, false, List.of(duplicateItem, page2Item)));
        when(repositoryService.findOrFetchByOwnerAndName("facebook", "react"))
                .thenReturn(repo("facebook", "react"));

        syncService.syncBeginnerFriendlyIssues();

        assertThat(recordedSleeps).containsExactly(10_000L);

        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<GitHubIssueItem>> issuesCaptor = ArgumentCaptor.forClass(List.class);
        verify(issueService).upsertAll(issuesCaptor.capture(), anyMap(), any(Instant.class));
        assertThat(issuesCaptor.getValue()).extracting(GitHubIssueItem::id).containsExactly(10L, 11L);
    }

    @Test
    @DisplayName("Empty first page exits early without calling repository or issue services")
    void emptyFirstPage_exitsEarly() {
        when(gitHubClient.searchOpenIssues(anyString(), anyString(), anyString(), eq(100), eq(1)))
                .thenReturn(new GitHubSearchResponse(0, false, List.of()));

        syncService.syncBeginnerFriendlyIssues();

        verifyNoInteractions(repositoryService, issueService);
    }

    @Test
    @DisplayName("API failure on page 1 aborts sync without persisting or pruning")
    void apiFailureOnFirstPage_abortsWithoutPersisting() {
        when(gitHubClient.searchOpenIssues(anyString(), anyString(), anyString(), eq(100), eq(1)))
                .thenThrow(new GitHubApiException("502 Bad Gateway"));

        syncService.syncBeginnerFriendlyIssues();

        verifyNoInteractions(repositoryService, issueService);
    }

    @Test
    @DisplayName("API failure on later page persists already fetched issues and prunes with retention fallback")
    void partialSync_usesFallbackRetentionCutoff() {
        GitHubIssueItem item = issueItem(20L, "torvalds/linux");
        when(gitHubClient.searchOpenIssues(anyString(), anyString(), anyString(), eq(100), eq(1)))
                .thenReturn(new GitHubSearchResponse(200, false, List.of(item)));
        when(gitHubClient.searchOpenIssues(anyString(), anyString(), anyString(), eq(100), eq(2)))
                .thenThrow(new GitHubApiException("503 Service Unavailable"));
        when(repositoryService.findOrFetchByOwnerAndName("torvalds", "linux"))
                .thenReturn(repo("torvalds", "linux"));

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
                .thenThrow(new GitHubRateLimitException("rate limited", Instant.now().plusSeconds(10)))
                .thenReturn(new GitHubSearchResponse(1, false, List.of(item)));
        when(repositoryService.findOrFetchByOwnerAndName("owner", "repo"))
                .thenReturn(repo("owner", "repo"));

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
                .thenThrow(new GitHubRateLimitException("rate limited", Instant.now().minusSeconds(10)))
                .thenReturn(new GitHubSearchResponse(1, false, List.of(item)));
        when(repositoryService.findOrFetchByOwnerAndName("owner", "repo"))
                .thenReturn(repo("owner", "repo"));

        syncService.syncBeginnerFriendlyIssues();

        assertThat(recordedSleeps).containsExactly(60_000L);
        verify(issueService).upsertAll(anyList(), anyMap(), any(Instant.class));
    }

    @Test
    @DisplayName("Rate limit wait exceeding max allowed duration aborts page without sleeping")
    void rateLimit_waitTooLong_abortsPage() {
        when(gitHubClient.searchOpenIssues(anyString(), anyString(), anyString(), eq(100), eq(1)))
                .thenThrow(new GitHubRateLimitException("rate limited", Instant.now().plusSeconds(600)));

        syncService.syncBeginnerFriendlyIssues();

        assertThat(recordedSleeps).isEmpty();
        verifyNoInteractions(repositoryService, issueService);
    }

    @Test
    @DisplayName("Rate limit exceeding max retries stops retrying after 3 attempts")
    void rateLimit_exceedsMaxRetries_abortsPage() {
        when(gitHubClient.searchOpenIssues(anyString(), anyString(), anyString(), eq(100), eq(1)))
                .thenThrow(new GitHubRateLimitException("rate limited", Instant.now().plusSeconds(5)));

        syncService.syncBeginnerFriendlyIssues();

        verify(gitHubClient, times(3)).searchOpenIssues(anyString(), anyString(), anyString(), eq(100), eq(1));
        assertThat(recordedSleeps).hasSize(2);
        verifyNoInteractions(repositoryService, issueService);
    }

    @Test
    @DisplayName("Repository resolution failure skips broken repo while still upserting remaining repos")
    void repositoryResolutionFailure_skipsFailedRepoOnly() {
        GitHubIssueItem goodItem = issueItem(40L, "good/repo");
        GitHubIssueItem badItem = issueItem(41L, "bad/repo");
        GitHubRepository goodRepo = repo("good", "repo");

        when(gitHubClient.searchOpenIssues(anyString(), anyString(), anyString(), eq(100), eq(1)))
                .thenReturn(new GitHubSearchResponse(2, false, List.of(goodItem, badItem)));
        when(repositoryService.findOrFetchByOwnerAndName("good", "repo")).thenReturn(goodRepo);
        when(repositoryService.findOrFetchByOwnerAndName("bad", "repo"))
                .thenThrow(new GitHubApiException("404 Not Found"));

        syncService.syncBeginnerFriendlyIssues();

        @SuppressWarnings("unchecked")
        ArgumentCaptor<Map<String, GitHubRepository>> repoCacheCaptor = ArgumentCaptor.forClass(Map.class);
        verify(issueService).upsertAll(anyList(), repoCacheCaptor.capture(), any(Instant.class));
        assertThat(repoCacheCaptor.getValue())
                .containsOnlyKeys("good/repo")
                .containsEntry("good/repo", goodRepo);
    }

    @Test
    @DisplayName("Stops pagination when subsequent page returns null items")
    void pagination_stopsWhenItemsNull() {
        GitHubIssueItem page1Item = issueItem(50L, "owner/repo");
        when(gitHubClient.searchOpenIssues(anyString(), anyString(), anyString(), eq(100), eq(1)))
                .thenReturn(new GitHubSearchResponse(null, false, List.of(page1Item)));
        when(gitHubClient.searchOpenIssues(anyString(), anyString(), anyString(), eq(100), eq(2)))
                .thenReturn(new GitHubSearchResponse(null, false, null));
        when(repositoryService.findOrFetchByOwnerAndName("owner", "repo"))
                .thenReturn(repo("owner", "repo"));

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
                List.of()
        );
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
