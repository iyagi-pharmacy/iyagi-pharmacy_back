package com.iyagi.iyagipharmacy_back.domain.consultation.dto;

import jakarta.validation.constraints.NotNull;

public record ConsultationCreateRequest(@NotNull ConsultationMode mode) {}
