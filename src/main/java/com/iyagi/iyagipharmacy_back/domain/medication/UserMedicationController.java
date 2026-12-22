package com.iyagi.iyagipharmacy_back.domain.medication;

import com.iyagi.iyagipharmacy_back.domain.medication.UserMedicationService.Medication;
import com.iyagi.iyagipharmacy_back.domain.user.entity.User;
import com.iyagi.iyagipharmacy_back.global.response.ApiResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import java.time.LocalDate;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api")
public class UserMedicationController {
    private final UserMedicationService medications;

    public UserMedicationController(UserMedicationService medications) {
        this.medications = medications;
    }

    @GetMapping("/medication-profiles/{profileId}/medications")
    public ApiResponse<List<Medication>> list(@AuthenticationPrincipal User owner, @PathVariable long profileId) {
        return ApiResponse.success(medications.list(owner, profileId));
    }

    @PostMapping("/medication-profiles/{profileId}/medications")
    @ResponseStatus(HttpStatus.CREATED)
    public ApiResponse<Medication> register(@AuthenticationPrincipal User owner, @PathVariable long profileId,
            @Valid @RequestBody RegisterMedicationRequest request) {
        return ApiResponse.success(medications.register(owner, profileId, request.drugId(), request.enteredName(),
                request.startedOn(), request.endedOn(), request.prescribedDays(), request.expiresOn()));
    }

    @DeleteMapping("/medications/{medicationId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(@AuthenticationPrincipal User owner, @PathVariable long medicationId) {
        medications.delete(owner, medicationId);
    }

    public record RegisterMedicationRequest(@Positive Long drugId, @Size(max = 255) String enteredName,
            @NotNull LocalDate startedOn, LocalDate endedOn, @Positive @Max(65535) Integer prescribedDays,
            LocalDate expiresOn) { }
}
