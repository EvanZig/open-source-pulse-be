package com.evan.opensourcepulsebe.repository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.evan.opensourcepulsebe.github.GitHubClient;
import com.evan.opensourcepulsebe.github.dto.GitHubRepoItem;
import com.evan.opensourcepulsebe.repository.mapper.GitHubRepositoryMapper;
import java.util.Optional;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class GitHubRepositoryServiceTest {

    @Mock
    private GitHubRepoRepository repoRepository;

    @Mock
    private GitHubClient gitHubClient;

    @Mock
    private GitHubRepositoryMapper repositoryMapper;

    @InjectMocks
    private GitHubRepositoryService service;

    @Test
    @DisplayName("findOrFetchByOwnerAndName returns existing DB repository without calling GitHub")
    void findOrFetch_existingInDb_returnsWithoutGitHubCall() {
        GitHubRepository existing = repo(1L, "facebook", "react");
        when(repoRepository.findByOwnerIgnoreCaseAndNameIgnoreCase("facebook", "react"))
                .thenReturn(Optional.of(existing));

        GitHubRepository result = service.findOrFetchByOwnerAndName("facebook", "react");

        assertThat(result).isSameAs(existing);
        verifyNoInteractions(gitHubClient, repositoryMapper);
    }

    @Test
    @DisplayName("findOrFetchByOwnerAndName fetches from GitHub and saves when absent from DB")
    void findOrFetch_missingInDb_fetchesAndSaves() {
        GitHubRepoItem dto = new GitHubRepoItem(
                10L,
                "spring-boot",
                "spring-projects/spring-boot",
                "https://github.com/spring-projects/spring-boot",
                "desc",
                "Java",
                75_000L,
                500,
                new GitHubRepoItem.GitHubOwnerItem("spring-projects"));
        GitHubRepository mapped = repo(10L, "spring-projects", "spring-boot");

        when(repoRepository.findByOwnerIgnoreCaseAndNameIgnoreCase("spring-projects", "spring-boot"))
                .thenReturn(Optional.empty());
        when(gitHubClient.fetchRepository("spring-projects", "spring-boot")).thenReturn(dto);
        when(repoRepository.findByGithubId(10L)).thenReturn(Optional.empty());
        when(repositoryMapper.toEntity(dto)).thenReturn(mapped);
        when(repoRepository.save(mapped)).thenReturn(mapped);

        GitHubRepository result = service.findOrFetchByOwnerAndName("spring-projects", "spring-boot");

        assertThat(result).isSameAs(mapped);
        verify(repoRepository).save(mapped);
    }

    @Test
    @DisplayName("findOrFetchByOwnerAndName returns existing record by githubId for renamed repositories")
    void findOrFetch_renamedRepo_returnsExistingByGithubId() {
        GitHubRepoItem dto = new GitHubRepoItem(
                42L,
                "new-name",
                "new-org/new-name",
                "https://github.com/new-org/new-name",
                "desc",
                "Java",
                1000L,
                10,
                new GitHubRepoItem.GitHubOwnerItem("new-org"));
        GitHubRepository existingById = repo(42L, "old-org", "old-name");

        when(repoRepository.findByOwnerIgnoreCaseAndNameIgnoreCase("old-org", "old-name"))
                .thenReturn(Optional.empty());
        when(gitHubClient.fetchRepository("old-org", "old-name")).thenReturn(dto);
        when(repoRepository.findByGithubId(42L)).thenReturn(Optional.of(existingById));

        GitHubRepository result = service.findOrFetchByOwnerAndName("old-org", "old-name");

        assertThat(result).isSameAs(existingById);
        verify(repoRepository, never()).save(any());
        verifyNoInteractions(repositoryMapper);
    }

    @Test
    @DisplayName("findByOwnerAndName, findByGithubId, and save delegate to repository")
    void delegationMethods_delegateToRepoRepository() {
        GitHubRepository entity = repo(99L, "org", "name");
        when(repoRepository.findByOwnerIgnoreCaseAndNameIgnoreCase("org", "name"))
                .thenReturn(Optional.of(entity));
        when(repoRepository.findByGithubId(99L)).thenReturn(Optional.of(entity));
        when(repoRepository.save(entity)).thenReturn(entity);

        assertThat(service.findByOwnerAndName("org", "name")).contains(entity);
        assertThat(service.findByGithubId(99L)).contains(entity);
        assertThat(service.save(entity)).isSameAs(entity);
    }

    private static GitHubRepository repo(Long githubId, String owner, String name) {
        return GitHubRepository.builder()
                .githubId(githubId)
                .owner(owner)
                .name(name)
                .htmlUrl("https://github.com/" + owner + "/" + name)
                .stars(1000L)
                .language("Java")
                .build();
    }
}
