package com.game.lottery.service.redemption;

import com.game.lottery.config.RedemptionProperties;
import com.game.lottery.dto.admin.AdminRedemptionOptionDto;
import com.game.lottery.dto.admin.UpsertRedemptionOptionRequest;
import com.game.lottery.dto.redemption.RedemptionOptionDto;
import com.game.lottery.enums.AdminAuditAction;
import com.game.lottery.exception.BelowMinRedemptionException;
import com.game.lottery.exception.InvalidRequestException;
import com.game.lottery.exception.RedemptionOptionAlreadyExistsException;
import com.game.lottery.exception.RedemptionOptionNotFoundException;
import com.game.lottery.mapper.RedemptionOptionMapper;
import com.game.lottery.model.RedemptionOption;
import com.game.lottery.persistence.PgErrors;
import com.game.lottery.repository.RedemptionOptionRepository;
import com.game.lottery.service.audit.AdminAuditService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;
import java.util.Objects;
import java.util.OptionalLong;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Redemption options (spec 9.2): the active list for users and admin create/update with the face-value price floor
 * {@code minPointsCost = ceil(faceValue × rate × (1 − price-tolerance))}, so a typo like 1,300 points for a 500 UAH
 * card is rejected. Every create/update is audited; the audit log is the option change history.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class RedemptionOptionService {

    static final String ENTITY_TYPE = "REDEMPTION_OPTION";
    static final int FACE_VALUE_SCALE = 2;
    static final int IMPLIED_RATE_SCALE = 2;
    /** {@code DECIMAL(19,2)}. */
    static final int MAX_FACE_VALUE_INTEGER_DIGITS = 17;
    static final int MAX_TITLE_LENGTH = 255;
    static final int MAX_IMAGE_URL_LENGTH = 500;
    static final String HTTPS = "https://";
    private static final Pattern CODE_PATTERN = Pattern.compile("^[A-Z0-9_]{2,64}$");
    private static final String CONSTRAINT_CODE = "uk_redemption_options_code";

    private final RedemptionOptionRepository optionRepository;
    private final RedemptionOptionMapper optionMapper;
    private final RedemptionProperties redemptionProperties;
    private final AdminAuditService adminAuditService;

    /** Active options, order {@code sortOrder, pointsCost}. */
    @Transactional(readOnly = true)
    public List<RedemptionOptionDto> listActive() {
        return optionRepository.findByActiveTrueOrderBySortOrderAscPointsCostAsc().stream()
                .map(optionMapper::toDto)
                .toList();
    }

    /** All options with their price floor (0 when the face currency is no longer configured). */
    @Transactional(readOnly = true)
    public List<AdminRedemptionOptionDto> listAll() {
        return optionRepository.findAllByOrderBySortOrderAscPointsCostAscCodeAsc().stream()
                .map(this::toAdminDto)
                .toList();
    }

    @Transactional
    public AdminRedemptionOptionDto create(UpsertRedemptionOptionRequest request) {
        String code = request.code() == null ? "" : request.code().trim();
        if (!CODE_PATTERN.matcher(code).matches()) {
            throw new InvalidRequestException("code must match ^[A-Z0-9_]{2,64}$");
        }
        Settings settings = validate(request);
        if (optionRepository.existsByCode(code)) {
            throw alreadyExists(code);
        }
        RedemptionOption option = RedemptionOption.builder().code(code).build();
        settings.applyTo(option);
        option = saveAndFlush(option);

        adminAuditService.record(AdminAuditAction.REDEMPTION_OPTION_CREATE, ENTITY_TYPE, option.getId(), null,
                RedemptionOptionAuditSnapshot.of(option), null);
        log.info("Redemption option created optionId={} code={} pointsCost={} active={}", option.getId(), code,
                option.getPointsCost(), option.isActive());
        return toAdminDto(option);
    }

    @Transactional
    public AdminRedemptionOptionDto update(UUID id, UpsertRedemptionOptionRequest request) {
        RedemptionOption option = optionRepository.findById(id)
                .orElseThrow(() -> new RedemptionOptionNotFoundException("Redemption option not found: " + id));
        String code = request.code() == null ? "" : request.code().trim();
        if (!code.equals(option.getCode())) {
            throw new InvalidRequestException("code is immutable and must equal '" + option.getCode() + "'");
        }
        Settings settings = validate(request);

        RedemptionOptionAuditSnapshot before = RedemptionOptionAuditSnapshot.of(option);
        settings.applyTo(option);
        option = saveAndFlush(option);

        adminAuditService.record(AdminAuditAction.REDEMPTION_OPTION_UPDATE, ENTITY_TYPE, option.getId(), before,
                RedemptionOptionAuditSnapshot.of(option), null);
        log.info("Redemption option updated optionId={} pointsCost={} active={}", option.getId(),
                option.getPointsCost(), option.isActive());
        return toAdminDto(option);
    }

    /**
     * {@code ceil(faceValue × rate × (1 − tolerance))}; {@code faceValue} must already have scale 2. Empty when the
     * floor does not fit a {@code long} (a face value of up to 17 integer digits times the rate can exceed it).
     */
    static OptionalLong minPointsCost(BigDecimal faceValue, long pointsPerUnit, BigDecimal tolerance) {
        try {
            return OptionalLong.of(faceValue.multiply(BigDecimal.valueOf(pointsPerUnit))
                    .multiply(BigDecimal.ONE.subtract(tolerance))
                    .setScale(0, RoundingMode.CEILING)
                    .longValueExact());
        } catch (ArithmeticException ex) {
            return OptionalLong.empty();
        }
    }

    /** {@code pointsCost / faceValue}, scale 2, {@code HALF_UP}. */
    static BigDecimal impliedPointsPerUnit(long pointsCost, BigDecimal faceValue) {
        return BigDecimal.valueOf(pointsCost).divide(faceValue, IMPLIED_RATE_SCALE, RoundingMode.HALF_UP);
    }

    private Settings validate(UpsertRedemptionOptionRequest request) {
        String title = request.title() == null ? "" : request.title().trim();
        if (title.isEmpty() || title.length() > MAX_TITLE_LENGTH) {
            throw new InvalidRequestException("title must be 1-" + MAX_TITLE_LENGTH + " characters");
        }
        String description = StringUtils.hasText(request.description()) ? request.description() : null;
        String imageUrl = StringUtils.hasText(request.imageUrl()) ? request.imageUrl().trim() : null;
        if (imageUrl != null && (!imageUrl.startsWith(HTTPS) || imageUrl.length() > MAX_IMAGE_URL_LENGTH)) {
            throw new InvalidRequestException("imageUrl must start with https:// and be at most "
                    + MAX_IMAGE_URL_LENGTH + " characters");
        }
        String currency = request.faceCurrency() == null ? "" : request.faceCurrency().trim();
        Long rate = redemptionProperties.getFaceValuePointsPerUnit().get(currency);
        if (rate == null) {
            throw new InvalidRequestException("faceCurrency must be one of "
                    + redemptionProperties.getFaceValuePointsPerUnit().keySet());
        }
        if (request.faceValue() == null) {
            throw new InvalidRequestException("faceValue is required");
        }
        BigDecimal faceValue = request.faceValue().setScale(FACE_VALUE_SCALE, RoundingMode.HALF_UP);
        if (faceValue.signum() <= 0 || faceValue.precision() - faceValue.scale() > MAX_FACE_VALUE_INTEGER_DIGITS) {
            throw new InvalidRequestException("faceValue must be > 0 and fit DECIMAL(19,2)");
        }
        if (request.pointsCost() == null || request.pointsCost() <= 0) {
            throw new InvalidRequestException("pointsCost must be > 0");
        }
        long pointsCost = request.pointsCost();
        long minPointsCost = minPointsCost(faceValue, rate, redemptionProperties.getPriceTolerance())
                .orElseThrow(() -> new InvalidRequestException("faceValue is too large: its points floor for "
                        + currency + " does not fit a points cost"));
        if (pointsCost < minPointsCost) {
            throw new InvalidRequestException("points cost below the face-value floor: at least " + minPointsCost
                    + " points for " + faceValue.toPlainString() + " " + currency);
        }
        if (pointsCost < redemptionProperties.getMinPoints()) {
            throw new BelowMinRedemptionException("pointsCost must be at least the minimum redemption of "
                    + redemptionProperties.getMinPoints() + " points");
        }
        return new Settings(title, description, pointsCost, faceValue, currency, imageUrl,
                Boolean.TRUE.equals(request.active()), Objects.requireNonNullElse(request.sortOrder(), 0));
    }

    private AdminRedemptionOptionDto toAdminDto(RedemptionOption option) {
        Long rate = redemptionProperties.getFaceValuePointsPerUnit().get(option.getFaceCurrency());
        long floor = 0;
        if (rate == null) {
            log.warn("No face-value rate for currency of optionId={}", option.getId());
        } else {
            OptionalLong computed = minPointsCost(option.getFaceValue(), rate,
                    redemptionProperties.getPriceTolerance());
            if (computed.isPresent()) {
                floor = computed.getAsLong();
            } else {
                log.warn("Face-value floor of optionId={} does not fit a points cost", option.getId());
            }
        }
        return optionMapper.toAdminDto(option, floor,
                impliedPointsPerUnit(option.getPointsCost(), option.getFaceValue()));
    }

    private RedemptionOption saveAndFlush(RedemptionOption option) {
        try {
            return optionRepository.saveAndFlush(option);
        } catch (DataIntegrityViolationException ex) {
            if (PgErrors.isUniqueViolation(ex, CONSTRAINT_CODE)) {
                throw alreadyExists(option.getCode());
            }
            throw ex;
        }
    }

    private static RedemptionOptionAlreadyExistsException alreadyExists(String code) {
        return new RedemptionOptionAlreadyExistsException("A redemption option with code '" + code
                + "' already exists");
    }

    private record Settings(String title, String description, long pointsCost, BigDecimal faceValue,
            String faceCurrency, String imageUrl, boolean active, int sortOrder) {

        void applyTo(RedemptionOption option) {
            option.setTitle(title);
            option.setDescription(description);
            option.setPointsCost(pointsCost);
            option.setFaceValue(faceValue);
            option.setFaceCurrency(faceCurrency);
            option.setImageUrl(imageUrl);
            option.setActive(active);
            option.setSortOrder(sortOrder);
        }
    }
}
