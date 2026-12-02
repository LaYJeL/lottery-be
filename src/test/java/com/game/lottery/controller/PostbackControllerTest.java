package com.game.lottery.controller;

import com.game.lottery.config.NetworksProperties;
import com.game.lottery.service.UserProvisioningService;
import com.game.lottery.service.postback.PostbackResult;
import com.game.lottery.service.postback.PostbackService;
import com.game.lottery.service.postback.adapter.PostbackOutcome;
import com.game.lottery.service.postback.adapter.PostbackRequest;
import com.game.lottery.support.ControllerSliceTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

import java.net.URI;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@ControllerSliceTest(PostbackController.class)
@Import(NetworksProperties.class)
class PostbackControllerTest {

    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private NetworksProperties networksProperties;
    @MockBean
    private PostbackService postbackService;
    @MockBean
    private UserProvisioningService userProvisioningService;

    @Test
    void postback_shouldPassRawUrlWithoutJwt_andReturnPlainOk() throws Exception {
        networksProperties.setPublicBaseUrl("https://api.example.com/");
        given(postbackService.handle(any())).willReturn(new PostbackResult(PostbackOutcome.APPLIED, null));

        mockMvc.perform(get(URI.create("/api/public/postback/bitlabs?uid=a%2Bb&ref=%5B%25REF%25%5D&hash=00"))
                        .header("User-Agent", "BitLabs/1.0").with(r -> {
                            r.setRemoteAddr("18.199.243.90");
                            return r;
                        }))
                .andExpect(status().isOk())
                .andExpect(content().contentTypeCompatibleWith(MediaType.TEXT_PLAIN))
                .andExpect(content().string("OK"));

        ArgumentCaptor<PostbackRequest> captor = ArgumentCaptor.forClass(PostbackRequest.class);
        verify(postbackService).handle(captor.capture());
        PostbackRequest request = captor.getValue();
        assertThat(request.networkCode()).isEqualTo("bitlabs");
        assertThat(request.httpMethod()).isEqualTo("GET");
        assertThat(request.rawQuery()).isEqualTo("uid=a%2Bb&ref=%5B%25REF%25%5D&hash=00");
        assertThat(request.verificationUrl())
                .isEqualTo("https://api.example.com/api/public/postback/bitlabs?uid=a%2Bb&ref=%5B%25REF%25%5D&hash=00");
        assertThat(request.remoteIp()).isEqualTo("18.199.243.90");
        assertThat(request.userAgent()).isEqualTo("BitLabs/1.0");
    }

    @Test
    void postback_shouldOmitQuestionMark_whenNoQueryString() throws Exception {
        networksProperties.setPublicBaseUrl("http://localhost");
        given(postbackService.handle(any())).willReturn(new PostbackResult(PostbackOutcome.INVALID_REQUEST, null));

        mockMvc.perform(get("/api/public/postback/admitad")).andExpect(status().isBadRequest())
                .andExpect(content().string("INVALID"));

        ArgumentCaptor<PostbackRequest> captor = ArgumentCaptor.forClass(PostbackRequest.class);
        verify(postbackService).handle(captor.capture());
        assertThat(captor.getValue().verificationUrl()).isEqualTo("http://localhost/api/public/postback/admitad");
        assertThat(captor.getValue().rawQuery()).isNull();
    }

    @Test
    void postback_shouldAcceptPost() throws Exception {
        given(postbackService.handle(any())).willReturn(new PostbackResult(PostbackOutcome.DUPLICATE, null));

        mockMvc.perform(post(URI.create("/api/public/postback/admitad?txn_id=1"))).andExpect(status().isOk());

        ArgumentCaptor<PostbackRequest> captor = ArgumentCaptor.forClass(PostbackRequest.class);
        verify(postbackService).handle(captor.capture());
        assertThat(captor.getValue().httpMethod()).isEqualTo("POST");
    }

    @ParameterizedTest
    @CsvSource({ "A-B", "a", "abcdefghijklmnopqrstuvwxyz0123456", "Bitlabs" })
    void postback_shouldReturn404WithoutTouchingService_whenCodeInvalid(String code) throws Exception {
        mockMvc.perform(get("/api/public/postback/" + code))
                .andExpect(status().isNotFound())
                .andExpect(content().string("NOT_FOUND"));
        verifyNoInteractions(postbackService);
    }

    @ParameterizedTest
    @CsvSource({ "IGNORED,200,OK", "UNKNOWN_USER,200,OK", "UNMATCHED,200,OK", "NEEDS_REVIEW,200,OK",
            "REJECTED_IP,403,FORBIDDEN", "REJECTED_SIGNATURE,403,FORBIDDEN", "REJECTED_DISABLED,403,FORBIDDEN",
            "UNKNOWN_NETWORK,404,NOT_FOUND", "CONFIG_ERROR,500,ERROR", "INTERNAL_ERROR,500,ERROR" })
    void postback_shouldMapOutcome(PostbackOutcome outcome, int httpStatus, String body) throws Exception {
        given(postbackService.handle(any())).willReturn(new PostbackResult(outcome, null));

        mockMvc.perform(get("/api/public/postback/bitlabs?tx=1"))
                .andExpect(status().is(httpStatus))
                .andExpect(content().string(body));
    }

    @Test
    void postback_shouldReturn405_whenMethodNotAllowed() throws Exception {
        mockMvc.perform(put("/api/public/postback/bitlabs")).andExpect(status().isMethodNotAllowed());
        verifyNoInteractions(postbackService);
    }
}
