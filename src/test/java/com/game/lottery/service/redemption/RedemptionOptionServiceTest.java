package com.game.lottery.service.redemption;

import com.game.lottery.config.RedemptionProperties;
import com.game.lottery.dto.admin.AdminRedemptionOptionDto;
import com.game.lottery.dto.admin.UpsertRedemptionOptionRequest;
import com.game.lottery.enums.AdminAuditAction;
import com.game.lottery.exception.BelowMinRedemptionException;
import com.game.lottery.exception.InvalidRequestException;
import com.game.lottery.exception.RedemptionOptionAlreadyExistsException;
import com.game.lottery.exception.RedemptionOptionNotFoundException;
import com.game.lottery.mapper.RedemptionOptionMapperImpl;
import com.game.lottery.model.RedemptionOption;
import com.game.lottery.repository.RedemptionOptionRepository;
import com.game.lottery.service.audit.AdminAuditService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.postgresql.util.PSQLException;
import org.postgresql.util.ServerErrorMessage;
import org.springframework.dao.DataIntegrityViolationException;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

@ExtendWith(MockitoExtension.class)
class RedemptionOptionServiceTest {

    @Mock
    private RedemptionOptionRepository optionRepository;
    @Mock
    private AdminAuditService adminAuditService;

    private final RedemptionProperties properties = new RedemptionProperties();
    private RedemptionOptionService service;

    @BeforeEach
    void setUp() {
        properties.setFaceValuePointsPerUnit(Map.of("USD", 1000L, "EUR", 1080L, "UAH", 25L));
        service = new RedemptionOptionService(optionRepository, new RedemptionOptionMapperImpl(), properties,
                adminAuditService);
    }

    @Test
    void create_shouldAcceptPriceAtTheFloor_andAudit() {
        given(optionRepository.saveAndFlush(any(RedemptionOption.class))).willAnswer(inv -> withId(inv.getArgument(0)));

        AdminRedemptionOptionDto dto = service.create(request("GIFT_CARD_UAH_500", 11_875, "500", "UAH"));

        assertThat(dto.minPointsCost()).isEqualTo(11_875);
        assertThat(dto.pointsCost()).isEqualTo(11_875);
        assertThat(dto.faceValue()).isEqualByComparingTo("500.00");
        assertThat(dto.faceValue().scale()).isEqualTo(2);
        assertThat(dto.impliedPointsPerUnit()).isEqualByComparingTo("23.75");
        assertThat(dto.active()).isTrue();
        ArgumentCaptor<Object> after = ArgumentCaptor.forClass(Object.class);
        verify(adminAuditService).record(eq(AdminAuditAction.REDEMPTION_OPTION_CREATE), eq("REDEMPTION_OPTION"),
                eq(dto.id()), isNull(), after.capture(), isNull());
        assertThat(after.getValue()).isInstanceOf(RedemptionOptionAuditSnapshot.class);
        assertThat(((RedemptionOptionAuditSnapshot) after.getValue()).pointsCost()).isEqualTo(11_875);
    }

    @Test
    void create_shouldRejectTypoBelowTheFaceValueFloor() {
        assertThatThrownBy(() -> service.create(request("GIFT_CARD_UAH_500", 1_300, "500", "UAH")))
                .isInstanceOf(InvalidRequestException.class)
                .hasMessageContaining("below the face-value floor")
                .hasMessageContaining("11875");
        verify(optionRepository, never()).saveAndFlush(any());
        verifyNoInteractions(adminAuditService);
    }

    @Test
    void create_shouldRejectUnknownFaceCurrency() {
        assertThatThrownBy(() -> service.create(request("GIFT_CARD_PLN_100", 30_000, "100", "PLN")))
                .isInstanceOf(InvalidRequestException.class)
                .hasMessageContaining("faceCurrency");
    }

    @Test
    void create_shouldThrowBelowMinRedemption_whenAboveFloorButBelowMinPoints() {
        // 4.00 USD → floor 3,800 points; 4,000 passes the floor but not the 5,000 minimum
        assertThatThrownBy(() -> service.create(request("GIFT_CARD_USD_4", 4_000, "4", "USD")))
                .isInstanceOf(BelowMinRedemptionException.class);
    }

    @Test
    void create_shouldRejectInvalidCodeAndValues() {
        assertThatThrownBy(() -> service.create(request("gift-card", 13_000, "500", "UAH")))
                .isInstanceOf(InvalidRequestException.class).hasMessageContaining("code");
        assertThatThrownBy(() -> service.create(request("GIFT", 0, "500", "UAH")))
                .isInstanceOf(InvalidRequestException.class).hasMessageContaining("pointsCost");
        assertThatThrownBy(() -> service.create(request("GIFT", 13_000, "0.004", "UAH")))
                .isInstanceOf(InvalidRequestException.class).hasMessageContaining("faceValue");
        assertThatThrownBy(() -> service.create(new UpsertRedemptionOptionRequest("GIFT", "t", null, 13_000L,
                new BigDecimal("500"), "UAH", "http://insecure.example/img.png", true, 0)))
                .isInstanceOf(InvalidRequestException.class).hasMessageContaining("imageUrl");
    }

    @Test
    void create_shouldReturn409_whenCodeExists() {
        given(optionRepository.existsByCode("GIFT_CARD_UAH_500")).willReturn(true);

        assertThatThrownBy(() -> service.create(request("GIFT_CARD_UAH_500", 13_000, "500", "UAH")))
                .isInstanceOf(RedemptionOptionAlreadyExistsException.class);
    }

    @Test
    void create_shouldReturn409_whenConcurrentInsertHitsUniqueCode() {
        given(optionRepository.saveAndFlush(any(RedemptionOption.class))).willThrow(new DataIntegrityViolationException(
                "dup", new PSQLException(new ServerErrorMessage("SERROR\0C23505\0Mdup\0nuk_redemption_options_code\0"))));

        assertThatThrownBy(() -> service.create(request("GIFT_CARD_UAH_500", 13_000, "500", "UAH")))
                .isInstanceOf(RedemptionOptionAlreadyExistsException.class);
    }

    @Test
    void create_shouldDefaultToInactive_whenActiveNotGiven() {
        given(optionRepository.saveAndFlush(any(RedemptionOption.class))).willAnswer(inv -> withId(inv.getArgument(0)));

        AdminRedemptionOptionDto dto = service.create(new UpsertRedemptionOptionRequest("GIFT", "Gift", null,
                13_000L, new BigDecimal("500"), "UAH", null, null, null));

        assertThat(dto.active()).isFalse();
        assertThat(dto.sortOrder()).isZero();
    }

    @Test
    void update_shouldRejectCodeChange_andAuditBeforeAfter() {
        RedemptionOption stored = withId(RedemptionOption.builder().code("GIFT").title("Old").pointsCost(13_000)
                .faceValue(new BigDecimal("500.00")).faceCurrency("UAH").active(false).build());
        given(optionRepository.findById(stored.getId())).willReturn(Optional.of(stored));

        assertThatThrownBy(() -> service.update(stored.getId(), request("OTHER", 13_000, "500", "UAH")))
                .isInstanceOf(InvalidRequestException.class).hasMessageContaining("immutable");

        given(optionRepository.saveAndFlush(stored)).willReturn(stored);
        AdminRedemptionOptionDto dto = service.update(stored.getId(), request("GIFT", 14_000, "500", "UAH"));

        assertThat(dto.pointsCost()).isEqualTo(14_000);
        assertThat(dto.title()).isEqualTo("Gift card");
        ArgumentCaptor<Object> before = ArgumentCaptor.forClass(Object.class);
        verify(adminAuditService).record(eq(AdminAuditAction.REDEMPTION_OPTION_UPDATE), eq("REDEMPTION_OPTION"),
                eq(stored.getId()), before.capture(), any(), isNull());
        assertThat(((RedemptionOptionAuditSnapshot) before.getValue()).pointsCost()).isEqualTo(13_000);
    }

    @Test
    void update_shouldThrow404_whenOptionMissing() {
        UUID id = UUID.randomUUID();
        given(optionRepository.findById(id)).willReturn(Optional.empty());

        assertThatThrownBy(() -> service.update(id, request("GIFT", 13_000, "500", "UAH")))
                .isInstanceOf(RedemptionOptionNotFoundException.class);
    }

    @Test
    void listAll_shouldShowZeroFloor_whenCurrencyNoLongerConfigured() {
        RedemptionOption legacy = withId(RedemptionOption.builder().code("OLD").title("Old").pointsCost(5_000)
                .faceValue(new BigDecimal("20.00")).faceCurrency("PLN").build());
        given(optionRepository.findAllByOrderBySortOrderAscPointsCostAscCodeAsc()).willReturn(List.of(legacy));

        List<AdminRedemptionOptionDto> list = service.listAll();

        assertThat(list).singleElement().satisfies(dto -> {
            assertThat(dto.minPointsCost()).isZero();
            assertThat(dto.impliedPointsPerUnit()).isEqualByComparingTo("250.00");
        });
    }

    @Test
    void impliedPointsPerUnit_shouldRoundHalfUpToTwoDecimals() {
        assertThat(RedemptionOptionService.impliedPointsPerUnit(13_000, new BigDecimal("500.00")))
                .isEqualByComparingTo("26.00");
        assertThat(RedemptionOptionService.impliedPointsPerUnit(10_000, new BigDecimal("3.00")))
                .isEqualByComparingTo("3333.33");
        assertThat(RedemptionOptionService.minPointsCost(new BigDecimal("0.01"), 25, new BigDecimal("0.05")))
                .hasValue(1);
    }

    @Test
    void minPointsCost_shouldBeEmpty_whenFloorExceedsLongRange() {
        assertThat(RedemptionOptionService.minPointsCost(new BigDecimal("99999999999999999.00"), 1080,
                new BigDecimal("0.05"))).isEmpty();
    }

    @Test
    void create_shouldReject400_whenSeventeenDigitFaceValueOverflowsFloor() {
        assertThatThrownBy(() -> service.create(request("GIFT", Long.MAX_VALUE, "99999999999999999", "USD")))
                .isInstanceOf(InvalidRequestException.class)
                .hasMessageContaining("faceValue is too large");
        verify(optionRepository, never()).saveAndFlush(any());
    }

    private static UpsertRedemptionOptionRequest request(String code, long pointsCost, String faceValue,
            String currency) {
        return new UpsertRedemptionOptionRequest(code, "Gift card", "desc", pointsCost, new BigDecimal(faceValue),
                currency, "https://cdn.example.com/card.png", true, 0);
    }

    private static RedemptionOption withId(RedemptionOption option) {
        if (option.getId() == null) {
            option.setId(UUID.randomUUID());
        }
        return option;
    }
}
