package com.talentlens.ats.api;

import java.util.List;

import com.talentlens.common.error.ApiException;
import com.talentlens.common.error.ProblemTypes;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.http.HttpStatus;

/** Validates client-supplied paging. Sorting is limited to plain columns of the listed entity. */
final class Paging {

    private Paging() {
    }

    static Pageable checked(Pageable pageable, String... sortable) {
        List<String> allowed = List.of(sortable);
        for (Sort.Order order : pageable.getSort()) {
            if (!allowed.contains(order.getProperty())) {
                throw badRequest("Cannot sort by '" + order.getProperty() + "'. Use one of: "
                        + String.join(", ", allowed) + ".");
            }
        }
        if (pageable.getOffset() > Integer.MAX_VALUE - pageable.getPageSize()) {
            throw badRequest("The page number is too large.");
        }
        return pageable;
    }

    private static ApiException badRequest(String detail) {
        return new ApiException(HttpStatus.BAD_REQUEST, ProblemTypes.VALIDATION, "Invalid paging", detail);
    }
}
