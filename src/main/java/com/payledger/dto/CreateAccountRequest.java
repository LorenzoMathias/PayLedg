package com.payledger.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

@Schema(description = "Payload to create a new financial account")
public record CreateAccountRequest(
        @Schema(description = "Full name of the account holder", example = "Maria Silva")
        @NotBlank(message = "Owner name is required")
        @Size(min = 2, max = 255, message = "Owner name must be between 2 and 255 characters")
        String ownerName,

        @Schema(description = "Unique CPF (11 digits) or CNPJ (14 digits), numbers only", example = "12345678901")
        @NotBlank(message = "Document is required")
        @Pattern(
                regexp = "^(\\d{11}|\\d{14})$",
                message = "Document must contain 11 digits (CPF) or 14 digits (CNPJ), numbers only"
        )
        String document
) {
}
