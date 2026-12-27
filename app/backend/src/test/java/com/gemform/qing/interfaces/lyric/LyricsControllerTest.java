package com.gemform.qing.interfaces.lyric;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.gemform.qing.application.lyric.LyricsSearchService;
import com.gemform.qing.domain.lyric.CommonParameterException;
import com.gemform.qing.domain.lyric.LyricsParameterException;
import com.gemform.qing.domain.lyric.LyricsResult;
import com.gemform.qing.domain.lyric.LyricsSourceException;
import com.gemform.qing.interfaces.common.ApiResultDTO;
import com.gemform.qing.interfaces.common.GlobalExceptionHandler;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.servlet.resource.NoResourceFoundException;

/** 单元测试：{@link LyricsController} 的响应壳与错误码映射（standalone MockMvc）。 */
class LyricsControllerTest {

    private LyricsSearchService lyricsSearchService;
    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        lyricsSearchService = mock(LyricsSearchService.class);
        mockMvc =
                MockMvcBuilders.standaloneSetup(new LyricsController(lyricsSearchService))
                        .setControllerAdvice(new GlobalExceptionHandler())
                        .build();
    }

    @Test
    void search_whenValidRequest_returnsSuccessShellWithData() throws Exception {
        when(lyricsSearchService.search(any(), any(), any()))
                .thenReturn(
                        List.of(
                                new LyricsResult(
                                        7603058L,
                                        "Hey Jude",
                                        "The Beatles",
                                        "Singles",
                                        426.0,
                                        "[00:00.10] Hey Jude")));

        mockMvc.perform(
                        get("/api/lyrics/search")
                                .param("artist", "The Beatles")
                                .param("title", "Hey Jude"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.message").value("success"))
                .andExpect(jsonPath("$.errors").isEmpty())
                .andExpect(jsonPath("$.data[0].trackName").value("Hey Jude"))
                .andExpect(jsonPath("$.data[0].plainLyrics").doesNotExist());
    }

    @Test
    void search_whenNoResults_returnsSuccessWithEmptyData() throws Exception {
        when(lyricsSearchService.search(any(), any(), any())).thenReturn(List.of());

        mockMvc.perform(get("/api/lyrics/search").param("artist", "nobody"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data").isEmpty());
    }

    @Test
    void search_whenBothParamsBlank_returns400Lyric1101() throws Exception {
        when(lyricsSearchService.search(any(), any(), any()))
                .thenThrow(new LyricsParameterException("artist and title must not both be blank"));

        mockMvc.perform(get("/api/lyrics/search"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(1))
                .andExpect(jsonPath("$.data").doesNotExist())
                .andExpect(jsonPath("$.errors[0].errCode").value("LYRIC_1101"));
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 51})
    void search_whenLimitOutOfRange_returns400Common1001(int limit) throws Exception {
        mockMvc.perform(
                        get("/api/lyrics/search")
                                .param("artist", "artist")
                                .param("title", "title")
                                .param("limit", String.valueOf(limit)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(1))
                .andExpect(jsonPath("$.errors[0].errCode").value("COMMON_1001"));

        verifyNoInteractions(lyricsSearchService);
    }

    @Test
    void search_whenServiceThrowsCommonParameter_returns400Common1001() throws Exception {
        when(lyricsSearchService.search(any(), any(), any()))
                .thenThrow(new CommonParameterException("limit out of range"));

        mockMvc.perform(get("/api/lyrics/search").param("artist", "a").param("title", "b"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(1))
                .andExpect(jsonPath("$.errors[0].errCode").value("COMMON_1001"));
    }

    @Test
    void search_whenLimitNotNumber_returns400Common1001() throws Exception {
        mockMvc.perform(
                        get("/api/lyrics/search")
                                .param("artist", "artist")
                                .param("title", "title")
                                .param("limit", "abc"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(1))
                .andExpect(jsonPath("$.errors[0].errCode").value("COMMON_1001"));
    }

    @Test
    void search_whenArtistTooLong_returns400Common1001() throws Exception {
        String tooLongArtist = "a".repeat(201);

        mockMvc.perform(
                        get("/api/lyrics/search")
                                .param("artist", tooLongArtist)
                                .param("title", "title"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(1))
                .andExpect(jsonPath("$.errors[0].errCode").value("COMMON_1001"));

        verifyNoInteractions(lyricsSearchService);
    }

    @Test
    void search_whenUpstreamFails_returns503Lyric1102() throws Exception {
        when(lyricsSearchService.search(any(), any(), any()))
                .thenThrow(new LyricsSourceException("lyrics source unavailable"));

        mockMvc.perform(get("/api/lyrics/search").param("artist", "artist"))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value(1))
                .andExpect(jsonPath("$.errors[0].errCode").value("LYRIC_1102"))
                .andExpect(jsonPath("$.errors[0].msgCn").value("歌词服务暂不可用，请稍后重试"));
    }

    @Test
    void search_whenUnexpectedException_returns500System1000() throws Exception {
        when(lyricsSearchService.search(any(), any(), any()))
                .thenThrow(new IllegalStateException("secret internal detail"));

        mockMvc.perform(get("/api/lyrics/search").param("artist", "artist"))
                .andExpect(status().isInternalServerError())
                .andExpect(jsonPath("$.code").value(1))
                .andExpect(jsonPath("$.errors[0].errCode").value("SYSTEM_1000"))
                .andExpect(content().string(not(containsString("secret internal detail"))));
    }

    @Test
    void handleNoResourceFound_whenUnmappedPath_returns404Common1004() {
        GlobalExceptionHandler handler = new GlobalExceptionHandler();

        ResponseEntity<ApiResultDTO<Void>> response =
                handler.handleNoResourceFound(
                        new NoResourceFoundException(
                                HttpMethod.GET, "/api/not-exists", "/api/not-exists"));

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(response.getBody()).isNotNull();
        assertThat(response.getBody().code()).isEqualTo(1);
        assertThat(response.getBody().errors()).hasSize(1);
        assertThat(response.getBody().errors().get(0).errCode()).isEqualTo("COMMON_1004");
    }
}
