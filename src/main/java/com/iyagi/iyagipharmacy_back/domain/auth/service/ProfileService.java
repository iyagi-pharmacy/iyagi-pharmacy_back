package com.iyagi.iyagipharmacy_back.domain.auth.service;

import com.iyagi.iyagipharmacy_back.domain.auth.dto.ProfileUpdateRequest;
import com.iyagi.iyagipharmacy_back.domain.region.repository.RegionRepository;
import com.iyagi.iyagipharmacy_back.domain.user.entity.User;
import com.iyagi.iyagipharmacy_back.domain.user.repository.UserRepository;
import com.iyagi.iyagipharmacy_back.global.exception.BusinessException;
import com.iyagi.iyagipharmacy_back.global.exception.ErrorCode;
import com.iyagi.iyagipharmacy_back.global.storage.FileStorageService;
import com.iyagi.iyagipharmacy_back.global.storage.ImageUploadValidator;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.multipart.MultipartFile;

/** 로그인한 사용자의 마이페이지 정보와 선택 사진을 함께 수정한다. */
@Service
public class ProfileService {
    private final UserRepository users;
    private final RegionRepository regions;
    private final FileStorageService storage;

    public ProfileService(UserRepository users, RegionRepository regions, FileStorageService storage) {
        this.users = users;
        this.regions = regions;
        this.storage = storage;
    }

    /** 입력 전체를 확인한 뒤 인증된 계정에 저장하고 갱신한 정보를 반환한다. */
    @Transactional
    public User update(Long userId, ProfileUpdateRequest request, MultipartFile image) {
        String nickname = SignupService.validateNickname(request.nickname());
        String regionCode = request.regionCode().strip();
        if (!regionCode.matches("[0-9]{5}") || !regions.existsById(regionCode)) {
            throw new BusinessException(ErrorCode.INVALID_REGION_CODE);
        }
        if (image != null) {
            ImageUploadValidator.validate(image, ErrorCode.INVALID_PROFILE_IMAGE);
        }

        User user = users.findForProfileUpdate(userId)
                .orElseThrow(() -> new BusinessException(ErrorCode.UNAUTHENTICATED));
        if (users.existsByNicknameAndIdNot(nickname, userId)) {
            throw new BusinessException(ErrorCode.SIGNUP_DUPLICATE_NICKNAME);
        }

        user.updateProfile(nickname, request.phoneNumber().replace("-", ""), regionCode);
        if (image != null) {
            replaceImage(user, image);
        }
        try {
            users.flush();
        } catch (DataIntegrityViolationException exception) {
            if (SignupService.isDuplicateNickname(exception)) {
                throw new BusinessException(ErrorCode.SIGNUP_DUPLICATE_NICKNAME);
            }
            throw exception;
        }
        return user;
    }

    /** 커밋되면 이전 사진을, 롤백되면 새 사진을 정리해 DB가 참조하는 파일을 보존한다. */
    private void replaceImage(User user, MultipartFile image) {
        String previousKey = user.getProfileImageStorageKey();
        String newKey = storage.store(image, "profile-images").storageKey();
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCompletion(int status) {
                if (status == STATUS_COMMITTED && previousKey != null) {
                    storage.delete(previousKey);
                } else if (status == STATUS_ROLLED_BACK) {
                    storage.delete(newKey);
                }
            }
        });
        user.setProfileImageStorageKey(newKey);
    }
}
