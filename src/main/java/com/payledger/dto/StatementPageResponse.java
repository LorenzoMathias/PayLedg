package com.payledger.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import org.springframework.data.domain.Page;

import java.util.List;
import java.util.UUID;

@Schema(description = "Paginated account statement response")
public record StatementPageResponse(
        @Schema(description = "Account identifier")
        UUID accountId,

        @Schema(description = "Ledger entries ordered by createdAt descending")
        List<StatementEntryResponse> content,

        @Schema(description = "Current zero-based page index", example = "0")
        int page,

        @Schema(description = "Requested page size", example = "20")
        int size,

        @Schema(description = "Total number of matching ledger entries", example = "42")
        long totalElements,

        @Schema(description = "Total number of pages", example = "3")
        int totalPages,

        @Schema(description = "Whether this is the first page")
        boolean first,

        @Schema(description = "Whether this is the last page")
        boolean last
) {

    public static StatementPageResponse from(UUID accountId, Page<StatementEntryResponse> pageData) {
        return new StatementPageResponse(
                accountId,
                pageData.getContent(),
                pageData.getNumber(),
                pageData.getSize(),
                pageData.getTotalElements(),
                pageData.getTotalPages(),
                pageData.isFirst(),
                pageData.isLast()
        );
    }
}
