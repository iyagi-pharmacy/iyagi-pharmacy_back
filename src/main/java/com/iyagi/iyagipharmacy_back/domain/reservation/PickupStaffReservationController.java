package com.iyagi.iyagipharmacy_back.domain.reservation;

import com.iyagi.iyagipharmacy_back.domain.user.entity.User;
import com.iyagi.iyagipharmacy_back.global.response.ApiResponse;
import java.nio.charset.StandardCharsets;
import org.springframework.core.io.Resource;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class PickupStaffReservationController {
    private final PickupStaffReservationService service;

    public PickupStaffReservationController(PickupStaffReservationService service) { this.service = service; }

    public record CancelRequest(String statusReason) { }

    @PostMapping("/api/staff/pickup-reservations/{reservationId}/cancel")
    public ApiResponse<PickupReservationService.Cancelled> cancel(@AuthenticationPrincipal User user,
            @PathVariable long reservationId, @RequestBody(required = false) CancelRequest request) {
        return ApiResponse.success(service.cancel(user, reservationId, request == null ? null : request.statusReason()));
    }

    @GetMapping("/api/staff/pickup-reservations")
    public ApiResponse<PickupReservationService.ReservationPage> list(@AuthenticationPrincipal User staff,
            @RequestParam(required = false) String status, @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size) {
        return ApiResponse.success(service.list(staff, status, page, size));
    }

    @GetMapping("/api/staff/pickup-reservations/{reservationId}")
    public ApiResponse<PickupStaffReservationService.StaffDetail> detail(@AuthenticationPrincipal User staff,
            @PathVariable long reservationId) {
        return ApiResponse.success(service.detail(staff, reservationId));
    }

    @GetMapping("/api/staff/pickup-reservations/{reservationId}/prescription")
    public ResponseEntity<Resource> prescription(@AuthenticationPrincipal User staff, @PathVariable long reservationId) {
        var file = service.prescription(staff, reservationId);
        return ResponseEntity.ok().contentType(MediaType.parseMediaType(file.mediaType()))
                .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment()
                        .filename(file.fileName(), StandardCharsets.UTF_8).build().toString())
                .body(file.resource());
    }

    public record RejectRequest(String statusReason) { }

    @PostMapping("/api/staff/pickup-reservations/{reservationId}/reject")
    public ApiResponse<PickupStaffReservationService.Rejected> reject(@AuthenticationPrincipal User staff,
            @PathVariable long reservationId, @RequestBody(required = false) RejectRequest request) {
        return ApiResponse.success(service.reject(staff, reservationId, request == null ? null : request.statusReason()));
    }

    @PostMapping("/api/staff/pickup-reservations/{reservationId}/confirm")
    public ApiResponse<PickupStaffReservationService.Confirmed> confirm(@AuthenticationPrincipal User staff,
            @PathVariable long reservationId) {
        return ApiResponse.success(service.confirm(staff, reservationId));
    }

    @PatchMapping("/api/staff/pickup-reservations/{reservationId}/request-memo")
    public ApiResponse<PickupStaffReservationService.UpdatedRequestMemo> updateRequestMemo(
            @AuthenticationPrincipal User staff, @PathVariable long reservationId, @RequestBody RequestMemo request) {
        return ApiResponse.success(service.updateRequestMemo(staff, reservationId, request.requestMemo()));
    }

    public record RequestMemo(@com.fasterxml.jackson.annotation.JsonProperty(required = true) String requestMemo) { }

    @PostMapping("/api/staff/pickup-reservations/{reservationId}/complete")
    public ApiResponse<PickupStaffReservationService.Completed> complete(@AuthenticationPrincipal User staff,
            @PathVariable long reservationId, @RequestBody(required = false) CompleteRequest request) {
        return ApiResponse.success(service.complete(staff, reservationId,
                request == null ? 0 : request.additionalPaymentAmount()));
    }

    public record CompleteRequest(int additionalPaymentAmount) { }
}
