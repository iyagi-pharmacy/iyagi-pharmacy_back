package com.iyagi.iyagipharmacy_back.domain.pickupchat;

import com.iyagi.iyagipharmacy_back.domain.user.entity.User;
import com.iyagi.iyagipharmacy_back.global.response.ApiResponse;
import com.iyagi.iyagipharmacy_back.global.storage.FileStorageService;
import com.iyagi.iyagipharmacy_back.global.exception.BusinessException;
import com.iyagi.iyagipharmacy_back.global.exception.ErrorCode;
import org.springframework.core.io.Resource;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class PickupChatController {
    private final PickupChatService chat;

    private final FileStorageService storage;

    public PickupChatController(PickupChatService chat, FileStorageService storage) {
        this.chat = chat;
        this.storage = storage;
    }

    @GetMapping("/api/chat-rooms")
    public ApiResponse<PickupChatService.RoomPage> list(@AuthenticationPrincipal User user,
            @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "20") int size) {
        return ApiResponse.success(chat.list(user, page, size));
    }

    @GetMapping("/api/reservations/{reservationId}/chat-room")
    public ApiResponse<PickupChatService.RoomDetail> room(@AuthenticationPrincipal User user,
            @PathVariable long reservationId) {
        return ApiResponse.success(chat.byReservation(user, reservationId));
    }

    @GetMapping("/api/chat-rooms/{roomId}/participants/{userId}/profile-image")
    public ResponseEntity<Resource> profileImage(@AuthenticationPrincipal User user,
            @PathVariable long roomId, @PathVariable long userId) {
        String key = chat.profileImageKey(user, roomId, userId);
        MediaType type;
        if (key.endsWith(".png")) {
            type = MediaType.IMAGE_PNG;
        } else if (key.endsWith(".jpg") || key.endsWith(".jpeg")) {
            type = MediaType.IMAGE_JPEG;
        } else {
            throw new BusinessException(ErrorCode.PROFILE_IMAGE_NOT_FOUND);
        }
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).contentType(type).body(storage.load(key));
    }

    @GetMapping("/api/chat-rooms/{roomId}/messages")
    public ApiResponse<PickupChatService.History> history(@AuthenticationPrincipal User user,
            @PathVariable long roomId, @RequestParam(required = false) Long cursor,
            @RequestParam(defaultValue = "50") int size) {
        return ApiResponse.success(chat.history(user, roomId, cursor, size));
    }
}
