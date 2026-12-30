package com.evan.opensourcepulsebe.repository;

import com.evan.opensourcepulsebe.config.CacheNames;
import com.evan.opensourcepulsebe.github.GitHubClient;
import com.evan.opensourcepulsebe.github.dto.GitHubRepoItem;
import com.evan.opensourcepulsebe.repository.mapper.GitHubRepositoryMapper;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.cache.annotation.CacheEvict;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Slf4j
@Service
@RequiredArgsConstructor
public class GitHubRepositoryService {

    private final GitHubRepoRepository repoRepository;
    private final GitHubClient gitHubClient;
    private final GitHubRepositoryMapper repositoryMapper;

    // Search results already contain repository metadata. Match by stable ID across renames.
    @CacheEvict(
            cacheNames = {CacheNames.ISSUE_SEARCH, CacheNames.ISSUE_BY_ID},
            allEntries = true)
    @Transactional
    public List<GitHubRepository> refreshDiscovered(List<GitHubRepoItem> items) {
        List<Long> ids = items.stream().map(GitHubRepoItem::id).toList();
        Map<Long, GitHubRepository> existing = repoRepository.findAllByGithubIdIn(ids).stream()
                .collect(Collectors.toMap(GitHubRepository::getGithubId, Function.identity()));

        List<GitHubRepository> repositories = items.stream()
                .map(item -> {
                    GitHubRepository repo = existing.get(item.id());
                    if (repo == null) {
                        return repositoryMapper.toEntity(item);
                    }
                    repositoryMapper.updateEntity(item, repo);
                    return repo;
                })
                .toList();
        return repoRepository.saveAll(repositories);
    }

    public GitHubRepository findOrFetchByOwnerAndName(String owner, String name) {
        return repoRepository
                .findByOwnerIgnoreCaseAndNameIgnoreCase(owner, name)
                .orElseGet(() -> {
                    log.info("Repository {}/{} not found in DB — fetching from GitHub.", owner, name);
                    GitHubRepoItem repoItem = gitHubClient.fetchRepository(owner, name);
                    // A renamed/transferred repo is redirected to its new owner/name, so it may already be stored.
                    return repoRepository
                            .findByGithubId(repoItem.id())
                            .orElseGet(() -> repoRepository.save(repositoryMapper.toEntity(repoItem)));
                });
    }

    @Transactional(readOnly = true)
    public Optional<GitHubRepository> findByOwnerAndName(String owner, String name) {
        return repoRepository.findByOwnerIgnoreCaseAndNameIgnoreCase(owner, name);
    }

    @Transactional(readOnly = true)
    public Optional<GitHubRepository> findByGithubId(Long githubId) {
        return repoRepository.findByGithubId(githubId);
    }

    @Transactional
    public GitHubRepository save(GitHubRepository repository) {
        return repoRepository.save(repository);
    }
}
