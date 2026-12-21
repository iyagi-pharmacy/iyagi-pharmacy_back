package com.iyagi.iyagipharmacy_back.domain.consultation.controller;

import com.iyagi.iyagipharmacy_back.domain.consultation.service.PhotoFiles;
import com.iyagi.iyagipharmacy_back.domain.user.entity.User;
import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/files")
public class PhotoFileController {
    private final PhotoFiles photos;

    public PhotoFileController(PhotoFiles photos) { this.photos = photos; }

    // 1. 로그인한 사용자를 소유자로 등록하고 파일 ID와 5분간 유효한 업로드 URL을 발급한다.
    @PostMapping("/upload-requests")
    @ResponseStatus(HttpStatus.CREATED)
    public PhotoFiles.Ticket request(@AuthenticationPrincipal User user, @RequestBody PhotoFiles.Request request) {
        return photos.request(user.getId(), request);
    }

    // 2. 발급받은 URL로 전송한 이미지 바이트를 요청 본문에서 직접 읽는다.
    @PutMapping("/{id}/content")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void upload(@AuthenticationPrincipal User user, @PathVariable long id,
                       @RequestParam(defaultValue = "") String signature, HttpServletRequest request) throws IOException {
        photos.upload(user.getId(), id, signature, request.getContentType(), request.getInputStream());
    }

    // 3. 저장된 사진을 다시 검증한 뒤 파일 ID와 완료 상태만 반환한다.
    @PostMapping("/{id}/complete")
    public Map<String, Object> complete(@AuthenticationPrincipal User user, @PathVariable long id) {
        photos.complete(user.getId(), id);
        return Map.of("fileId",id,"status","VERIFIED");
    }
}
