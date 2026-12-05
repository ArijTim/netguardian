package com.netguardian.common.web;

import java.util.List;
import java.util.function.Function;
import org.springframework.data.domain.Page;

/** Paging envelope of the public API: {content, page, size, totalElements, totalPages}. */
public record PageResponse<T>(List<T> content, int page, int size, long totalElements, int totalPages) {

    public static <E, T> PageResponse<T> of(Page<E> page, Function<E, T> mapper) {
        return new PageResponse<>(page.getContent().stream().map(mapper).toList(), page.getNumber(), page.getSize(),
                page.getTotalElements(), Math.max(1, page.getTotalPages()));
    }

    /** Pages an in-memory list (small collections only). */
    public static <T> PageResponse<T> ofList(List<T> all, int page, int size) {
        int s = Math.max(1, Math.min(size, 200));
        int from = Math.min(all.size(), page * s);
        int to = Math.min(all.size(), from + s);
        return new PageResponse<>(all.subList(from, to), page, s, all.size(), Math.max(1, (int) Math.ceil(all.size() / (double) s)));
    }
}
