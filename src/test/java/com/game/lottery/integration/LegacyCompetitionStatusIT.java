package com.game.lottery.integration;

import com.game.lottery.enums.CompetitionStatus;
import com.game.lottery.support.IntegrationTestBase;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.Arrays;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * The legacy seed changesets 013 and 016 stored past competitions with status {@code COMPLETED}, which
 * {@link CompetitionStatus} does not have, so every query that loaded such a row failed (changeset 029 maps them to
 * {@code ENDED}; IMPLEMENTATION_NOTES "Legacy test fixes").
 */
class LegacyCompetitionStatusIT extends IntegrationTestBase {

    private static final String SEEDED_PAST_COMPETITION = "Winter Photography 2025";

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Test
    void migrations_shouldLeaveOnlyStatusesKnownToTheEnum_whenLegacySeedsStoredCompleted() {
        List<String> stored = jdbcTemplate.queryForList(
                "SELECT DISTINCT status FROM lottery.competitions", String.class);

        assertThat(stored).isNotEmpty()
                .isSubsetOf(Arrays.stream(CompetitionStatus.values()).map(Enum::name).toList());
    }

    @Test
    void adminCompetitionList_shouldShowSeededPastCompetitionAsEnded_whenItWasSeededAsCompleted() throws Exception {
        mockMvc.perform(get("/api/v1/admin/competitions").with(adminJwt(UUID.randomUUID())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[?(@.title == '" + SEEDED_PAST_COMPETITION + "')].status", contains("ENDED")));
    }
}
