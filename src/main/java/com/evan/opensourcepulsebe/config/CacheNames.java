package com.evan.opensourcepulsebe.config;

public final class CacheNames {

    // v2 excluded small repositories. v3 search also matches repository names and labels.
    public static final String ISSUE_SEARCH = "issueSearch:v3";
    public static final String ISSUE_BY_ID = "issueById:v2";

    private CacheNames() {
    }
}
