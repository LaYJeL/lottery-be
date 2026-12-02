package com.game.lottery.service.offerwall;

import com.game.lottery.config.OfferwallProperties;
import com.game.lottery.dto.offerwall.OfferwallProviderDto;
import com.game.lottery.dto.offerwall.OfferwallUrlResponse;
import com.game.lottery.enums.NetworkAdapterType;
import com.game.lottery.exception.OfferwallUnavailableException;
import com.game.lottery.model.AdvertiserNetwork;
import com.game.lottery.repository.AdvertiserNetworkRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

@ExtendWith(MockitoExtension.class)
class OfferwallServiceTest {

    private static final String EXTERNAL_UID = "0000000000000000000abc";

    @Mock
    private AdvertiserNetworkRepository networkRepository;
    @Mock
    private OfferwallIdentityService identityService;
    @Mock
    private BitLabsOfferwallUrlBuilder urlBuilder;

    private final OfferwallProperties properties = new OfferwallProperties();
    private final UUID userId = UUID.randomUUID();
    private AdvertiserNetwork network;
    private OfferwallService service;

    @BeforeEach
    void setUp() {
        network = AdvertiserNetwork.builder().id(UUID.randomUUID()).code("bitlabs").name("BitLabs")
                .adapterType(NetworkAdapterType.BITLABS).active(true).build();
        service = new OfferwallService(properties, networkRepository, identityService, urlBuilder);
        lenient().when(networkRepository.findByCode("bitlabs")).thenReturn(Optional.of(network));
    }

    @Test
    void providers_shouldListBitLabs_whenConfiguredAndNetworkActive() {
        given(urlBuilder.isConfigured()).willReturn(true);

        assertThat(service.providers()).containsExactly(new OfferwallProviderDto("bitlabs", "BitLabs"));
    }

    @Test
    void providers_shouldBeEmpty_whenBuilderNotConfigured() {
        given(urlBuilder.isConfigured()).willReturn(false);

        assertThat(service.providers()).isEmpty();
        verifyNoInteractions(networkRepository);
    }

    @Test
    void providers_shouldBeEmpty_whenNetworkInactiveMissingOrNotBitLabs() {
        given(urlBuilder.isConfigured()).willReturn(true);

        network.setActive(false);
        assertThat(service.providers()).isEmpty();

        network.setActive(true);
        network.setAdapterType(NetworkAdapterType.GENERIC);
        assertThat(service.providers()).isEmpty();

        given(networkRepository.findByCode("bitlabs")).willReturn(Optional.empty());
        assertThat(service.providers()).isEmpty();
    }

    @Test
    void url_shouldUseExternalUidNotUserId_whenAvailable() {
        given(urlBuilder.isConfigured()).willReturn(true);
        given(identityService.getOrCreate(userId, network.getId())).willReturn(EXTERNAL_UID);
        given(urlBuilder.build(EXTERNAL_UID, network))
                .willReturn("https://web.bitlabs.ai/?uid=" + EXTERNAL_UID + "&token=t&theme=DARK");

        OfferwallUrlResponse response = service.url(userId, "bitlabs");

        assertThat(response.provider()).isEqualTo("bitlabs");
        assertThat(response.url()).contains("uid=" + EXTERNAL_UID).doesNotContain(userId.toString());
    }

    @Test
    void url_shouldThrowUnavailable_whenProviderUnknown() {
        assertThatThrownBy(() -> service.url(userId, "tapjoy")).isInstanceOf(OfferwallUnavailableException.class);
        verifyNoInteractions(identityService);
    }

    @Test
    void url_shouldThrowUnavailable_whenNetworkInactive() {
        given(urlBuilder.isConfigured()).willReturn(true);
        network.setActive(false);

        assertThatThrownBy(() -> service.url(userId, "bitlabs")).isInstanceOf(OfferwallUnavailableException.class);
        verifyNoInteractions(identityService);
    }

    @Test
    void url_shouldThrowUnavailable_whenNotConfigured() {
        given(urlBuilder.isConfigured()).willReturn(false);

        assertThatThrownBy(() -> service.url(userId, "bitlabs")).isInstanceOf(OfferwallUnavailableException.class);
        verifyNoInteractions(identityService);
        verify(urlBuilder, never()).build(any(), any());
    }
}
