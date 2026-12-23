package com.iyagi.iyagipharmacy_back.domain.auth.service;

import com.iyagi.iyagipharmacy_back.domain.auth.dto.SignupRequest;
import com.iyagi.iyagipharmacy_back.domain.region.repository.RegionRepository;
import com.iyagi.iyagipharmacy_back.domain.user.entity.User;
import com.iyagi.iyagipharmacy_back.domain.user.entity.UserConsent;
import com.iyagi.iyagipharmacy_back.domain.user.repository.UserConsentRepository;
import com.iyagi.iyagipharmacy_back.domain.user.repository.UserRepository;
import com.iyagi.iyagipharmacy_back.global.exception.BusinessException;
import com.iyagi.iyagipharmacy_back.global.exception.ErrorCode;
import com.iyagi.iyagipharmacy_back.global.storage.FileStorageService;
import com.iyagi.iyagipharmacy_back.global.storage.ImageUploadValidator;
import com.iyagi.iyagipharmacy_back.domain.user.repository.SocialAccountRepository;
import com.iyagi.iyagipharmacy_back.domain.auth.dto.SocialIdentity;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.Locale;
import java.util.regex.Pattern;
import org.hibernate.exception.ConstraintViolationException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.multipart.MultipartFile;

/** 기본 회원가입 규칙을 적용하고 사용자, 약관 동의, 선택 사진을 함께 처리한다. */
@Service
public class SignupService {

    // BCrypt의 입력 한도는 글자 수가 아닌 UTF-8 바이트 수를 기준으로 한다.
    private static final int BCRYPT_MAX_BYTES = 72;
    private static final Pattern WHITESPACE = Pattern.compile("\\s", Pattern.UNICODE_CHARACTER_CLASS);

    private final UserRepository users;
    private final UserConsentRepository userConsents;
    private final PasswordEncoder passwordEncoder;
    private final FileStorageService storage;
    private final SignupEmailVerificationService emailVerification;
    private final RegionRepository regions;
    private final SocialAccountRepository socialAccounts;

    public SignupService(UserRepository users, UserConsentRepository userConsents, PasswordEncoder passwordEncoder,
                         FileStorageService storage, SignupEmailVerificationService emailVerification,
                         RegionRepository regions, SocialAccountRepository socialAccounts) {
        this.socialAccounts = socialAccounts;
        this.users = users;
        this.userConsents = userConsents;
        this.passwordEncoder = passwordEncoder;
        this.storage = storage;
        this.emailVerification = emailVerification;
        this.regions = regions;
    }

    /** 가입과 같은 공백 규칙을 적용해 닉네임 등록 여부를 조회한다. */
    @Transactional(readOnly = true)
    public boolean isNicknameAvailable(String input) {
        return !users.existsByNickname(validateNickname(input));
    }

    /** 대소문자와 양끝 공백을 정리한 아이디로 사용 가능 여부를 확인한다. */
    @Transactional(readOnly = true)
    public boolean isLoginIdAvailable(String input) {
        return !users.existsByLoginId(normalizeLoginId(input));
    }

    /** 가입 정보와 동의 기록을 한 트랜잭션에서 저장한다. 사진이 있으면 저장 키를 사용자에 연결한다. */
    @Transactional
    public void signup(SignupRequest request, MultipartFile profileImage, SocialIdentity pendingSocial) {
        // 가입과 중복 검사에서 동일한 값을 사용하도록 아이디와 이메일을 정규화한다.
        String loginId = normalizeLoginId(request.loginId());
        String email = SignupEmailVerificationService.normalizeEmail(request.email());
        String fullName = request.fullName().strip();
        String nickname = validateNickname(request.nickname());
        LocalDate birthDate;
        try {
            birthDate = LocalDate.parse(request.birthDate());
        } catch (DateTimeParseException exception) {
            throw new BusinessException(ErrorCode.INVALID_INPUT);
        }
        int age = User.ageInKorea(birthDate);
        if (age < 1 || age > 120) {
            throw new BusinessException(ErrorCode.INVALID_INPUT);
        }
        // 가입 화면에서 내려준 현존 시·군·구 코드만 저장한다.
        String regionCode = request.regionCode().strip();
        if (!regionCode.matches("[0-9]{5}") || !regions.existsById(regionCode)) {
            throw new BusinessException(ErrorCode.INVALID_REGION_CODE);
        }
        if (fullName.codePointCount(0, fullName.length()) < 2) {
            throw new BusinessException(ErrorCode.INVALID_FULL_NAME);
        }
        // 정규화 후의 길이, 해시에 전달할 비밀번호 크기, 필수 약관 두 종류를 확인한다.
        if (request.password().getBytes(StandardCharsets.UTF_8).length > BCRYPT_MAX_BYTES
                || request.consents().stream().map(SignupRequest.Consent::type).distinct().count() != 2) {
            throw new BusinessException(ErrorCode.INVALID_INPUT);
        }

        // 이미 등록된 계정은 사진과 비밀번호 해시를 처리하기 전에 중복으로 응답한다.
        if (users.existsByLoginId(loginId)) {
            throw new BusinessException(ErrorCode.SIGNUP_DUPLICATE_LOGIN_ID);
        }
        if (users.existsByNickname(nickname)) {
            throw new BusinessException(ErrorCode.SIGNUP_DUPLICATE_NICKNAME);
        }
        // 이메일 소유를 확인한 요청에 한해 최종 중복 여부를 검사한다.
        emailVerification.consumeToken(email, request.emailVerificationToken());
        if (users.existsByEmail(email)) {
            throw new BusinessException(ErrorCode.SIGNUP_DUPLICATE_EMAIL);
        }
        if (profileImage != null) {
            ImageUploadValidator.validate(profileImage, ErrorCode.INVALID_PROFILE_IMAGE);
        }

        // 비밀번호 원문 대신 해시를 저장하고, 사용자 PK를 기준으로 약관 동의를 연결한다.
        User user = new User(loginId, email, passwordEncoder.encode(request.password()),
                fullName, nickname, birthDate, request.gender(),
                request.phoneNumber().replace("-", ""), regionCode);
        saveUser(user);
        // 소셜 계정 연결도 가입 트랜잭션에 포함해 연결에 실패하면 새 회원 저장까지 롤백한다.
        if (pendingSocial != null) {
            socialAccounts.link(user.getId(), pendingSocial);
        }

        // 같은 요청에서 동의한 두 약관에는 같은 서버 시각을 기록한다.
        Instant consentedAt = Instant.now();
        userConsents.saveAll(request.consents().stream()
                .map(consent -> new UserConsent(user, consent.type(), consent.documentVersion().strip(), consentedAt))
                .toList());
        if (profileImage != null) {
            attachProfileImage(user, profileImage);
        }
    }

    /** 아이디 조회와 가입에서 같은 기준으로 공백, 대소문자, 길이를 처리한다. */
    private String normalizeLoginId(String input) {
        if (input == null || input.isBlank() || input.length() > 64) {
            throw new BusinessException(ErrorCode.INVALID_INPUT);
        }
        String loginId = input.strip().toLowerCase(Locale.ROOT);
        if (loginId.length() > 64) {
            throw new BusinessException(ErrorCode.INVALID_INPUT);
        }
        return loginId;
    }

    /** 앞뒤나 글자 사이에 공백이 있으면 입력을 거절하고, 통과한 문자열을 그대로 사용한다. */
    static String validateNickname(String input) {
        if (input == null || input.isEmpty() || input.codePointCount(0, input.length()) > 50
                || WHITESPACE.matcher(input).find()) {
            throw new BusinessException(ErrorCode.INVALID_NICKNAME);
        }
        return input;
    }

    /** 이미지 파일을 먼저 보관하고 등록 트랜잭션이 취소될 경우 파일을 정리한다. */
    private void attachProfileImage(User user, MultipartFile image) {
        String key = storage.store(image, "profile-images").storageKey();
        // 서비스 메서드가 반환된 뒤 커밋에 실패하는 경우도 처리할 수 있도록 완료 콜백을 등록한다.
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCompletion(int status) {
                if (status == STATUS_ROLLED_BACK) {
                    storage.delete(key);
                }
            }
        });
        user.setProfileImageStorageKey(key);
    }

    /** 유니크 제약 위반이 이 메서드 안에서 발생하도록 저장과 flush를 함께 실행한다. */
    private void saveUser(User user) {
        try {
            users.saveAndFlush(user);
        } catch (DataIntegrityViolationException exception) {
            // 동시 가입이 중복 조회를 통과했다면 DB의 유니크 제약 이름으로 어떤 값이 중복됐는지 구분한다.
            if (exception.getCause() instanceof ConstraintViolationException violation
                    && violation.getConstraintName() != null) {
                String constraint = violation.getConstraintName().toLowerCase(Locale.ROOT);
                String key = constraint.substring(constraint.lastIndexOf('.') + 1);
                if (key.equals(User.LOGIN_ID_UNIQUE) || constraint.contains(User.LOGIN_ID_UNIQUE + "_index_")) {
                    throw new BusinessException(ErrorCode.SIGNUP_DUPLICATE_LOGIN_ID);
                }
                if (key.equals(User.EMAIL_UNIQUE) || constraint.contains(User.EMAIL_UNIQUE + "_index_")) {
                    throw new BusinessException(ErrorCode.SIGNUP_DUPLICATE_EMAIL);
                }
                if (isDuplicateNickname(exception)) {
                    throw new BusinessException(ErrorCode.SIGNUP_DUPLICATE_NICKNAME);
                }
            }
            throw exception;
        }
    }

    /** 가입과 프로필 수정이 동시에 닉네임을 선점할 때 같은 중복 오류로 처리한다. */
    static boolean isDuplicateNickname(DataIntegrityViolationException exception) {
        if (!(exception.getCause() instanceof ConstraintViolationException violation)
                || violation.getConstraintName() == null) {
            return false;
        }
        String constraint = violation.getConstraintName().toLowerCase(Locale.ROOT);
        return constraint.substring(constraint.lastIndexOf('.') + 1).equals(User.NICKNAME_UNIQUE)
                || constraint.contains(User.NICKNAME_UNIQUE + "_index_");
    }
}
