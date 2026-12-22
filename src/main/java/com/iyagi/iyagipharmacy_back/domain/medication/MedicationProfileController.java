package com.iyagi.iyagipharmacy_back.domain.medication;

import com.iyagi.iyagipharmacy_back.domain.medication.MedicationProfileService.FamilyRelationship;
import com.iyagi.iyagipharmacy_back.domain.medication.MedicationProfileService.Profile;
import com.iyagi.iyagipharmacy_back.domain.user.entity.User;
import com.iyagi.iyagipharmacy_back.global.response.ApiResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/medication-profiles")
public class MedicationProfileController {
    private final MedicationProfileService profiles;

    public MedicationProfileController(MedicationProfileService profiles) {
        this.profiles = profiles;
    }

    @GetMapping
    public ApiResponse<List<Profile>> list(@AuthenticationPrincipal User owner) {
        return ApiResponse.success(profiles.list(owner));
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public ApiResponse<Profile> addFamily(@AuthenticationPrincipal User owner,
            @Valid @RequestBody CreateFamilyRequest request) {
        return ApiResponse.success(profiles.addFamily(owner, request.name(), request.relationship()));
    }

    public record CreateFamilyRequest(
            @NotBlank @Size(max = 100) String name,
            @NotNull FamilyRelationship relationship) { }
}
