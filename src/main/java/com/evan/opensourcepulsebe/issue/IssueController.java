package com.evan.opensourcepulsebe.issue;

import com.evan.opensourcepulsebe.common.dto.PagedResponse;
import com.evan.opensourcepulsebe.issue.dto.IssueSummaryResponse;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.data.web.PageableDefault;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/issues")
@RequiredArgsConstructor
public class IssueController {

    private final IssueService issueService;

    @GetMapping
    public ResponseEntity<PagedResponse<IssueSummaryResponse>> getIssues(
            @RequestParam(required = false) List<String> language,
            @RequestParam(required = false) List<String> repo,
            @RequestParam(required = false) List<String> difficulty,
            @RequestParam(required = false) List<String> type,
            @RequestParam(required = false) String label,
            @RequestParam(required = false) String search,
            @PageableDefault(size = 20, sort = "githubCreatedAt", direction = Sort.Direction.DESC) Pageable pageable) {
        var filters = new IssueFilters(language, repo, difficulty, type, label, search);
        // Issues can share an update timestamp. Break ties consistently across page boundaries.
        if (pageable.getSort().getOrderFor("id") == null) {
            pageable = PageRequest.of(
                    pageable.getPageNumber(),
                    pageable.getPageSize(),
                    pageable.getSort().and(Sort.by(Sort.Direction.DESC, "id")));
        }
        return ResponseEntity.ok(issueService.searchIssues(filters, pageable));
    }

    @GetMapping("/{id}")
    public ResponseEntity<IssueSummaryResponse> getIssueById(@PathVariable Long id) {
        IssueSummaryResponse issue = issueService.findById(id);
        return ResponseEntity.ok(issue);
    }
}
