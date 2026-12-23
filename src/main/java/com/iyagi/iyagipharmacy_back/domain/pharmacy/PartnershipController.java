package com.iyagi.iyagipharmacy_back.domain.pharmacy;

import com.iyagi.iyagipharmacy_back.domain.user.entity.User;
import com.iyagi.iyagipharmacy_back.global.exception.BusinessException;
import com.iyagi.iyagipharmacy_back.global.exception.ErrorCode;
import com.iyagi.iyagipharmacy_back.global.response.ApiResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.util.List;
import java.util.Map;
import java.nio.charset.StandardCharsets;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ContentDisposition;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.core.io.Resource;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

/** 약국 개설자의 제휴 신청·조회와 관리자의 심사 API를 제공한다. */
@RestController
public class PartnershipController {
    private final PartnershipService service;

    public PartnershipController(PartnershipService service) {
        this.service = service;
    }

    /** JSON 신청 정보와 두 종류의 증빙 서류를 각각 한 장씩 받는다. */
    @PostMapping(path = "/api/pharmacy-partnerships", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @ResponseStatus(HttpStatus.CREATED)
    public ApiResponse<PartnershipService.Application> apply(
            @AuthenticationPrincipal User user,
            @Valid @RequestPart("application") ApplicationRequest request,
            @RequestPart("pharmacistLicense") List<MultipartFile> licenses,
            @RequestPart("pharmacyRegistration") List<MultipartFile> registrations) {
        if (licenses.size() != 1 || registrations.size() != 1) {
            throw new BusinessException(ErrorCode.PARTNERSHIP_INVALID_FILE);
        }
        return ApiResponse.success(service.apply(user, request, licenses.getFirst(), registrations.getFirst()));
    }

    /** 로그인 사용자의 최근 제휴 신청 상태를 반환한다. 신청 전이면 data는 null이다. */
    @GetMapping("/api/pharmacy-partnerships/me")
    public ApiResponse<PartnershipService.Application> mine(@AuthenticationPrincipal User user) {
        return ApiResponse.success(service.mine(user.getId()));
    }

    /** 대기·반려 상태의 본인 신청을 수정하고, 첨부한 서류만 교체한다. */
    @PutMapping(path = "/api/pharmacy-partnerships/me", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ApiResponse<PartnershipService.Application> resubmit(
            @AuthenticationPrincipal User user,
            @Valid @RequestPart("application") ApplicationRequest request,
            @RequestPart(name = "pharmacistLicense", required = false) List<MultipartFile> licenses,
            @RequestPart(name = "pharmacyRegistration", required = false) List<MultipartFile> registrations) {
        if ((licenses != null && licenses.size() > 1) || (registrations != null && registrations.size() > 1)) {
            throw new BusinessException(ErrorCode.PARTNERSHIP_INVALID_FILE);
        }
        MultipartFile license = licenses == null || licenses.isEmpty() ? null : licenses.getFirst();
        MultipartFile registration = registrations == null || registrations.isEmpty() ? null : registrations.getFirst();
        return ApiResponse.success(service.resubmit(user, request, license, registration));
    }

    /** 대기·반려 신청을 취소하고 신청 이력과 서류를 정리한다. */
    @DeleteMapping("/api/pharmacy-partnerships/me")
    public ApiResponse<Void> cancel(@AuthenticationPrincipal User user) {
        service.cancel(user);
        return ApiResponse.successWithoutData();
    }

    /** 승인된 약국 담당자가 본인의 제휴를 해지한다. */
    @PostMapping("/api/pharmacy-partnerships/me/terminate")
    public ApiResponse<PartnershipService.Application> terminate(@AuthenticationPrincipal User user) {
        return ApiResponse.success(service.terminate(user));
    }

    /** 관리자에게 상태별 신청 목록을 최신순 페이지로 제공한다. */
    @GetMapping("/api/admin/pharmacy-partnerships")
    public ApiResponse<PartnershipService.ApplicationPage> applications(
            @RequestParam(required = false) String status,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size) {
        return ApiResponse.success(service.applications(status, page, size));
    }

    /** 관리자에게 선택한 신청의 영업시간과 심사 상태를 제공한다. */
    @GetMapping("/api/admin/pharmacy-partnerships/{id}")
    public ApiResponse<PartnershipService.Application> detail(@PathVariable long id) {
        return ApiResponse.success(service.detail(id));
    }

    /** 서류는 저장 키를 공개하지 않고 관리자 권한으로만 내려받게 한다. */
    @GetMapping("/api/admin/pharmacy-partnerships/{id}/documents/{kind}")
    public ResponseEntity<Resource> document(@PathVariable long id, @PathVariable String kind) {
        Resource file = service.document(id, kind);
        String extension = file.getFilename() == null ? "" : file.getFilename().toLowerCase();
        MediaType type = extension.endsWith(".pdf") ? MediaType.APPLICATION_PDF
                : extension.endsWith(".png") ? MediaType.IMAGE_PNG
                : extension.endsWith(".jpg") || extension.endsWith(".jpeg") ? MediaType.IMAGE_JPEG
                : MediaType.APPLICATION_OCTET_STREAM;
        String safeName = kind.equals("pharmacist-license") ? "pharmacist-license" : "pharmacy-registration";
        String suffix = type.equals(MediaType.APPLICATION_PDF) ? ".pdf"
                : type.equals(MediaType.IMAGE_PNG) ? ".png"
                : type.equals(MediaType.IMAGE_JPEG) ? ".jpg" : ".bin";
        return ResponseEntity.ok().header(HttpHeaders.CONTENT_DISPOSITION,
                        ContentDisposition.attachment().filename(safeName + suffix, StandardCharsets.UTF_8).build().toString())
                .contentType(type).body(file);
    }

    /** 승인과 약국·담당 계정 연결을 하나의 트랜잭션으로 처리한다. */
    @PostMapping("/api/admin/pharmacy-partnerships/{id}/approve")
    public ApiResponse<PartnershipService.Application> approve(@PathVariable long id) {
        return ApiResponse.success(service.approve(id));
    }

    /** 반려 사유를 저장하고 신청자가 조회할 수 있게 한다. */
    @PostMapping("/api/admin/pharmacy-partnerships/{id}/reject")
    public ApiResponse<PartnershipService.Application> reject(
            @PathVariable long id, @RequestBody RejectionRequest request) {
        return ApiResponse.success(service.reject(id, request.rejectionReason()));
    }

    /** 프론트에서 전송할 제휴 신청 JSON 파트의 계약이다. */
    public record ApplicationRequest(@NotBlank String externalCode, @NotBlank String pharmacyName,
            @NotBlank String pharmacyAddress, @NotBlank String pharmacyPhone,
            @NotNull Map<String, Hours> openingHours, @NotBlank String ownerName,
            @NotBlank String pharmacistLicenseNumber, boolean ownerConfirmed) { }

    /** 휴무 요일은 값을 보내지 않고, 영업 요일만 시작·종료 시각을 보낸다. */
    public record Hours(@NotBlank String opensAt, @NotBlank String closesAt) { }

    /** 반려 사유는 필수다. */
    public record RejectionRequest(String rejectionReason) { }
}
