package com.stratum.common.web;

import java.util.Map;

import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;

import com.stratum.common.error.ErrorCode;
import com.stratum.common.error.StratumException;

/**
 * Builds a {@link Pageable} from request parameters against an explicit allow-list of sortable fields.
 * Clients use API field names; the map translates them to entity paths, so sorting can never reach
 * an unindexed or internal column.
 */
public final class PageRequests {

    public static final int MAX_PAGE_SIZE = 100;

    private PageRequests() {
    }

    public static Pageable of(int page, int size, String sort, Map<String, String> sortableFields, Sort defaultSort) {
        if (page < 0) {
            throw new StratumException(ErrorCode.INVALID_REQUEST, "page must be zero or greater");
        }
        if (size < 1 || size > MAX_PAGE_SIZE) {
            throw new StratumException(ErrorCode.INVALID_REQUEST, "size must be between 1 and " + MAX_PAGE_SIZE);
        }
        return PageRequest.of(page, size, parseSort(sort, sortableFields, defaultSort));
    }

    private static Sort parseSort(String sort, Map<String, String> sortableFields, Sort defaultSort) {
        if (sort == null || sort.isBlank()) {
            return defaultSort;
        }
        String[] parts = sort.split(",");
        String property = sortableFields.get(parts[0].trim());
        if (property == null) {
            throw new StratumException(ErrorCode.INVALID_REQUEST,
                    "sort field must be one of " + sortableFields.keySet());
        }
        Sort.Direction direction = Sort.Direction.DESC;
        if (parts.length > 1) {
            direction = Sort.Direction.fromOptionalString(parts[1].trim())
                    .orElseThrow(() -> new StratumException(ErrorCode.INVALID_REQUEST, "sort direction must be asc or desc"));
        }
        // Tie-break on id so paging is deterministic when the primary sort has equal values.
        return Sort.by(direction, property).and(Sort.by(Sort.Direction.DESC, "id"));
    }
}
