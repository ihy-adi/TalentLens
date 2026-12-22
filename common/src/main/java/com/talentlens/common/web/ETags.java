package com.talentlens.common.web;

import com.talentlens.common.error.ApiException;
import com.talentlens.common.error.ProblemTypes;
import org.springframework.http.HttpStatus;

/** Entity tags built from the JPA version column, for optimistic locking over HTTP. */
public final class ETags {

    private ETags() {
    }

    public static String of(long version) {
        return "\"" + version + "\"";
    }

    /**
     * Checks an optional {@code If-Match} header. A missing header or {@code *} always passes.
     *
     * @throws ApiException 412 when the caller edited an older version
     */
    public static void requireMatch(String ifMatch, long currentVersion) {
        if (ifMatch == null || ifMatch.isBlank()) {
            return;
        }
        String current = of(currentVersion);
        for (String candidate : ifMatch.split(",")) {
            String tag = candidate.strip();
            if (tag.equals("*") || tag.equals(current)) {
                return;
            }
        }
        throw new ApiException(HttpStatus.PRECONDITION_FAILED, ProblemTypes.PRECONDITION_FAILED, "Version conflict",
                "The resource changed since you read it. Fetch it again and retry with the new ETag.");
    }
}
