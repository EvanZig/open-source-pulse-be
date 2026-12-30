package com.evan.opensourcepulsebe.issue;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import com.evan.opensourcepulsebe.TestcontainersConfiguration;
import com.evan.opensourcepulsebe.repository.GitHubRepository;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.jpa.test.autoconfigure.TestEntityManager;
import org.springframework.context.annotation.Import;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;

@DataJpaTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Import(TestcontainersConfiguration.class)
class IssueRepositoryTest {

    private static final String TEST_LANG_JAVA = "Java";
    private static final String TEST_LANG_PYTHON = "Python";
    private static final String TEST_LABEL = "good-first-issue";

    @Autowired
    private IssueRepository issueRepository;

    @Autowired
    private TestEntityManager entityManager;

    private GitHubRepository javaRepo;
    private GitHubRepository pythonRepo;

    @BeforeEach
    void setUp() {
        javaRepo = persistRepository(1L, "test-org-1", "test-repo-java", TEST_LANG_JAVA);
        pythonRepo = persistRepository(2L, "test-org-2", "test-repo-python", TEST_LANG_PYTHON);
    }

    @Nested
    @DisplayName("Specification Filters (PostgreSQL Criteria Queries)")
    class SpecificationFilterTests {

        @Test
        @DisplayName("hasLabel() queries PostgreSQL text[] array using array_position()")
        void hasLabel_shouldFilterUsingArrayPosition() {
            persistIssue(
                    11L,
                    javaRepo,
                    1,
                    "Fix memory leak",
                    "open",
                    List.of("bug", TEST_LABEL),
                    "Memory leak in connection pool");
            persistIssue(12L, javaRepo, 2, "Docs typo", "open", List.of("documentation"), "Typo in readme");

            // Clear Hibernate 1st-level cache so queries hit real PostgreSQL
            entityManager.clear();

            Page<Issue> result =
                    issueRepository.findAll(IssueSpecification.hasLabel(TEST_LABEL), PageRequest.of(0, 10));

            assertThat(result.getContent()).hasSize(1);
            assertThat(result.getContent().get(0).getTitle()).isEqualTo("Fix memory leak");
            assertThat(result.getContent().get(0).getLabels()).contains(TEST_LABEL);

            // Searching for a non-existent label returns 0
            Page<Issue> emptyResult = issueRepository.findAll(
                    IssueSpecification.hasLabel("non-existent-label-xyz"), PageRequest.of(0, 10));
            assertThat(emptyResult.getContent()).isEmpty();
        }

        @Test
        @DisplayName("hasLanguage() joins repository and matches case-insensitively")
        void hasLanguage_shouldJoinRepositoryAndMatchCaseInsensitively() {
            persistIssue(21L, javaRepo, 1, "Java Issue", "open", List.of(), "Details");
            persistIssue(22L, pythonRepo, 1, "Python Issue", "open", List.of(), "Details");

            entityManager.clear();

            // Case-insensitive query (lowercase "java" matches "Java")
            Page<Issue> result =
                    issueRepository.findAll(IssueSpecification.hasLanguage(List.of("java")), PageRequest.of(0, 10));

            assertThat(result.getContent()).hasSize(1);
            assertThat(result.getContent().get(0).getTitle()).isEqualTo("Java Issue");
            assertThat(result.getContent().get(0).getRepository().getLanguage()).isEqualTo(TEST_LANG_JAVA);
        }

        @Test
        @DisplayName("isOpen() returns only open issues")
        void isOpen_shouldExcludeClosedIssues() {
            Issue openIssue = persistIssue(31L, javaRepo, 1, "Active bug", "open", List.of(), "Active");
            Issue closedIssue = persistIssue(32L, javaRepo, 2, "Resolved bug", "closed", List.of(), "Closed");

            entityManager.clear();

            // Query scoped to the test open issue
            Specification<Issue> openSpec = Specification.where(IssueSpecification.isOpen())
                    .and((root, query, cb) -> cb.equal(root.get("id"), openIssue.getId()));
            Page<Issue> openResult = issueRepository.findAll(openSpec, PageRequest.of(0, 10));
            assertThat(openResult.getContent()).hasSize(1);
            assertThat(openResult.getContent().get(0).getTitle()).isEqualTo("Active bug");

            // Query scoped to the test closed issue (should be excluded by isOpen)
            Specification<Issue> closedSpec = Specification.where(IssueSpecification.isOpen())
                    .and((root, query, cb) -> cb.equal(root.get("id"), closedIssue.getId()));
            Page<Issue> closedResult = issueRepository.findAll(closedSpec, PageRequest.of(0, 10));
            assertThat(closedResult.getContent()).isEmpty();
        }

        @Test
        @DisplayName("containsSearchText() matches title, body, repository, and labels")
        void containsSearchText_shouldMatchInTitleOrBody() {
            persistIssue(41L, javaRepo, 1, "UniqueTitleNpeCrash", "open", List.of(), "Standard log output");
            persistIssue(
                    42L,
                    javaRepo,
                    2,
                    "Feature Request",
                    "open",
                    List.of(),
                    "Please add UniqueBodyIngressConfig to support mesh");
            persistIssue(
                    43L, pythonRepo, 1, "Unrelated python task", "open", List.of("help wanted"), "Nothing unique here");
            persistIssue(44L, javaRepo, 3, "Literal percent", "open", List.of(), "Progress is 100% complete");

            entityManager.clear();

            // Match by title
            Page<Issue> titleMatches =
                    issueRepository.findAll(IssueSpecification.containsSearchText("npecrash"), PageRequest.of(0, 10));
            assertThat(titleMatches.getContent()).extracting(Issue::getTitle).containsExactly("UniqueTitleNpeCrash");

            // Match by bodySnippet
            Page<Issue> bodyMatches = issueRepository.findAll(
                    IssueSpecification.containsSearchText("ingressconfig"), PageRequest.of(0, 10));
            assertThat(bodyMatches.getContent()).extracting(Issue::getTitle).containsExactly("Feature Request");

            Page<Issue> repoMatches = issueRepository.findAll(
                    IssueSpecification.containsSearchText("test-repo-python"), PageRequest.of(0, 10));
            assertThat(repoMatches.getContent()).extracting(Issue::getTitle).containsExactly("Unrelated python task");

            Page<Issue> labelMatches = issueRepository.findAll(
                    IssueSpecification.containsSearchText("help wanted"), PageRequest.of(0, 10));
            assertThat(labelMatches.getContent()).extracting(Issue::getTitle).containsExactly("Unrelated python task");

            Page<Issue> literalMatches =
                    issueRepository.findAll(IssueSpecification.containsSearchText("100%"), PageRequest.of(0, 10));
            assertThat(literalMatches.getContent()).extracting(Issue::getTitle).containsExactly("Literal percent");
        }

        @Test
        void starThresholdAppliesBeforePaginationAndToDirectLookups() {
            pythonRepo.setStars(999L);
            Issue small = persistIssue(1001L, pythonRepo, 1, "Excluded", "open", List.of(), "Body");
            Issue eligible = persistIssue(1002L, javaRepo, 2, "Included", "open", List.of(), "Body");
            entityManager.clear();

            Page<Issue> result =
                    issueRepository.findAll(IssueSpecification.withFilters(IssueFilters.NONE), PageRequest.of(0, 1));
            assertThat(result.getTotalElements()).isEqualTo(1);
            assertThat(result.getTotalPages()).isEqualTo(1);
            assertThat(result.getContent()).extracting(Issue::getId).containsExactly(eligible.getId());
            assertThat(issueRepository.findByIdAndRepositoryStarsGreaterThanEqual(small.getId(), 1000))
                    .isEmpty();
            assertThat(issueRepository.findByIdAndRepositoryStarsGreaterThanEqual(eligible.getId(), 1000))
                    .isPresent();
        }

        @Test
        void filtersAcrossAllRowsBeforeCountingAndPaging() {
            var typescript = persistRepository(3L, "Org", "Web", "TypeScript");
            for (int i = 1; i <= 13; i++) {
                persistIssue(100L + i, javaRepo, i, "Unrelated", "open", List.of(), "Body");
                persistIssue(200L + i, typescript, i, "Match", "open", List.of("bug"), "Body");
            }
            entityManager.clear();

            var spec = IssueSpecification.withFilters(
                    new IssueFilters(List.of("typescript"), null, null, null, null, null));
            var first = issueRepository.findAll(spec, PageRequest.of(0, 12, Sort.by("id")));
            var last = issueRepository.findAll(spec, first.nextPageable());

            assertThat(first.getContent())
                    .hasSize(12)
                    .extracting(Issue::getTitle)
                    .containsOnly("Match");
            assertThat(first.getTotalElements()).isEqualTo(13);
            assertThat(first.getTotalPages()).isEqualTo(2);
            assertThat(last.getContent()).extracting(Issue::getGithubId).containsExactly(213L);
        }

        @Test
        void matchesTypeAliasesBeforePagingWithoutMatchingUnrelatedLabels() {
            persistIssue(401L, javaRepo, 1, "Bug", "open", List.of("skill:systematic-debugging"), "");
            persistIssue(402L, javaRepo, 2, "First", "open", List.of("P2", "Kind/Bug", "type: bug"), "");
            persistIssue(403L, javaRepo, 3, "Second", "open", List.of("enhancement"), "");
            persistIssue(404L, javaRepo, 4, "Third", "open", List.of("feature-request"), "");
            persistIssue(405L, javaRepo, 5, "Fourth", "open", List.of("🐞 bug"), "");
            persistIssue(406L, javaRepo, 6, "Guide", "open", List.of("Documentation"), "");
            persistIssue(407L, javaRepo, 7, "Manual", "open", List.of("type/docs"), "");
            persistIssue(408L, javaRepo, 8, "Unclassified", "open", List.of(), "");
            persistIssue(409L, pythonRepo, 1, "Other language", "open", List.of("type/feature"), "");
            entityManager.clear();

            var filters = new IssueFilters(List.of("Java"), null, null, List.of("Bug", "Feature"), null, null);
            var spec = IssueSpecification.withFilters(filters);
            var first = issueRepository.findAll(spec, PageRequest.of(0, 3, Sort.by("id")));
            assertThat(first.getTotalElements()).isEqualTo(4);
            assertThat(first.getContent()).extracting(Issue::getGithubId).containsExactly(402L, 403L, 404L);
            assertThat(issueRepository.findAll(spec, first.nextPageable()).getContent())
                    .extracting(Issue::getGithubId)
                    .containsExactly(405L);

            var docs = new IssueFilters(null, null, null, List.of("Docs"), null, null);
            assertThat(issueRepository.findAll(IssueSpecification.withFilters(docs)))
                    .extracting(Issue::getGithubId)
                    .containsExactlyInAnyOrder(406L, 407L);
        }

        @Test
        void combinesFilterGroupsAndMatchesAnySelectionWithinEachGroup() {
            var other = persistRepository(3L, "other", "test-repo-java", "Java");
            persistIssue(301L, javaRepo, 1, "First", "open", List.of("bug", "Good First Issue"), "");
            persistIssue(302L, pythonRepo, 1, "Second", "open", List.of("Difficulty: Advanced", "bug"), "");
            persistIssue(303L, other, 1, "Wrong owner", "open", List.of("bug", "beginner"), "");
            persistIssue(304L, javaRepo, 2, "Wrong level", "open", List.of("bug", "not advanced"), "");
            persistIssue(305L, pythonRepo, 2, "Wrong label", "open", List.of("advanced"), "");
            entityManager.clear();

            var filters = new IssueFilters(
                    List.of("Python", "JAVA"),
                    List.of("TEST-ORG-1/test-repo-java", "test-org-2/test-repo-python"),
                    List.of("Advanced", "Beginner"),
                    null,
                    "bug",
                    null);
            var result = issueRepository.findAll(IssueSpecification.withFilters(filters), PageRequest.of(0, 1));
            assertThat(result.getTotalElements()).isEqualTo(2);
            assertThat(result.getTotalPages()).isEqualTo(2);
        }

        @Test
        @DisplayName("withFilters() composes all specifications together")
        void withFilters_shouldCombineAllPredicates() {
            // Target match: open, Java, label good-first-issue, search "atomiccache"
            persistIssue(
                    51L,
                    javaRepo,
                    1,
                    "Implement atomiccache layer",
                    "open",
                    List.of(TEST_LABEL, "enhancement"),
                    "Add cache layer");

            // Non-matches:
            persistIssue(
                    52L,
                    javaRepo,
                    2,
                    "Implement atomiccache layer",
                    "closed", // closed!
                    List.of(TEST_LABEL),
                    "Add cache layer");
            persistIssue(
                    53L,
                    pythonRepo,
                    3,
                    "Implement atomiccache layer",
                    "open", // Python, not Java!
                    List.of(TEST_LABEL),
                    "Add cache layer");
            persistIssue(
                    54L,
                    javaRepo,
                    4,
                    "Implement atomiccache layer",
                    "open", // missing label!
                    List.of("help wanted"),
                    "Add cache layer");
            persistIssue(
                    55L,
                    javaRepo,
                    5,
                    "Other task atomiccache",
                    "open", // missing label!
                    List.of("bug"),
                    "Nothing here");

            entityManager.clear();

            Page<Issue> result = issueRepository.findAll(
                    IssueSpecification.withFilters(new IssueFilters(
                            List.of(TEST_LANG_JAVA), null, null, List.of("Feature"), TEST_LABEL, "atomiccache")),
                    PageRequest.of(0, 10));

            assertThat(result.getContent()).hasSize(1);
            assertThat(result.getContent().get(0).getTitle()).isEqualTo("Implement atomiccache layer");
            assertThat(result.getContent().get(0).getGithubId()).isEqualTo(51L);
        }
    }

    @Nested
    @DisplayName("Custom Queries & Batch Operations")
    class CustomQueryTests {

        @Test
        @DisplayName("findAllByGithubIdIn() batch fetches existing issues")
        void findAllByGithubIdIn_shouldReturnMatchingIssues() {
            persistIssue(61L, javaRepo, 1, "Issue 1", "open", List.of(), "Body 1");
            persistIssue(62L, javaRepo, 2, "Issue 2", "open", List.of(), "Body 2");
            persistIssue(63L, javaRepo, 3, "Issue 3", "open", List.of(), "Body 3");

            entityManager.clear();

            List<Issue> found = issueRepository.findAllByGithubIdIn(List.of(61L, 63L, 999L));

            assertThat(found).extracting(Issue::getGithubId).containsExactlyInAnyOrder(61L, 63L);
        }

        @Test
        @DisplayName("touchLastSeenAt() updates timestamps for specified GitHub IDs in bulk")
        void touchLastSeenAt_shouldUpdateTimestamp() {
            persistIssue(71L, javaRepo, 1, "Issue 1", "open", List.of(), "Body 1");
            persistIssue(72L, javaRepo, 2, "Issue 2", "open", List.of(), "Body 2");

            entityManager.clear();

            Instant newTimestamp = Instant.now().plus(1, ChronoUnit.HOURS);
            int updatedCount = issueRepository.touchLastSeenAt(List.of(71L), newTimestamp);

            assertThat(updatedCount).isEqualTo(1);

            entityManager.clear();
            Issue reloaded1 = issueRepository.findByGithubId(71L).orElseThrow();
            Issue reloaded2 = issueRepository.findByGithubId(72L).orElseThrow();

            assertThat(reloaded1.getLastSeenAt()).isCloseTo(newTimestamp, within(1, ChronoUnit.SECONDS));
            assertThat(reloaded2.getLastSeenAt()).isBefore(newTimestamp);
        }

        @Test
        @DisplayName("deleteByLastSeenAtBefore() removes stale issues older than threshold")
        void deleteByLastSeenAtBefore_shouldDeleteStaleIssues() {
            Instant staleTime = Instant.now().minus(2, ChronoUnit.DAYS);
            Instant freshTime = Instant.now();

            persistIssueWithLastSeen(81L, javaRepo, 1, "Stale Issue", staleTime);
            persistIssueWithLastSeen(82L, javaRepo, 2, "Fresh Issue", freshTime);

            entityManager.clear();

            Instant cutoff = Instant.now().minus(1, ChronoUnit.DAYS);
            int deletedCount = issueRepository.deleteByLastSeenAtBefore(cutoff);

            // Isolated Testcontainers DB: only the one stale fixture should be deleted
            assertThat(deletedCount).isEqualTo(1);

            entityManager.clear();
            assertThat(issueRepository.findByGithubId(81L)).isEmpty();
            assertThat(issueRepository.findByGithubId(82L)).isPresent();
        }
    }

    // --- Test Data Builders ---

    private GitHubRepository persistRepository(Long githubId, String owner, String name, String language) {
        GitHubRepository repo = GitHubRepository.builder()
                .githubId(githubId)
                .owner(owner)
                .name(name)
                .htmlUrl("https://github.com/" + owner + "/" + name)
                .description("Test repository for " + name)
                .stars(1000L)
                .language(language)
                .build();
        return entityManager.persistAndFlush(repo);
    }

    private Issue persistIssue(
            Long githubId,
            GitHubRepository repo,
            int number,
            String title,
            String state,
            List<String> labels,
            String bodySnippet) {
        return persistIssueWithLastSeen(githubId, repo, number, title, state, labels, bodySnippet, Instant.now());
    }

    private Issue persistIssueWithLastSeen(
            Long githubId, GitHubRepository repo, int number, String title, Instant lastSeenAt) {
        return persistIssueWithLastSeen(githubId, repo, number, title, "open", List.of(), "Body", lastSeenAt);
    }

    private Issue persistIssueWithLastSeen(
            Long githubId,
            GitHubRepository repo,
            int number,
            String title,
            String state,
            List<String> labels,
            String bodySnippet,
            Instant lastSeenAt) {
        Instant now = Instant.now();
        Issue issue = Issue.builder()
                .githubId(githubId)
                .repository(repo)
                .number(number)
                .title(title)
                .htmlUrl(repo.getHtmlUrl() + "/issues/" + number)
                .state(state)
                .bodySnippet(bodySnippet)
                .labels(labels)
                .commentsCount(0)
                .githubCreatedAt(now)
                .githubUpdatedAt(now)
                .lastSeenAt(lastSeenAt)
                .build();
        return entityManager.persistAndFlush(issue);
    }
}
