package com.game.lottery.service.offer;

import com.game.lottery.config.PointsProperties;
import com.game.lottery.dto.admin.AdminOfferDto;
import com.game.lottery.dto.admin.CreateOfferRequest;
import com.game.lottery.dto.admin.UpdateOfferRequest;
import com.game.lottery.enums.AdminAuditAction;
import com.game.lottery.enums.NetworkAdapterType;
import com.game.lottery.exception.InvalidRequestException;
import com.game.lottery.exception.NetworkNotFoundException;
import com.game.lottery.exception.NetworkNotSupportedException;
import com.game.lottery.exception.OfferAlreadyExistsException;
import com.game.lottery.exception.OfferNotFoundException;
import com.game.lottery.mapper.OfferMapperImpl;
import com.game.lottery.model.AdvertiserNetwork;
import com.game.lottery.model.Offer;
import com.game.lottery.repository.AdvertiserNetworkRepository;
import com.game.lottery.repository.OfferRepository;
import com.game.lottery.service.audit.AdminAuditService;
import com.game.lottery.service.ledger.RewardCalculatorImpl;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;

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
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class OfferAdminServiceTest {

    private static final String TEMPLATE = "https://track.example.com/c?sub={click_id}";

    @Mock
    private OfferRepository offerRepository;
    @Mock
    private AdvertiserNetworkRepository networkRepository;
    @Mock
    private AdminAuditService adminAuditService;

    private final AdvertiserNetwork network = AdvertiserNetwork.builder().id(UUID.randomUUID()).code("admitad")
            .adapterType(NetworkAdapterType.GENERIC).payoutCurrency("USD").platformMargin(new BigDecimal("0.3000"))
            .build();
    private OfferAdminService service;

    @BeforeEach
    void setUp() {
        PointsProperties points = new PointsProperties();
        points.setPointsPerUnit(Map.of("USD", 1000L));
        service = new OfferAdminService(offerRepository, networkRepository, new RewardCalculatorImpl(points),
                new OfferMapperImpl(), adminAuditService);
        when(networkRepository.findById(network.getId())).thenReturn(Optional.of(network));
        when(offerRepository.saveAndFlush(any(Offer.class))).thenAnswer(invocation -> {
            Offer offer = invocation.getArgument(0);
            if (offer.getId() == null) {
                offer.setId(UUID.randomUUID());
            }
            return offer;
        });
    }

    @Test
    void create_shouldPersistWithDefaultsAndMaxReward_whenValid() {
        AdminOfferDto dto = service.create(create(new BigDecimal("2.5"), 1750L, null, List.of("UA")));

        ArgumentCaptor<Offer> saved = ArgumentCaptor.forClass(Offer.class);
        verify(offerRepository).saveAndFlush(saved.capture());
        assertThat(saved.getValue().getPayout()).isEqualByComparingTo("2.5000");
        assertThat(saved.getValue().getMaxConversionsPerClick()).isEqualTo(1);
        assertThat(saved.getValue().isActive()).isTrue();
        assertThat(dto.maxRewardPoints()).isEqualTo(1750);
        assertThat(dto.networkCode()).isEqualTo("admitad");
        assertThat(dto.payoutCurrency()).isEqualTo("USD");
        verify(adminAuditService).record(eq(AdminAuditAction.OFFER_CREATE), eq("OFFER"), any(UUID.class), isNull(),
                any(OfferAuditSnapshot.class), isNull());
    }

    @Test
    void create_shouldReject_whenRewardAboveMaxReward() {
        assertThatThrownBy(() -> service.create(create(new BigDecimal("2.5"), 1751L, null, List.of())))
                .isInstanceOf(InvalidRequestException.class).hasMessageContaining("1750");
        assertThatThrownBy(() -> service.create(create(new BigDecimal("2.5"), 0L, null, List.of())))
                .isInstanceOf(InvalidRequestException.class);
        verify(offerRepository, never()).saveAndFlush(any());
    }

    @Test
    void create_shouldReject_whenTrackingTemplateInvalid() {
        for (String template : List.of("http://track.example.com/{click_id}", "https://track.example.com/",
                "https://t.example/" + "x".repeat(2040) + "{click_id}")) {
            CreateOfferRequest request = new CreateOfferRequest(network.getId(), "ext-1", "Install", null, null,
                    template, new BigDecimal("2.5"), 100L, 1, null, List.of(), true, 0);
            assertThatThrownBy(() -> service.create(request)).isInstanceOf(InvalidRequestException.class)
                    .hasMessageContaining("trackingUrlTemplate");
        }
    }

    @Test
    void create_shouldValidateCapsCountriesAndImageUrl() {
        assertThatThrownBy(() -> service.create(create(new BigDecimal("2.5"), 100L, 101, List.of())))
                .isInstanceOf(InvalidRequestException.class).hasMessageContaining("maxConversionsPerClick");
        assertThatThrownBy(() -> service.create(new CreateOfferRequest(network.getId(), "ext-1", "Install", null,
                null, TEMPLATE, new BigDecimal("2.5"), 100L, 1, 0, List.of(), true, 0)))
                .isInstanceOf(InvalidRequestException.class).hasMessageContaining("maxConversionsPerUser");
        assertThatThrownBy(() -> service.create(create(new BigDecimal("2.5"), 100L, 1, List.of("Ukraine"))))
                .isInstanceOf(InvalidRequestException.class).hasMessageContaining("countryCodes");
        assertThatThrownBy(() -> service.create(new CreateOfferRequest(network.getId(), "ext-1", "Install", null,
                "http://img.example/a.png", TEMPLATE, new BigDecimal("2.5"), 100L, 1, null, List.of(), true, 0)))
                .isInstanceOf(InvalidRequestException.class).hasMessageContaining("imageUrl");
        assertThatThrownBy(() -> service.create(create(new BigDecimal("0.00004"), 1L, 1, List.of())))
                .isInstanceOf(InvalidRequestException.class).hasMessageContaining("payout");
    }

    @Test
    void create_shouldThrow_whenNetworkMissingOrNotGeneric() {
        UUID missing = UUID.randomUUID();
        when(networkRepository.findById(missing)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.create(new CreateOfferRequest(missing, "ext-1", "Install", null, null,
                TEMPLATE, new BigDecimal("2.5"), 100L, 1, null, List.of(), true, 0)))
                .isInstanceOf(NetworkNotFoundException.class);

        network.setAdapterType(NetworkAdapterType.BITLABS);
        assertThatThrownBy(() -> service.create(create(new BigDecimal("2.5"), 100L, 1, List.of())))
                .isInstanceOf(NetworkNotSupportedException.class);
    }

    @Test
    void create_shouldReturn409_whenExternalIdExists() {
        when(offerRepository.existsByNetworkIdAndExternalId(network.getId(), "ext-1")).thenReturn(true);
        assertThatThrownBy(() -> service.create(create(new BigDecimal("2.5"), 100L, 1, List.of())))
                .isInstanceOf(OfferAlreadyExistsException.class);
    }

    @Test
    void update_shouldAuditBeforeAndAfter_whenOfferExists() {
        Offer offer = Offer.builder().id(UUID.randomUUID()).network(network).externalId("ext-1").title("Old")
                .trackingUrlTemplate(TEMPLATE).payout(new BigDecimal("1.0000")).rewardPoints(500).build();
        when(offerRepository.findWithNetworkById(offer.getId())).thenReturn(Optional.of(offer));

        AdminOfferDto dto = service.update(offer.getId(), new UpdateOfferRequest("New", null, null, TEMPLATE,
                new BigDecimal("2"), 1400L, 2, 3, List.of(), false, 5));

        assertThat(dto.title()).isEqualTo("New");
        assertThat(dto.maxRewardPoints()).isEqualTo(1400);
        assertThat(dto.active()).isFalse();
        ArgumentCaptor<OfferAuditSnapshot> before = ArgumentCaptor.forClass(OfferAuditSnapshot.class);
        ArgumentCaptor<OfferAuditSnapshot> after = ArgumentCaptor.forClass(OfferAuditSnapshot.class);
        verify(adminAuditService).record(eq(AdminAuditAction.OFFER_UPDATE), eq("OFFER"), eq(offer.getId()),
                before.capture(), after.capture(), isNull());
        assertThat(before.getValue().rewardPoints()).isEqualTo(500);
        assertThat(after.getValue().rewardPoints()).isEqualTo(1400);
        assertThat(after.getValue().maxConversionsPerUser()).isEqualTo(3);
    }

    @Test
    void update_shouldThrowNotFound_whenOfferMissing() {
        UUID id = UUID.randomUUID();
        when(offerRepository.findWithNetworkById(id)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.update(id, new UpdateOfferRequest("New", null, null, TEMPLATE,
                new BigDecimal("2"), 1L, 1, null, List.of(), true, 0))).isInstanceOf(OfferNotFoundException.class);
    }

    @Test
    void list_shouldUseNetworkFilterAndDefaultSort_whenNetworkGiven() {
        when(offerRepository.findByNetworkId(eq(network.getId()), any(Pageable.class))).thenReturn(new PageImpl<>(
                List.of(Offer.builder().id(UUID.randomUUID()).network(network).payout(new BigDecimal("1"))
                        .build())));

        assertThat(service.list(network.getId(), PageRequest.of(0, 20)).getContent())
                .singleElement().satisfies(dto -> assertThat(dto.maxRewardPoints()).isEqualTo(700));

        ArgumentCaptor<Pageable> pageable = ArgumentCaptor.forClass(Pageable.class);
        verify(offerRepository).findByNetworkId(eq(network.getId()), pageable.capture());
        assertThat(pageable.getValue().getSort().getOrderFor("createdAt").isDescending()).isTrue();
    }

    @Test
    void create_shouldReturnValidationError_whenPayoutTimesRateOverflowsLong() {
        PointsProperties points = new PointsProperties();
        points.setPointsPerUnit(Map.of("USD", 1_000_000_000L));
        OfferAdminService hugeRate = new OfferAdminService(offerRepository, networkRepository,
                new RewardCalculatorImpl(points), new OfferMapperImpl(), adminAuditService);

        assertThatThrownBy(() -> hugeRate.create(create(new BigDecimal("999999999999999"), 1L, null, List.of())))
                .isInstanceOf(InvalidRequestException.class).hasMessageContaining("payout");
        verify(offerRepository, never()).saveAndFlush(any());
    }

    @Test
    void list_shouldShowZeroMaxReward_whenStoredPayoutOverflowsAtCurrentRate() {
        PointsProperties points = new PointsProperties();
        points.setPointsPerUnit(Map.of("USD", 1_000_000_000L));
        OfferAdminService hugeRate = new OfferAdminService(offerRepository, networkRepository,
                new RewardCalculatorImpl(points), new OfferMapperImpl(), adminAuditService);
        when(offerRepository.findByNetworkId(eq(network.getId()), any(Pageable.class))).thenReturn(new PageImpl<>(
                List.of(Offer.builder().id(UUID.randomUUID()).network(network)
                        .payout(new BigDecimal("999999999999999")).build())));

        assertThat(hugeRate.list(network.getId(), PageRequest.of(0, 20)).getContent())
                .singleElement().satisfies(dto -> assertThat(dto.maxRewardPoints()).isZero());
    }

    private CreateOfferRequest create(BigDecimal payout, Long reward, Integer maxPerClick, List<String> countries) {
        return new CreateOfferRequest(network.getId(), "ext-1", "Install", null, null, TEMPLATE, payout, reward,
                maxPerClick, null, countries, null, null);
    }
}
