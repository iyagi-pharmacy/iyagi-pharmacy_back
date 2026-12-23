package com.iyagi.iyagipharmacy_back.domain.medication;

import com.iyagi.iyagipharmacy_back.domain.medication.UserMedicationService.Medication;
import com.iyagi.iyagipharmacy_back.domain.user.entity.User;
import com.iyagi.iyagipharmacy_back.global.response.ApiResponse;
import com.iyagi.iyagipharmacy_back.global.exception.BusinessException;
import com.iyagi.iyagipharmacy_back.global.exception.ErrorCode;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import java.time.LocalDate;
import java.util.List;
import org.springframework.core.io.Resource;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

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

    @PostMapping(path = "/medication-profiles/{profileId}/medications", consumes = MediaType.APPLICATION_JSON_VALUE)
    @ResponseStatus(HttpStatus.CREATED)
    public ApiResponse<Medication> register(@AuthenticationPrincipal User owner, @PathVariable long profileId,
            @Valid @RequestBody MedicationRequest request) {
        return register(owner, profileId, request, null);
    }

    @PostMapping(path = "/medication-profiles/{profileId}/medications", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @ResponseStatus(HttpStatus.CREATED)
    public ApiResponse<Medication> registerWithImage(@AuthenticationPrincipal User owner, @PathVariable long profileId,
            @Valid @RequestPart("medication") MedicationRequest request,
            @RequestPart(name = "image", required = false) List<MultipartFile> images) {
        return register(owner, profileId, request, singleImage(images));
    }

    @GetMapping("/medications/{medicationId}")
    public ApiResponse<Medication> detail(@AuthenticationPrincipal User owner, @PathVariable long medicationId) {
        return ApiResponse.success(medications.detail(owner, medicationId));
    }

    @PutMapping(path = "/medications/{medicationId}", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ApiResponse<Medication> update(@AuthenticationPrincipal User owner, @PathVariable long medicationId,
            @Valid @RequestBody MedicationRequest request) {
        return update(owner, medicationId, request, null);
    }

    @PutMapping(path = "/medications/{medicationId}", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ApiResponse<Medication> updateWithImage(@AuthenticationPrincipal User owner, @PathVariable long medicationId,
            @Valid @RequestPart("medication") MedicationRequest request,
            @RequestPart(name = "image", required = false) List<MultipartFile> images) {
        return update(owner, medicationId, request, singleImage(images));
    }

    private ApiResponse<Medication> update(User owner, long medicationId, MedicationRequest request, MultipartFile image) {
        return ApiResponse.success(medications.update(owner, medicationId, request.drugId(), request.enteredName(),
                request.startedOn(), request.endedOn(), request.prescribedDays(), request.expiresOn(), image,
                Boolean.TRUE.equals(request.removeImage())));
    }

    private MultipartFile singleImage(List<MultipartFile> images) {
        if (images != null && images.size() > 1) {
            throw new BusinessException(ErrorCode.INVALID_MEDICATION_IMAGE);
        }
        return images == null || images.isEmpty() ? null : images.getFirst();
    }

    @GetMapping("/medications/{medicationId}/image")
    public ResponseEntity<Resource> image(@AuthenticationPrincipal User owner, @PathVariable long medicationId) {
        var image = medications.image(owner, medicationId);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).contentType(image.contentType())
                .body(image.resource());
    }

    private ApiResponse<Medication> register(User owner, long profileId, MedicationRequest request,
            MultipartFile image) {
        return ApiResponse.success(medications.register(owner, profileId, request.drugId(), request.enteredName(),
                request.startedOn(), request.endedOn(), request.prescribedDays(), request.expiresOn(), image));
    }

    @DeleteMapping("/medications/{medicationId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(@AuthenticationPrincipal User owner, @PathVariable long medicationId) {
        medications.delete(owner, medicationId);
    }

    public record MedicationRequest(@Positive Long drugId, @Size(max = 255) String enteredName,
            @NotNull LocalDate startedOn, LocalDate endedOn, @Positive @Max(65535) Integer prescribedDays,
            LocalDate expiresOn, Boolean removeImage) { }
}
