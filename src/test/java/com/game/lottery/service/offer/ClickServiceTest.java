package com.game.lottery.service.offer;

import com.game.lottery.config.ClicksProperties;
import com.game.lottery.dto.offer.OfferClickResponse;
import com.game.lottery.exception.OfferNotAvailableException;
import com.game.lottery.exception.OfferNotFoundException;
import com.game.lottery.model.AdvertiserNetwork;
import com.game.lottery.model.Click;
import com.game.lottery.model.Offer;
import com.game.lottery.model.UserProfile;
import com.game.lottery.repository.ClickRepository;
import com.game.lottery.repository.OfferRepository;
import com.game.lottery.repository.UserProfileRepository;
import com.game.lottery.service.postback.HmacUtils;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class ClickServiceTest {

    private static final Instant NOW = Instant.parse("2026-12-02T12:00:00Z");
    private static final String TEMPLATE = "https://track.example.com/c?sub={click_id}&src=lottery";

    @Mock
    private OfferRepository offerRepository;
    @Mock
    private ClickRepository clickRepository;
    @Mock
    private UserProfileRepository userProfileRepository;

    private final ClicksProperties clicksProperties = new ClicksProperties();
    private final UUID userId = UUID.randomUUID();
    private final UUID offerId = UUID.randomUUID();
    private final AdvertiserNetwork network = AdvertiserNetwork.builder().id(UUID.randomUUID()).code("admitad")
            .active(true).build();
    private Offer offer;
    private ClickService service;

    @BeforeEach
    void setUp() {
        clicksProperties.setIpHashPepper("pepper");
        offer = Offer.builder().id(offerId).network(network).trackingUrlTemplate(TEMPLATE).active(true)
                .countryCodes(new ArrayList<>()).build();
        when(offerRepository.findWithNetworkById(offerId)).thenReturn(Optional.of(offer));
        when(clickRepository.save(any(Click.class))).thenAnswer(invocation -> {
            Click click = invocation.getArgument(0);
            click.setClickId(UUID.randomUUID());
            return click;
        });
        service = new ClickService(offerRepository, clickRepository, userProfileRepository, new TrackingUrlBuilder(),
                clicksProperties, Clock.fixed(NOW, ZoneOffset.UTC));
    }

    @Test
    void createClick_shouldSubstituteClickIdAndStoreHashedIp_whenOfferAvailable() {
        profileCountry("UA");

        OfferClickResponse response = service.createClick(userId, offerId,
                new ClickRequestContext("203.0.113.7", "Mozilla/5.0", null));

        ArgumentCaptor<Click> saved = ArgumentCaptor.forClass(Click.class);
        verify(clickRepository).save(saved.capture());
        Click click = saved.getValue();
        assertThat(response.clickId()).isEqualTo(click.getClickId());
        assertThat(response.redirectUrl())
                .isEqualTo("https://track.example.com/c?sub=" + click.getClickId() + "&src=lottery");
        assertThat(click.getIpHash()).isEqualTo(HmacUtils.hmacHex("HmacSHA256", "pepper", "203.0.113.7"))
                .hasSize(64);
        assertThat(click.getUserId()).isEqualTo(userId);
        assertThat(click.getNetwork()).isSameAs(network);
        assertThat(click.getProfileCountryCode()).isEqualTo("UA");
        assertThat(click.getIpCountryCode()).isNull();
        assertThat(click.getCreatedAt()).isEqualTo(NOW);
    }

    @Test
    void createClick_shouldStoreNullIpHash_whenPepperBlank() {
        clicksProperties.setIpHashPepper("");

        service.createClick(userId, offerId, new ClickRequestContext("203.0.113.7", null, null));

        ArgumentCaptor<Click> saved = ArgumentCaptor.forClass(Click.class);
        verify(clickRepository).save(saved.capture());
        assertThat(saved.getValue().getIpHash()).isNull();
    }

    @Test
    void createClick_shouldTreatNonIsoProfileCountryAsNull_whenLegacyFreeText() {
        profileCountry("Ukraine");

        service.createClick(userId, offerId, new ClickRequestContext("203.0.113.7", null, null));

        ArgumentCaptor<Click> saved = ArgumentCaptor.forClass(Click.class);
        verify(clickRepository).save(saved.capture());
        assertThat(saved.getValue().getProfileCountryCode()).isNull();
    }

    @Test
    void createClick_shouldRejectProfileCountryMismatch_whenOfferRestricted() {
        offer.setCountryCodes(new ArrayList<>(List.of("UA")));
        profileCountry("PL");

        assertThatThrownBy(() -> service.createClick(userId, offerId,
                new ClickRequestContext("203.0.113.7", null, null))).isInstanceOf(OfferNotAvailableException.class);

        profileCountry("Ukraine");
        assertThatThrownBy(() -> service.createClick(userId, offerId,
                new ClickRequestContext("203.0.113.7", null, null))).isInstanceOf(OfferNotAvailableException.class);
        verify(clickRepository, never()).save(any());
    }

    @Test
    void createClick_shouldRejectGeoMismatch_whenHeaderConfiguredAndCountryNotListed() {
        clicksProperties.setGeoCountryHeader("CF-IPCountry");
        offer.setCountryCodes(new ArrayList<>(List.of("UA")));
        profileCountry("UA");

        assertThatThrownBy(() -> service.createClick(userId, offerId,
                new ClickRequestContext("203.0.113.7", null, "DE"))).isInstanceOf(OfferNotAvailableException.class);
        verify(clickRepository, never()).save(any());
    }

    @Test
    void createClick_shouldStoreIpCountry_whenHeaderConfiguredAndIso() {
        clicksProperties.setGeoCountryHeader("CF-IPCountry");
        offer.setCountryCodes(new ArrayList<>(List.of("UA")));
        profileCountry("UA");

        service.createClick(userId, offerId, new ClickRequestContext("203.0.113.7", null, "UA"));

        ArgumentCaptor<Click> saved = ArgumentCaptor.forClass(Click.class);
        verify(clickRepository).save(saved.capture());
        assertThat(saved.getValue().getIpCountryCode()).isEqualTo("UA");
    }

    @Test
    void createClick_shouldIgnoreGeoHeader_whenNotConfiguredOrNotIso() {
        offer.setCountryCodes(new ArrayList<>(List.of("UA")));
        profileCountry("UA");

        service.createClick(userId, offerId, new ClickRequestContext("203.0.113.7", null, "DE"));
        clicksProperties.setGeoCountryHeader("CF-IPCountry");
        service.createClick(userId, offerId, new ClickRequestContext("203.0.113.7", null, "T1"));

        ArgumentCaptor<Click> saved = ArgumentCaptor.forClass(Click.class);
        verify(clickRepository, org.mockito.Mockito.times(2)).save(saved.capture());
        assertThat(saved.getAllValues()).extracting(Click::getIpCountryCode).containsOnlyNulls();
    }

    @Test
    void createClick_shouldReject_whenOfferOrNetworkInactive() {
        offer.setActive(false);
        assertThatThrownBy(() -> service.createClick(userId, offerId,
                new ClickRequestContext("203.0.113.7", null, null))).isInstanceOf(OfferNotAvailableException.class);
        offer.setActive(true);
        network.setActive(false);
        assertThatThrownBy(() -> service.createClick(userId, offerId,
                new ClickRequestContext("203.0.113.7", null, null))).isInstanceOf(OfferNotAvailableException.class);
    }

    @Test
    void createClick_shouldThrowNotFound_whenOfferMissing() {
        UUID missing = UUID.randomUUID();
        when(offerRepository.findWithNetworkById(missing)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.createClick(userId, missing,
                new ClickRequestContext("203.0.113.7", null, null))).isInstanceOf(OfferNotFoundException.class);
    }

    @Test
    void createClick_shouldTruncateUserAgent_whenLongerThan512() {
        service.createClick(userId, offerId, new ClickRequestContext("203.0.113.7", "x".repeat(600), null));

        ArgumentCaptor<Click> saved = ArgumentCaptor.forClass(Click.class);
        verify(clickRepository).save(saved.capture());
        assertThat(saved.getValue().getUserAgent()).hasSize(512);
    }

    @Test
    void build_shouldUrlEncodeClickId_whenSubstituting() {
        UUID clickId = UUID.fromString("3f2c0000-0000-4000-8000-000000000001");
        assertThat(new TrackingUrlBuilder().build("https://t.example/?a={click_id}&b={click_id}", clickId))
                .isEqualTo("https://t.example/?a=" + clickId + "&b=" + clickId);
    }

    private void profileCountry(String country) {
        when(userProfileRepository.findById(userId)).thenReturn(Optional.of(UserProfile.builder().userId(userId)
                .country(country).build()));
    }
}
