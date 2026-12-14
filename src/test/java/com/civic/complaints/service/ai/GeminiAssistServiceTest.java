package com.civic.complaints.service.ai;

import com.civic.complaints.config.AppAiProperties;
import com.civic.complaints.dto.ai.AiDtos.ChatTurn;
import com.civic.complaints.dto.ai.AiDtos.DescribeAssistRequest;
import com.civic.complaints.dto.ai.AiDtos.DescribeAssistResponse;
import com.civic.complaints.exception.AiServiceException;
import com.civic.complaints.exception.RateLimitExceededException;
import com.civic.complaints.security.RateLimitService;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.core.WireMockConfiguration;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

import static com.github.tomakehurst.wiremock.client.WireMock.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.asyncDispatch;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class GeminiAssistServiceTest {

    private WireMockServer wireMock;
    private ObjectMapper objectMapper;

    @BeforeEach
    void setUp() {
        wireMock = new WireMockServer(WireMockConfiguration.wireMockConfig().dynamicPort());
        wireMock.start();
        objectMapper = new ObjectMapper();
    }

    @AfterEach
    void tearDown() {
        if (wireMock != null) {
            wireMock.stop();
        }
    }

    private GeminiAssistService buildService(String provider, String apiKey) {
        AppAiProperties props = new AppAiProperties();
        props.setProvider(provider);
        props.setGeminiApiKey(apiKey);
        props.setGeminiModel("gemini-2.5-flash");
        props.setBaseUrl(wireMock.baseUrl());
        props.setConnectTimeoutMs(2000);
        props.setReadTimeoutMs(3000);
        return new GeminiAssistService(props, objectMapper);
    }

    @Test
    @DisplayName("Refuses with friendly 503 when GEMINI_API_KEY is not configured")
    void missingApiKeyReturns503FriendlyError() {
        GeminiAssistService service = buildService("aistudio", "");
        DescribeAssistRequest req = DescribeAssistRequest.builder()
                .message("Help me describe broken streetlight")
                .build();

        AiServiceException ex = assertThrows(AiServiceException.class, () -> service.assist(req));
        assertEquals(HttpStatus.SERVICE_UNAVAILABLE, ex.getStatus());
        assertFalse(ex.getMessage().contains("GEMINI_API_KEY"));
    }

    @Test
    @DisplayName("AI Studio provider hits /v1beta path with x-goog-api-key header and extracts [DESCRIPTION]")
    void aiStudioProviderSendsServerSideHeaderAndExtractsSuggestedDescription() {
        wireMock.stubFor(post(urlPathEqualTo("/v1beta/models/gemini-2.5-flash:generateContent"))
                .willReturn(okJson("""
                        {
                          "candidates": [
                            {
                              "content": {
                                "parts": [
                                  {
                                    "text": "Here is a clear draft you can review:\\n[DESCRIPTION]\\nStreetlight pole #14 near Anna Salai bus stop has been non-functional for 4 nights, creating a dark pedestrian hazard after 7 PM.\\n[/DESCRIPTION]\\nLet me know if you want to adjust anything."
                                  }
                                ]
                              },
                              "finishReason": "STOP"
                            }
                          ]
                        }
                        """)));

        List<ChatTurn> twelveTurns = new ArrayList<>();
        for (int i = 1; i <= 12; i++) {
            twelveTurns.add(ChatTurn.builder().role(i % 2 == 0 ? "model" : "user").text("Turn " + i).build());
        }

        GeminiAssistService service = buildService("aistudio", "test-secret-gemini-key");
        DescribeAssistRequest req = DescribeAssistRequest.builder()
                .message("Improve my text")
                .categoryName("Electrical & Street Lighting")
                .address("Anna Salai near Gemini Flyover")
                .wardLabel("Ward 12")
                .currentDescription("Light is off")
                .language("en")
                .history(twelveTurns)
                .build();

        DescribeAssistResponse res = service.assist(req);
        assertFalse(res.isBlocked());
        assertNotNull(res.getSuggestedDescription());
        assertTrue(res.getSuggestedDescription().contains("Streetlight pole #14"));

        wireMock.verify(1, postRequestedFor(urlPathEqualTo("/v1beta/models/gemini-2.5-flash:generateContent"))
                .withHeader("x-goog-api-key", equalTo("test-secret-gemini-key"))
                .withoutQueryParam("key")
                .withRequestBody(containing("HARM_CATEGORY_HARASSMENT"))
                .withRequestBody(containing("\"role\":\"user\""))
                .withRequestBody(containing("Turn 12"))
                .withRequestBody(notContaining("\"Turn 1\""))
                .withRequestBody(notContaining("\"Turn 2\"")));
    }

    @Test
    @DisplayName("Vertex Express provider hits /v1/publishers/google path with role=user contents")
    void vertexExpressProviderRoutesToPublisherEndpoint() {
        wireMock.stubFor(post(urlPathEqualTo("/v1/publishers/google/models/gemini-2.5-flash:generateContent"))
                .willReturn(okJson("""
                        {
                          "candidates": [
                            {
                              "content": {
                                "parts": [
                                  {
                                    "text": "[DESCRIPTION]\\nOverflowing garbage bin outside Tambaram Railway Gate for 3 days causing foul odor and stray dog hazard.\\n[/DESCRIPTION]"
                                  }
                                ]
                              },
                              "finishReason": "STOP"
                            }
                          ]
                        }
                        """)));

        GeminiAssistService service = buildService("vertex-express", "AQ.VertexExpressSecretKey");
        DescribeAssistResponse res = service.assist(DescribeAssistRequest.builder()
                .message("Help me describe this")
                .categoryName("Solid Waste Management")
                .address("Tambaram Railway Gate")
                .language("en")
                .build());

        assertFalse(res.isBlocked());
        assertNotNull(res.getSuggestedDescription());
        assertTrue(res.getSuggestedDescription().contains("Tambaram Railway Gate"));

        wireMock.verify(1, postRequestedFor(urlPathEqualTo("/v1/publishers/google/models/gemini-2.5-flash:generateContent"))
                .withHeader("x-goog-api-key", equalTo("AQ.VertexExpressSecretKey"))
                .withoutQueryParam("key")
                .withRequestBody(containing("\"role\":\"user\""))
                .withRequestBody(containing("Solid Waste Management")));
    }

    @Test
    @DisplayName("Handles Gemini safety block gracefully without exposing internal errors")
    void handlesSafetyBlockGracefully() {
        wireMock.stubFor(post(urlPathEqualTo("/v1beta/models/gemini-2.5-flash:generateContent"))
                .willReturn(okJson("""
                        {
                          "candidates": [
                            { "finishReason": "SAFETY" }
                          ]
                        }
                        """)));

        GeminiAssistService service = buildService("aistudio", "test-secret-gemini-key");
        DescribeAssistResponse res = service.assist(DescribeAssistRequest.builder()
                .message("test message")
                .language("ta")
                .build());

        assertTrue(res.isBlocked());
        assertNull(res.getSuggestedDescription());
        assertFalse(res.getReply().isBlank());
    }

    @Test
    @DisplayName("Maps upstream 429 and 403 safely without leaking API key or raw Google error body")
    void mapsUpstreamErrorsWithoutLeakingSecrets() {
        wireMock.stubFor(post(urlPathEqualTo("/v1/publishers/google/models/gemini-2.5-flash:generateContent"))
                .willReturn(aResponse()
                        .withStatus(403)
                        .withHeader("Content-Type", "application/json")
                        .withBody("{\"error\":{\"code\":403,\"status\":\"PERMISSION_DENIED\",\"message\":\"RAW_KEY_LEAK AQ.SecretKey123 API disabled\"}}")));

        GeminiAssistService vertexService = buildService("vertex-express", "AQ.SecretKey123");
        AiServiceException ex403 = assertThrows(AiServiceException.class, () ->
                vertexService.assist(DescribeAssistRequest.builder().message("Help").build()));

        assertEquals(HttpStatus.BAD_GATEWAY, ex403.getStatus());
        assertFalse(ex403.getMessage().contains("AQ.SecretKey123"));
        assertFalse(ex403.getMessage().contains("PERMISSION_DENIED"));
        assertFalse(ex403.getMessage().contains("RAW_KEY_LEAK"));

        wireMock.stubFor(post(urlPathEqualTo("/v1beta/models/gemini-2.5-flash:generateContent"))
                .willReturn(aResponse()
                        .withStatus(429)
                        .withHeader("Content-Type", "application/json")
                        .withBody("{\"error\":{\"code\":429,\"status\":\"RESOURCE_EXHAUSTED\",\"message\":\"Quota exceeded\"}}")));

        GeminiAssistService studioService = buildService("aistudio", "test-secret-gemini-key");
        AiServiceException ex429 = assertThrows(AiServiceException.class, () ->
                studioService.assist(DescribeAssistRequest.builder().message("Help").build()));
        assertEquals(HttpStatus.TOO_MANY_REQUESTS, ex429.getStatus());
        assertFalse(ex429.getMessage().contains("RESOURCE_EXHAUSTED"));
    }

    @Test
    @DisplayName("SSE stream emits sanitized error event and closes stream when upstream returns 403")
    void streamEmitsErrorEventAndCompletesOnUpstream403() throws Exception {
        wireMock.stubFor(post(urlPathEqualTo("/v1/publishers/google/models/gemini-2.5-flash:streamGenerateContent"))
                .withQueryParam("alt", equalTo("sse"))
                .willReturn(aResponse()
                        .withStatus(403)
                        .withHeader("Content-Type", "application/json")
                        .withBody("[{\"error\":{\"code\":403,\"status\":\"PERMISSION_DENIED\",\"message\":\"RAW_KEY_LEAK AQ.SecretStreamKey API disabled\"}}]")));

        GeminiAssistService service = buildService("vertex-express", "AQ.SecretStreamKey");
        DescribeAssistRequest req = DescribeAssistRequest.builder()
                .message("Help me describe this")
                .language("en")
                .build();

        // Dispatch through standalone MockMvc so SseEmitter actually serializes SSE frames and closes
        @org.springframework.web.bind.annotation.RestController
        class StubController {
            @org.springframework.web.bind.annotation.PostMapping(
                    value = "/api/ai/describe-assist/stream",
                    produces = MediaType.TEXT_EVENT_STREAM_VALUE)
            SseEmitter stream(@org.springframework.web.bind.annotation.RequestBody DescribeAssistRequest body) {
                return service.assistStream(body);
            }
        }

        MockMvc mvc = MockMvcBuilders.standaloneSetup(new StubController()).build();
        MvcResult asyncResult = mvc.perform(MockMvcRequestBuilders.post("/api/ai/describe-assist/stream")
                        .contentType(MediaType.APPLICATION_JSON)
                        .accept(MediaType.TEXT_EVENT_STREAM)
                        .content(objectMapper.writeValueAsString(req)))
                .andExpect(request().asyncStarted())
                .andReturn();

        asyncResult.getAsyncResult(5000);
        MockHttpServletResponse response = mvc.perform(asyncDispatch(asyncResult))
                .andExpect(status().isOk())
                .andReturn()
                .getResponse();

        String ssePayload = response.getContentAsString();
        assertTrue(ssePayload.contains("event:error") || ssePayload.contains("event: error"),
                "Expected SSE error event in payload: " + ssePayload);
        assertTrue(ssePayload.contains("AI assistant is temporarily unavailable"));
        assertFalse(ssePayload.contains("AQ.SecretStreamKey"));
        assertFalse(ssePayload.contains("PERMISSION_DENIED"));
    }

    @Test
    @DisplayName("Per-user rate limit rejects 11th AI assist call within one minute")
    void perUserRateLimitRejectsExcessiveRequests() {
        RateLimitService limiter = new RateLimitService();
        for (int i = 0; i < 10; i++) {
            limiter.checkWindowLimit("ai:user:test-user", 10, Duration.ofMinutes(1), "Too fast");
        }
        assertThrows(RateLimitExceededException.class, () ->
                limiter.checkWindowLimit("ai:user:test-user", 10, Duration.ofMinutes(1), "Too fast"));
    }
}
