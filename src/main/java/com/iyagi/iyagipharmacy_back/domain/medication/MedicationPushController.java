package com.iyagi.iyagipharmacy_back.domain.medication;

import com.iyagi.iyagipharmacy_back.domain.medication.MedicationPushGateway.PushResult;
import com.iyagi.iyagipharmacy_back.domain.medication.MedicationPushSubscriptionService.SubscriptionView;
import com.iyagi.iyagipharmacy_back.domain.user.entity.User;
import com.iyagi.iyagipharmacy_back.global.exception.BusinessException;
import com.iyagi.iyagipharmacy_back.global.exception.ErrorCode;
import com.iyagi.iyagipharmacy_back.global.response.ApiResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/web-push")
public class MedicationPushController {
    private final MedicationPushGateway gateway;
    private final MedicationPushSubscriptionService subscriptions;

    public MedicationPushController(MedicationPushGateway gateway, MedicationPushSubscriptionService subscriptions) {
        this.gateway = gateway;
        this.subscriptions = subscriptions;
    }

    @GetMapping("/public-key")
    public ApiResponse<PublicKeyView> publicKey() {
        return ApiResponse.success(new PublicKeyView(gateway.publicKey()));
    }

    @PutMapping("/subscriptions")
    public ApiResponse<SubscriptionView> register(@AuthenticationPrincipal User owner,
            @Valid @RequestBody SubscribeRequest request) {
        return ApiResponse.success(subscriptions.register(owner, request.endpoint(),
                request.keys().p256dh(), request.keys().auth()));
    }

    @DeleteMapping("/subscriptions/{subscriptionId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void unregister(@AuthenticationPrincipal User owner, @PathVariable long subscriptionId) {
        subscriptions.unregister(owner, subscriptionId);
    }

    @PostMapping("/subscriptions/{subscriptionId}/test")
    public ApiResponse<TestResult> test(@AuthenticationPrincipal User owner, @PathVariable long subscriptionId) {
        if (subscriptions.test(owner, subscriptionId) == PushResult.EXPIRED) {
            throw new BusinessException(ErrorCode.WEB_PUSH_SUBSCRIPTION_EXPIRED);
        }
        return ApiResponse.success(new TestResult(true));
    }

    public record SubscribeRequest(@NotBlank @Size(max = 2048) String endpoint, @NotNull @Valid BrowserKeys keys) { }
    public record BrowserKeys(@NotBlank @Size(max = 128) String p256dh, @NotBlank @Size(max = 64) String auth) { }
    public record PublicKeyView(String publicKey) { }
    public record TestResult(boolean accepted) { }
}
