package com.iyagi.iyagipharmacy_back.domain.medication;

import com.iyagi.iyagipharmacy_back.domain.medication.MedicationDoseService.Dose;
import com.iyagi.iyagipharmacy_back.domain.user.entity.User;
import com.iyagi.iyagipharmacy_back.global.response.ApiResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import java.time.Instant;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/medication-profiles/{profileId}/doses")
public class MedicationDoseController {
    private final MedicationDoseService doses;

    public MedicationDoseController(MedicationDoseService doses) {
        this.doses = doses;
    }

    @GetMapping("/next")
    public ApiResponse<NextDose> next(@AuthenticationPrincipal User owner, @PathVariable long profileId) {
        return ApiResponse.success(new NextDose(doses.next(owner, profileId).orElse(null)));
    }

    @PutMapping("/{reminderId}/taken")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void take(@AuthenticationPrincipal User owner, @PathVariable long profileId,
            @PathVariable long reminderId, @Valid @RequestBody TakeRequest request) {
        doses.take(owner, profileId, reminderId, request.scheduledAt());
    }

    public record NextDose(Dose next) { }
    public record TakeRequest(@NotNull Instant scheduledAt) { }
}
