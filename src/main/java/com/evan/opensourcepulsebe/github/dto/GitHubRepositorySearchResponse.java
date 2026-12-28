package com.evan.opensourcepulsebe.github.dto;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;

import java.util.List;

@JsonIgnoreProperties(ignoreUnknown = true)
public record GitHubRepositorySearchResponse(
        @JsonProperty("incomplete_results") boolean incompleteResults,
        List<GitHubRepoItem> items
) {}
