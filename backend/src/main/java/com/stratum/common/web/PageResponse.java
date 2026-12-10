package com.stratum.common.web;

import java.util.List;
import java.util.function.Function;

import org.springframework.data.domain.Page;

/** Stable paging envelope; decouples the API shape from Spring Data's serialized Page. */
public record PageResponse<T>(List<T> items, PageMetadata page) {

    public record PageMetadata(int number, int size, long totalItems, int totalPages) {
    }

    public static <E, T> PageResponse<T> of(Page<E> page, Function<E, T> mapper) {
        return new PageResponse<>(
                page.getContent().stream().map(mapper).toList(),
                new PageMetadata(page.getNumber(), page.getSize(), page.getTotalElements(), page.getTotalPages()));
    }
}
