package com.game.lottery.service;

import com.game.lottery.config.LegacyFeatureProperties;
import com.game.lottery.dto.CompetitionDto;
import com.game.lottery.dto.CompetitionEntryDto;
import com.game.lottery.enums.EntryStatus;
import com.game.lottery.exception.CompetitionNotFoundException;
import com.game.lottery.exception.FeatureDisabledException;
import com.game.lottery.mapper.CompetitionEntryMapper;
import com.game.lottery.mapper.CompetitionMapper;
import com.game.lottery.model.Competition;
import com.game.lottery.model.CompetitionEntry;
import com.game.lottery.model.UserProfile;
import com.game.lottery.repository.CompetitionEntryRepository;
import com.game.lottery.repository.CompetitionRepository;
import com.game.lottery.repository.UserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Spy;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;

import java.math.BigDecimal;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class CompetitionServiceTest {

    @Mock
    private CompetitionRepository competitionRepository;

    @Mock
    private CompetitionEntryRepository competitionEntryRepository;

    @Mock
    private WalletService walletService;

    @Mock
    private UserRepository userRepository;

    @Mock
    private CompetitionMapper competitionMapper;

    @Mock
    private CompetitionEntryMapper competitionEntryMapper;

    @Spy
    private LegacyFeatureProperties legacy = new LegacyFeatureProperties();

    @InjectMocks
    private CompetitionService competitionService;

    private UUID userId;
    private UUID competitionId;
    private Competition competition;
    private CompetitionEntry competitionEntry;

    @BeforeEach
    void setUp() {
        userId = UUID.randomUUID();
        competitionId = UUID.randomUUID();
        competition = Competition.builder()
                .id(competitionId)
                .title("Test Competition")
                .status(com.game.lottery.enums.CompetitionStatus.ACTIVE)
                .entryFee(java.math.BigDecimal.ZERO)
                .participantsCount(0)
                .participantsCount(0)
                .build();
        competitionEntry = new CompetitionEntry();
        competitionEntry.setId(UUID.randomUUID());
        competitionEntry.setCompetition(competition);
    }

    @Test
    void getCompetitionById_shouldReturnCompetition_whenExists() {
        when(competitionRepository.findById(competitionId)).thenReturn(Optional.of(competition));
        when(competitionEntryRepository.findByCompetition_IdAndUser_UserId(competitionId, userId))
                .thenReturn(Optional.empty());
        when(competitionMapper.toDto(eq(competition), eq(false))).thenReturn(CompetitionDto.builder()
                .id(competitionId)
                .title("Test Competition")
                .isEntered(false)
                .participantsCount(0)
                .build());

        CompetitionDto result = competitionService.getCompetitionById(userId, competitionId);

        assertThat(result).isNotNull();
        assertThat(result.getId()).isEqualTo(competitionId);
        assertThat(result.isEntered()).isFalse();
    }

    @Test
    void getCompetitionById_shouldReturnCompetitionWithEnteredTrue_whenUserHasEntered() {
        when(competitionRepository.findById(competitionId)).thenReturn(Optional.of(competition));
        when(competitionEntryRepository.findByCompetition_IdAndUser_UserId(competitionId, userId))
                .thenReturn(Optional.of(competitionEntry));
        when(competitionMapper.toDto(eq(competition), eq(true))).thenReturn(CompetitionDto.builder()
                .id(competitionId)
                .title("Test Competition")
                .isEntered(true)
                .participantsCount(0)
                .build());

        CompetitionDto result = competitionService.getCompetitionById(userId, competitionId);

        assertThat(result).isNotNull();
        assertThat(result.getId()).isEqualTo(competitionId);
        assertThat(result.isEntered()).isTrue();
    }

    @Test
    void getCompetitionById_shouldThrowException_whenCompetitionNotFound() {
        when(competitionRepository.findById(competitionId)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> competitionService.getCompetitionById(userId, competitionId))
                .isInstanceOf(CompetitionNotFoundException.class)
                .hasMessageContaining("Competition not found");
    }

    @Test
    void joinCompetition_shouldIncrementParticipantsCount_whenUserJoins() {
        legacy.setFreeCompetitionsEnabled(true);
        UUID userId = UUID.randomUUID();
        UUID competitionId = UUID.randomUUID();
        Competition competition = Competition.builder()
                .id(competitionId)
                .title("Test Competition")
                .status(com.game.lottery.enums.CompetitionStatus.ACTIVE)
                .entryFee(java.math.BigDecimal.ZERO)
                .participantsCount(0)
                .build();

        UserProfile profile = new UserProfile();
        profile.setUserId(userId);
        com.game.lottery.model.User user = new com.game.lottery.model.User();
        user.setProfile(profile);

        when(competitionRepository.findById(competitionId)).thenReturn(Optional.of(competition));
        when(competitionEntryRepository.findByCompetition_IdAndUser_UserId(competitionId, userId))
                .thenReturn(Optional.empty());
        when(userRepository.findById(userId)).thenReturn(Optional.of(user));

        competitionService.joinCompetition(userId, competitionId);

        assertThat(competition.getParticipantsCount()).isEqualTo(1);
        org.mockito.Mockito.verify(competitionRepository).save(competition);
    }

    @Test
    void getActiveCompetitions_shouldReturnPagedResults() {
        Pageable pageable = Pageable.ofSize(10);
        Page<Competition> page = new PageImpl<>(List.of(competition));

        when(competitionRepository.findByStatus(eq(com.game.lottery.enums.CompetitionStatus.ACTIVE),
                any(Pageable.class)))
                .thenReturn(page);
        // The service resolves "entered" status via the batched findEnteredCompetitionIds
        // query (not findByUser_UserId); none entered here.
        when(competitionEntryRepository.findEnteredCompetitionIds(eq(userId), anyList()))
                .thenReturn(Collections.emptyList());
        when(competitionMapper.toDto(any(Competition.class), eq(false))).thenAnswer(i -> {
            Competition c = i.getArgument(0);
            return CompetitionDto.builder()
                    .id(c.getId())
                    .title(c.getTitle())
                    .participantsCount(c.getParticipantsCount())
                    .isEntered(false)
                    .build();
        });

        Page<CompetitionDto> result = competitionService.getActiveCompetitions(userId, pageable);

        assertThat(result).isNotNull();
        assertThat(result.getTotalElements()).isEqualTo(1);
        assertThat(result.getContent().get(0).getId()).isEqualTo(competitionId);
    }

    @Test
    void getMyEntries_Success() {
        when(competitionEntryRepository.findByUser_UserId(userId)).thenReturn(List.of(competitionEntry));
        when(competitionEntryMapper.toDto(competitionEntry)).thenReturn(CompetitionEntryDto.builder().build());

        List<CompetitionEntryDto> result = competitionService.getMyEntries(userId);

        assertThat(result).isNotNull();
        assertThat(result).hasSize(1);
    }

    @Test
    void joinCompetition_shouldThrowFeatureDisabled_whenFreeCompetitionsDisabled() {
        when(competitionRepository.findById(competitionId)).thenReturn(Optional.of(competition));

        assertThatThrownBy(() -> competitionService.joinCompetition(userId, competitionId))
                .isInstanceOf(FeatureDisabledException.class)
                .hasMessage("Feature disabled: competitions");
        verifyNoInteractions(walletService, competitionEntryRepository);
    }

    @Test
    void joinCompetition_shouldThrowFeatureDisabled_whenPaidCompetitionsDisabled() {
        legacy.setFreeCompetitionsEnabled(true); // free flag must not unlock paid entries
        competition.setEntryFee(new BigDecimal("5.00"));
        when(competitionRepository.findById(competitionId)).thenReturn(Optional.of(competition));

        assertThatThrownBy(() -> competitionService.joinCompetition(userId, competitionId))
                .isInstanceOf(FeatureDisabledException.class);
        verifyNoInteractions(walletService, competitionEntryRepository);
    }

    @Test
    void joinCompetition_shouldChargeFee_whenPaidCompetitionsEnabled() {
        legacy.setPaidCompetitionsEnabled(true);
        competition.setEntryFee(new BigDecimal("5.00"));
        UserProfile profile = new UserProfile();
        profile.setUserId(userId);
        com.game.lottery.model.User user = new com.game.lottery.model.User();
        user.setProfile(profile);
        when(competitionRepository.findById(competitionId)).thenReturn(Optional.of(competition));
        when(competitionEntryRepository.findByCompetition_IdAndUser_UserId(competitionId, userId))
                .thenReturn(Optional.empty());
        when(userRepository.findById(userId)).thenReturn(Optional.of(user));

        competitionService.joinCompetition(userId, competitionId);

        verify(walletService).spendForCompetition(eq(userId), eq(new BigDecimal("5.00")), anyString());
        assertThat(competition.getParticipantsCount()).isEqualTo(1);
    }

    @Test
    void submitEntry_shouldThrowFeatureDisabled_whenFreeCompetitionsDisabled() {
        legacy.setPaidCompetitionsEnabled(true); // paid flag must not unlock free entries
        competitionEntry.setStatus(EntryStatus.PENDING);
        when(competitionEntryRepository.findByCompetition_IdAndUser_UserId(competitionId, userId))
                .thenReturn(Optional.of(competitionEntry));

        assertThatThrownBy(() -> competitionService.submitEntry(userId, competitionId, "content"))
                .isInstanceOf(FeatureDisabledException.class);
        verify(competitionEntryRepository, never()).save(any(CompetitionEntry.class));
    }

    @Test
    void submitEntry_shouldThrowFeatureDisabled_whenPaidCompetitionsDisabled() {
        legacy.setFreeCompetitionsEnabled(true);
        competition.setEntryFee(new BigDecimal("5.00"));
        competitionEntry.setStatus(EntryStatus.PENDING);
        when(competitionEntryRepository.findByCompetition_IdAndUser_UserId(competitionId, userId))
                .thenReturn(Optional.of(competitionEntry));

        assertThatThrownBy(() -> competitionService.submitEntry(userId, competitionId, "content"))
                .isInstanceOf(FeatureDisabledException.class);
        verify(competitionEntryRepository, never()).save(any(CompetitionEntry.class));
    }

    @Test
    void submitEntry_shouldPublishEntry_whenFreeCompetitionsEnabled() {
        legacy.setFreeCompetitionsEnabled(true);
        competitionEntry.setStatus(EntryStatus.PENDING);
        when(competitionEntryRepository.findByCompetition_IdAndUser_UserId(competitionId, userId))
                .thenReturn(Optional.of(competitionEntry));

        competitionService.submitEntry(userId, competitionId, "content");

        assertThat(competitionEntry.getStatus()).isEqualTo(EntryStatus.PUBLISHED);
        verify(competitionEntryRepository).save(competitionEntry);
    }
}
