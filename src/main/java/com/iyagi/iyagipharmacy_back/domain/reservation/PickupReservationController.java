package com.iyagi.iyagipharmacy_back.domain.reservation;

import com.iyagi.iyagipharmacy_back.domain.user.entity.User;
import com.iyagi.iyagipharmacy_back.global.response.ApiResponse;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.core.io.Resource;
import org.springframework.web.bind.annotation.GetMapping;
import java.util.List;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

@RestController
public class PickupReservationController {
    private static final Logger log = LoggerFactory.getLogger(PickupReservationController.class);
    private final PickupReservationService service;

    public PickupReservationController(PickupReservationService service) { this.service = service; }

    @PostMapping(path = "/api/pickup-reservations/payment-preparations", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ApiResponse<PickupReservationService.Preparation> prepare(@AuthenticationPrincipal User user,
            @RequestParam long pharmacyId,
            @RequestParam String pickupAt,
            @RequestParam(required = false) String requestMemo,
            @RequestParam PickupReservationService.Provider paymentProvider,
            @RequestPart("prescription") MultipartFile prescription) {
        log.info("Pickup payment preparation received: userId={}, role={}, pharmacyId={}, provider={}",
                user.getId(), user.getRole(), pharmacyId, paymentProvider);
        LocalDateTime localPickupAt;
        try {
            localPickupAt = OffsetDateTime.parse(pickupAt).atZoneSameInstant(ZoneId.of("Asia/Seoul"))
                    .toLocalDateTime();
        } catch (java.time.format.DateTimeParseException exception) {
            throw new com.iyagi.iyagipharmacy_back.global.exception.BusinessException(
                    com.iyagi.iyagipharmacy_back.global.exception.ErrorCode.INVALID_INPUT);
        }
        return ApiResponse.success(service.prepare(user, pharmacyId, localPickupAt,
                requestMemo, paymentProvider, prescription));
    }

    @PostMapping("/api/pickup-reservations/payment-attempts/{attemptId}/confirm")
    public ApiResponse<PickupReservationService.Confirmation> confirm(@AuthenticationPrincipal User user,
            @PathVariable long attemptId, @RequestBody ConfirmRequest request) {
        return ApiResponse.success(service.confirm(user, attemptId, request.pgToken()));
    }

    @PostMapping("/api/pickup-reservations/payment-attempts/{attemptId}/retry")
    public ApiResponse<PickupReservationService.Preparation> retry(@AuthenticationPrincipal User user,
            @PathVariable long attemptId) {
        return ApiResponse.success(service.retry(user, attemptId));
    }

    public record CancelRequest(String statusReason) { }

    @PostMapping("/api/pickup-reservations/{reservationId}/cancel")
    public ApiResponse<PickupReservationService.Cancelled> cancel(@AuthenticationPrincipal User user,
            @PathVariable long reservationId, @RequestBody(required = false) CancelRequest request) {
        return ApiResponse.success(service.cancel(user, reservationId, request == null ? null : request.statusReason()));
    }

    @GetMapping("/api/pickup-reservations")
    public ApiResponse<PickupReservationService.ReservationPage> mine(@AuthenticationPrincipal User user,
            @RequestParam(required = false) String status,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size) {
        return ApiResponse.success(service.consumerPage(user, status, page, size));
    }

    @GetMapping("/api/pickup-reservations/active")
    public ApiResponse<PickupReservationService.ActiveReservation> active(@AuthenticationPrincipal User user) {
        return ApiResponse.success(service.active(user));
    }

    @GetMapping("/api/pickup-reservations/{reservationId}")
    public ApiResponse<PickupReservationService.ReservationDetail> detail(@AuthenticationPrincipal User user,
            @PathVariable long reservationId) {
        return ApiResponse.success(service.detailView(user, reservationId));
    }

    @GetMapping("/api/pickup-reservations/{reservationId}/prescription")
    public ResponseEntity<Resource> prescription(@AuthenticationPrincipal User user, @PathVariable long reservationId) {
        return ResponseEntity.ok().contentType(MediaType.APPLICATION_OCTET_STREAM)
                .header("Content-Disposition", "attachment; filename=prescription")
                .body(service.prescription(user, reservationId));
    }

    public record ConfirmRequest(String pgToken) { }
}
