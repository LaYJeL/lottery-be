package com.game.lottery.service.offer;

import com.game.lottery.dto.offer.OfferDto;
import com.game.lottery.mapper.OfferMapperImpl;
import com.game.lottery.model.AdvertiserNetwork;
import com.game.lottery.model.Offer;
import com.game.lottery.model.UserProfile;
import com.game.lottery.repository.AdvertiserNetworkRepository;
import com.game.lottery.repository.OfferRepository;
import com.game.lottery.repository.UserProfileRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyIterable;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class OfferServiceTest {

    @Mock
    private OfferRepository offerRepository;
    @Mock
    private AdvertiserNetworkRepository networkRepository;
    @Mock
    private UserProfileRepository userProfileRepository;

    private final UUID userId = UUID.randomUUID();
    private final AdvertiserNetwork network = AdvertiserNetwork.builder().id(UUID.randomUUID()).code("admitad")
            .build();
    private OfferService service;

    @BeforeEach
    void setUp() {
        service = new OfferService(offerRepository, networkRepository, userProfileRepository, new OfferMapperImpl());
        Offer offer = Offer.builder().id(UUID.randomUUID()).network(network).title("Install app").rewardPoints(1500)
                .countryCodes(List.of("UA")).build();
        when(offerRepository.findVisible(any(), any(Pageable.class))).thenReturn(new PageImpl<>(List.of(offer)));
        when(networkRepository.findAllById(anyIterable())).thenReturn(List.of(network));
    }

    @Test
    void listVisible_shouldFilterByIsoProfileCountryWithoutSort_whenCountrySet() {
        profileCountry("UA");

        Page<OfferDto> page = service.listVisible(userId, PageRequest.of(1, 5, Sort.by("title")));

        ArgumentCaptor<Pageable> pageable = ArgumentCaptor.forClass(Pageable.class);
        verify(offerRepository).findVisible(eq("UA"), pageable.capture());
        assertThat(pageable.getValue().getSort().isUnsorted()).isTrue();
        assertThat(pageable.getValue().getPageNumber()).isEqualTo(1);
        assertThat(pageable.getValue().getPageSize()).isEqualTo(5);
        assertThat(page.getContent()).singleElement().satisfies(dto -> {
            assertThat(dto.networkCode()).isEqualTo("admitad");
            assertThat(dto.rewardPoints()).isEqualTo(1500);
            assertThat(dto.countryCodes()).containsExactly("UA");
        });
        verify(networkRepository, times(1)).findAllById(anyIterable());
    }

    @Test
    void listVisible_shouldPassNullCountry_whenProfileCountryNotIso() {
        profileCountry("Ukraine");

        service.listVisible(userId, PageRequest.of(0, 20));

        verify(offerRepository).findVisible(isNull(), any(Pageable.class));
    }

    @Test
    void listVisible_shouldPassNullCountry_whenNoProfile() {
        when(userProfileRepository.findById(userId)).thenReturn(Optional.empty());

        service.listVisible(userId, PageRequest.of(0, 20));

        verify(offerRepository).findVisible(isNull(), any(Pageable.class));
    }

    private void profileCountry(String country) {
        when(userProfileRepository.findById(userId)).thenReturn(Optional.of(UserProfile.builder().userId(userId)
                .country(country).build()));
    }
}
