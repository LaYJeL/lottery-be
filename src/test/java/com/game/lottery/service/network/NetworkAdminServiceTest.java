package com.game.lottery.service.network;

import com.game.lottery.config.NetworksProperties;
import com.game.lottery.config.PointsProperties;
import com.game.lottery.dto.admin.AdminNetworkDto;
import com.game.lottery.dto.admin.CreateNetworkRequest;
import com.game.lottery.dto.admin.NetworkStatsDto;
import com.game.lottery.dto.admin.UpdateNetworkRequest;
import com.game.lottery.enums.AdminAuditAction;
import com.game.lottery.enums.GenericSignatureMode;
import com.game.lottery.enums.NetworkAdapterType;
import com.game.lottery.enums.NetworkPostbackMode;
import com.game.lottery.exception.InvalidRequestException;
import com.game.lottery.exception.NetworkAlreadyExistsException;
import com.game.lottery.exception.NetworkNotFoundException;
import com.game.lottery.mapper.NetworkMapper;
import com.game.lottery.mapper.NetworkMapperImpl;
import com.game.lottery.model.AdvertiserNetwork;
import com.game.lottery.model.GenericPostbackConfig;
import com.game.lottery.repository.AdvertiserNetworkRepository;
import com.game.lottery.security.ratelimit.PostbackSourceAllowlist;
import com.game.lottery.service.audit.AdminAuditService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class NetworkAdminServiceTest {

    private static final GenericPostbackConfig HMAC_CONFIG = new GenericPostbackConfig("click_id", "txn_id",
            "payout", null, "status", List.of("approved", "1"), List.of("pending", "0"),
            List.of("rejected", "-1"), GenericSignatureMode.HMAC_SHA256, "sig", List.of());

    @Mock
    private AdvertiserNetworkRepository networkRepository;
    @Mock
    private NetworkStatsQuery networkStatsQuery;
    @Mock
    private AdminAuditService adminAuditService;
    @Mock
    private PostbackSourceAllowlist postbackSourceAllowlist;

    private final PointsProperties pointsProperties = new PointsProperties();
    private final NetworksProperties networksProperties = new NetworksProperties();
    private final NetworkMapper networkMapper = new NetworkMapperImpl();
    private NetworkAdminService service;

    @BeforeEach
    void setUp() {
        pointsProperties.setPointsPerUnit(Map.of("USD", 1000L, "EUR", 1080L));
        networksProperties.setPublicBaseUrl("https://api.example.com/");
        networksProperties.setSecrets(Map.of("admitad", "s3cret"));
        service = new NetworkAdminService(networkRepository, networkStatsQuery,
                new NetworkSecretResolver(networksProperties), networkMapper, adminAuditService,
                postbackSourceAllowlist, pointsProperties, networksProperties);
        when(networkRepository.saveAndFlush(any(AdvertiserNetwork.class))).thenAnswer(invocation -> {
            AdvertiserNetwork network = invocation.getArgument(0);
            if (network.getId() == null) {
                network.setId(UUID.randomUUID());
            }
            return network;
        });
        when(networkStatsQuery.statsFor(anyCollection())).thenAnswer(invocation -> {
            List<UUID> ids = List.copyOf(invocation.<java.util.Collection<UUID>>getArgument(0));
            return Map.of(ids.get(0), new NetworkStatsDto(10, 1, new BigDecimal("0.1000")));
        });
    }

    @Test
    void create_shouldPersistNormalizedNetworkAndAudit_whenGenericRequestValid() {
        AdminNetworkDto dto = service.create(genericRequest(new BigDecimal("0.30000000000000004"), List.of()));

        ArgumentCaptor<AdvertiserNetwork> saved = ArgumentCaptor.forClass(AdvertiserNetwork.class);
        verify(networkRepository).saveAndFlush(saved.capture());
        assertThat(saved.getValue().getPlatformMargin()).isEqualByComparingTo("0.3000");
        assertThat(saved.getValue().getPlatformMargin().scale()).isEqualTo(4);
        assertThat(saved.getValue().getMaxPayoutPerConversion()).isEqualByComparingTo("50.0000");
        assertThat(dto.code()).isEqualTo("admitad");
        assertThat(dto.secretConfigured()).isTrue();
        assertThat(dto.postbackUrl()).isEqualTo("https://api.example.com/api/public/postback/admitad");
        assertThat(dto.postbackUrlExample()).isEqualTo("https://api.example.com/api/public/postback/admitad"
                + "?click_id={CLICK_ID}&txn_id={TXN_ID}&payout={PAYOUT}&status={STATUS}"
                + "&sig=<hex HMAC-SHA256 of everything before this parameter>");
        assertThat(dto.stats().conversions90d()).isEqualTo(10);
        verify(adminAuditService).record(eq(AdminAuditAction.NETWORK_CREATE), eq("NETWORK"), any(UUID.class),
                isNull(), any(NetworkAuditSnapshot.class), isNull());
        verify(postbackSourceAllowlist).reload();
    }

    @Test
    void create_shouldAcceptMargin_whenNormalizedValueWithinBounds() {
        pointsProperties.setMinMargin(new BigDecimal("0.10"));

        service.create(genericRequest(new BigDecimal("0.14100000000000001"), List.of()));

        ArgumentCaptor<AdvertiserNetwork> saved = ArgumentCaptor.forClass(AdvertiserNetwork.class);
        verify(networkRepository).saveAndFlush(saved.capture());
        assertThat(saved.getValue().getPlatformMargin()).isEqualByComparingTo("0.1410");
    }

    @Test
    void create_shouldAcceptMarginJustBelowMinimum_whenItRoundsToTheMinimum() {
        service.create(genericRequest(new BigDecimal("0.19999999999999999"), List.of()));

        ArgumentCaptor<AdvertiserNetwork> saved = ArgumentCaptor.forClass(AdvertiserNetwork.class);
        verify(networkRepository).saveAndFlush(saved.capture());
        assertThat(saved.getValue().getPlatformMargin()).isEqualByComparingTo("0.2000");
    }

    @Test
    void create_shouldReject_whenMarginOutsideBounds() {
        assertThatThrownBy(() -> service.create(genericRequest(new BigDecimal("0.19"), List.of())))
                .isInstanceOf(InvalidRequestException.class).hasMessageContaining("platformMargin");
        assertThatThrownBy(() -> service.create(genericRequest(new BigDecimal("0.5001"), List.of())))
                .isInstanceOf(InvalidRequestException.class).hasMessageContaining("platformMargin");
        verify(networkRepository, never()).saveAndFlush(any());
    }

    @Test
    void create_shouldReject_whenHoldDaysBelowFloorOrAbove180() {
        assertThatThrownBy(() -> service.create(request("admitad", NetworkAdapterType.GENERIC, "admitad", List.of(),
                "USD", new BigDecimal("0.3"), 6, HMAC_CONFIG))).isInstanceOf(InvalidRequestException.class)
                .hasMessageContaining("holdDays");
        assertThatThrownBy(() -> service.create(request("admitad", NetworkAdapterType.GENERIC, "admitad", List.of(),
                "USD", new BigDecimal("0.3"), 181, HMAC_CONFIG))).isInstanceOf(InvalidRequestException.class)
                .hasMessageContaining("holdDays");
    }

    @Test
    void create_shouldRejectHostname_whenAllowedIpsContainsNonLiteral() {
        assertThatThrownBy(() -> service.create(genericRequest(new BigDecimal("0.3"), List.of("example.com"))))
                .isInstanceOf(InvalidRequestException.class).hasMessageContaining("allowedIps");
        assertThatThrownBy(() -> service.create(genericRequest(new BigDecimal("0.3"), List.of("localhost"))))
                .isInstanceOf(InvalidRequestException.class);
    }

    @Test
    void create_shouldValidateCidr_whenAllowedIpsHasPrefix() {
        service.create(genericRequest(new BigDecimal("0.3"), List.of("20.76.54.40/29", " 2001:db8::/32 ")));
        ArgumentCaptor<AdvertiserNetwork> saved = ArgumentCaptor.forClass(AdvertiserNetwork.class);
        verify(networkRepository).saveAndFlush(saved.capture());
        assertThat(saved.getValue().getAllowedIps()).containsExactly("20.76.54.40/29", "2001:db8::/32");

        assertThatThrownBy(() -> service.create(genericRequest(new BigDecimal("0.3"), List.of("10.0.0.1/33"))))
                .isInstanceOf(InvalidRequestException.class);
        assertThatThrownBy(() -> service.create(genericRequest(new BigDecimal("0.3"), List.of("256.1.1.1"))))
                .isInstanceOf(InvalidRequestException.class);
    }

    @Test
    void create_shouldRejectTooBroadRanges_whenAllowedIpsPrefixBelowMinimum() {
        for (String broad : List.of("0.0.0.0/0", "::/0", "10.0.0.0/8", "128.0.0.0/1", "172.16.0.0/15",
                "2001:db8::/31")) {
            assertThatThrownBy(() -> service.create(genericRequest(new BigDecimal("0.3"), List.of(broad))))
                    .as(broad)
                    .isInstanceOf(InvalidRequestException.class)
                    .hasMessageContaining("allowedIps")
                    .hasMessageContaining("too broad");
        }
        verify(networkRepository, never()).saveAndFlush(any(AdvertiserNetwork.class));
    }

    @Test
    void create_shouldAcceptMinimumPrefix_whenAllowedIpsAtConfiguredBoundary() {
        service.create(genericRequest(new BigDecimal("0.3"), List.of("10.20.0.0/16", "2001:db8::/32", "1.2.3.4",
                "2001:db8::1")));
        ArgumentCaptor<AdvertiserNetwork> saved = ArgumentCaptor.forClass(AdvertiserNetwork.class);
        verify(networkRepository).saveAndFlush(saved.capture());
        assertThat(saved.getValue().getAllowedIps()).hasSize(4);
    }

    @Test
    void create_shouldRejectTokenNetwork_whenOnlyAllowedIpIsCatchAll() {
        GenericPostbackConfig token = withMode(HMAC_CONFIG, GenericSignatureMode.TOKEN);
        assertThatThrownBy(() -> service.create(request("admitad", NetworkAdapterType.GENERIC, "admitad",
                List.of("0.0.0.0/0"), "USD", new BigDecimal("0.3"), 7, token)))
                .isInstanceOf(InvalidRequestException.class).hasMessageContaining("too broad");
    }

    @Test
    void create_shouldReject_whenTokenModeWithoutAllowedIps() {
        GenericPostbackConfig token = withMode(HMAC_CONFIG, GenericSignatureMode.TOKEN);
        assertThatThrownBy(() -> service.create(request("admitad", NetworkAdapterType.GENERIC, "admitad", List.of(),
                "USD", new BigDecimal("0.3"), 7, token))).isInstanceOf(InvalidRequestException.class)
                .hasMessageContaining("TOKEN");
    }

    @Test
    void create_shouldBuildTokenExample_whenTokenModeWithAllowedIps() {
        GenericPostbackConfig token = new GenericPostbackConfig("cid", "tid", null, null, null, List.of(), List.of(),
                List.of(), GenericSignatureMode.TOKEN, "token", List.of());
        AdminNetworkDto dto = service.create(request("admitad", NetworkAdapterType.GENERIC, "admitad",
                List.of("1.2.3.4"), "USD", new BigDecimal("0.3"), 7, token));
        assertThat(dto.postbackUrlExample()).isEqualTo("https://api.example.com/api/public/postback/admitad"
                + "?cid={CLICK_ID}&tid={TXN_ID}&token=<APP_NETWORKS_SECRETS_ADMITAD>");
    }

    @Test
    void create_shouldReject_whenSecretRefUsedByAnotherNetwork() {
        when(networkRepository.existsBySecretRef("admitad")).thenReturn(true);
        assertThatThrownBy(() -> service.create(genericRequest(new BigDecimal("0.3"), List.of())))
                .isInstanceOf(InvalidRequestException.class).hasMessageContaining("secretRef");
    }

    @Test
    void create_shouldReturn409_whenCodeExists() {
        when(networkRepository.existsByCode("admitad")).thenReturn(true);
        assertThatThrownBy(() -> service.create(genericRequest(new BigDecimal("0.3"), List.of())))
                .isInstanceOf(NetworkAlreadyExistsException.class);
    }

    @Test
    void create_shouldReject_whenCodeOrSecretRefInvalid() {
        assertThatThrownBy(() -> service.create(request("Bad-Code", NetworkAdapterType.GENERIC, "admitad",
                List.of(), "USD", new BigDecimal("0.3"), 7, HMAC_CONFIG))).isInstanceOf(InvalidRequestException.class)
                .hasMessageContaining("code");
        assertThatThrownBy(() -> service.create(request("admitad", NetworkAdapterType.GENERIC, "A",
                List.of(), "USD", new BigDecimal("0.3"), 7, HMAC_CONFIG))).isInstanceOf(InvalidRequestException.class)
                .hasMessageContaining("secretRef");
    }

    @Test
    void create_shouldReject_whenCurrencyNotConfigured() {
        assertThatThrownBy(() -> service.create(request("admitad", NetworkAdapterType.GENERIC, "admitad", List.of(),
                "UAH", new BigDecimal("0.3"), 7, HMAC_CONFIG))).isInstanceOf(InvalidRequestException.class)
                .hasMessageContaining("payoutCurrency");
    }

    @Test
    void create_shouldValidateGenericConfig_whenAdapterGeneric() {
        assertThatThrownBy(() -> service.create(request("admitad", NetworkAdapterType.GENERIC, "admitad", List.of(),
                "USD", new BigDecimal("0.3"), 7, null))).isInstanceOf(InvalidRequestException.class)
                .hasMessageContaining("postbackConfig");
        GenericPostbackConfig duplicateNames = new GenericPostbackConfig("id", "id", null, null, null, List.of(),
                List.of(), List.of(), GenericSignatureMode.HMAC_SHA256, "sig", List.of());
        assertThatThrownBy(() -> service.create(request("admitad", NetworkAdapterType.GENERIC, "admitad", List.of(),
                "USD", new BigDecimal("0.3"), 7, duplicateNames))).isInstanceOf(InvalidRequestException.class)
                .hasMessageContaining("distinct");
        GenericPostbackConfig badName = new GenericPostbackConfig("click id", "txn", null, null, null, List.of(),
                List.of(), List.of(), GenericSignatureMode.HMAC_SHA256, "sig", List.of());
        assertThatThrownBy(() -> service.create(request("admitad", NetworkAdapterType.GENERIC, "admitad", List.of(),
                "USD", new BigDecimal("0.3"), 7, badName))).isInstanceOf(InvalidRequestException.class);
        GenericPostbackConfig noMode = new GenericPostbackConfig("click", "txn", null, null, null, List.of(),
                List.of(), List.of(), null, "sig", List.of());
        assertThatThrownBy(() -> service.create(request("admitad", NetworkAdapterType.GENERIC, "admitad", List.of(),
                "USD", new BigDecimal("0.3"), 7, noMode))).isInstanceOf(InvalidRequestException.class)
                .hasMessageContaining("signatureMode");
        GenericPostbackConfig overlapping = new GenericPostbackConfig("click", "txn", null, null, "status",
                List.of("ok"), List.of(), List.of("OK"), GenericSignatureMode.HMAC_SHA256, "sig", List.of());
        assertThatThrownBy(() -> service.create(request("admitad", NetworkAdapterType.GENERIC, "admitad", List.of(),
                "USD", new BigDecimal("0.3"), 7, overlapping))).isInstanceOf(InvalidRequestException.class);
    }

    @Test
    void create_shouldReject_whenCpxResearchWithoutAllowedIps() {
        assertThatThrownBy(() -> service.create(request("cpxtwo", NetworkAdapterType.CPX_RESEARCH, "cpxtwo", List.of(),
                "USD", new BigDecimal("0.30"), 30, null)))
                .isInstanceOf(InvalidRequestException.class).hasMessageContaining("allowedIps");
    }

    @Test
    void postbackUrlExample_shouldBePortalUrl_whenCpxResearch() {
        AdvertiserNetwork network = AdvertiserNetwork.builder().adapterType(NetworkAdapterType.CPX_RESEARCH).build();

        assertThat(NetworkAdminService.postbackUrlExample("https://api.example.com/p/cpxresearch", network))
                .isEqualTo("https://api.example.com/p/cpxresearch?status={status}&trans_id={trans_id}"
                        + "&user_id={user_id}&amount_local={amount_local}&amount_usd={amount_usd}"
                        + "&offer_id={offer_ID}&type={type}&hash={secure_hash}");
    }

    @Test
    void create_shouldReject_whenBitlabsHasPostbackConfig() {
        assertThatThrownBy(() -> service.create(request("bitlabs2", NetworkAdapterType.BITLABS, "bitlabs2",
                List.of(), "USD", new BigDecimal("0.3"), 30, HMAC_CONFIG))).isInstanceOf(InvalidRequestException.class)
                .hasMessageContaining("postbackConfig");
    }

    @Test
    void update_shouldAuditBeforeAndAfter_whenNetworkExists() {
        UUID id = UUID.randomUUID();
        AdvertiserNetwork existing = AdvertiserNetwork.builder().id(id).code("bitlabs").name("BitLabs")
                .adapterType(NetworkAdapterType.BITLABS).secretRef("bitlabs").payoutCurrency("USD")
                .platformMargin(new BigDecimal("0.3000")).holdDays(30).maxPayoutPerConversion(new BigDecimal("20"))
                .build();
        when(networkRepository.findById(id)).thenReturn(Optional.of(existing));

        AdminNetworkDto dto = service.update(id, new UpdateNetworkRequest("BitLabs", "bitlabs",
                List.of("18.199.243.90"), "USD", new BigDecimal("0.35"), 30, new BigDecimal("25"),
                NetworkPostbackMode.QUARANTINE, true, null));

        assertThat(dto.postbackMode()).isEqualTo(NetworkPostbackMode.QUARANTINE);
        assertThat(dto.postbackUrlExample()).isNull();
        ArgumentCaptor<NetworkAuditSnapshot> before = ArgumentCaptor.forClass(NetworkAuditSnapshot.class);
        ArgumentCaptor<NetworkAuditSnapshot> after = ArgumentCaptor.forClass(NetworkAuditSnapshot.class);
        verify(adminAuditService).record(eq(AdminAuditAction.NETWORK_UPDATE), eq("NETWORK"), eq(id),
                before.capture(), after.capture(), isNull());
        assertThat(before.getValue().postbackMode()).isEqualTo(NetworkPostbackMode.ACTIVE);
        assertThat(after.getValue().postbackMode()).isEqualTo(NetworkPostbackMode.QUARANTINE);
        assertThat(after.getValue().platformMargin()).isEqualByComparingTo("0.35");
        verify(postbackSourceAllowlist).reload();
    }

    @Test
    void update_shouldReject_whenNewSecretRefUsedByAnotherNetwork() {
        UUID id = UUID.randomUUID();
        AdvertiserNetwork existing = AdvertiserNetwork.builder().id(id).code("bitlabs")
                .adapterType(NetworkAdapterType.BITLABS).secretRef("bitlabs").build();
        when(networkRepository.findById(id)).thenReturn(Optional.of(existing));
        when(networkRepository.existsBySecretRefAndIdNot("admitad", id)).thenReturn(true);

        assertThatThrownBy(() -> service.update(id, new UpdateNetworkRequest("BitLabs", "admitad", List.of(), "USD",
                new BigDecimal("0.3"), 30, new BigDecimal("20"), NetworkPostbackMode.ACTIVE, true, null)))
                .isInstanceOf(InvalidRequestException.class).hasMessageContaining("secretRef");
    }

    @Test
    void update_shouldThrowNotFound_whenNetworkMissing() {
        UUID id = UUID.randomUUID();
        when(networkRepository.findById(id)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.update(id, new UpdateNetworkRequest("x", "xx", List.of(), "USD",
                new BigDecimal("0.3"), 30, new BigDecimal("20"), NetworkPostbackMode.ACTIVE, true, null)))
                .isInstanceOf(NetworkNotFoundException.class);
    }

    private static CreateNetworkRequest genericRequest(BigDecimal margin, List<String> allowedIps) {
        return request("admitad", NetworkAdapterType.GENERIC, "admitad", allowedIps, "USD", margin, 7, HMAC_CONFIG);
    }

    private static CreateNetworkRequest request(String code, NetworkAdapterType type, String secretRef,
            List<String> allowedIps, String currency, BigDecimal margin, int holdDays, GenericPostbackConfig config) {
        return new CreateNetworkRequest(code, "Admitad", type, secretRef, allowedIps, currency, margin, holdDays,
                new BigDecimal("50"), NetworkPostbackMode.ACTIVE, true, config);
    }

    private static GenericPostbackConfig withMode(GenericPostbackConfig c, GenericSignatureMode mode) {
        return new GenericPostbackConfig(c.clickIdParam(), c.txnIdParam(), c.payoutParam(), c.currencyParam(),
                c.statusParam(), c.approvedValues(), c.pendingValues(), c.reversedValues(), mode, c.signatureParam(),
                c.redactParams());
    }
}
