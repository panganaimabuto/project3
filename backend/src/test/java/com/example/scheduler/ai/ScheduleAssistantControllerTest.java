package com.example.scheduler.ai;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.example.scheduler.ai.AiUnavailableException.Reason;
import com.example.scheduler.common.ApiExceptions.BadRequestException;
import com.example.scheduler.common.GlobalExceptionHandler;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import org.springframework.http.MediaType;
import org.springframework.http.converter.json.MappingJackson2HttpMessageConverter;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

/**
 * The HTTP surface: one endpoint, and one error body.
 *
 * <p>The interesting assertion is the ordering one.
 * {@code GlobalExceptionHandler} declares a catch-all
 * {@code @ExceptionHandler(Exception.class)}, and Spring resolves by walking
 * advice beans in order and taking the first that offers any match -- not the
 * closest match overall. Both advices are registered here, in the same
 * arbitrary order Spring would discover them, so a missing {@code @Order} on
 * {@link AiExceptionHandler} shows up as a {@code 500} rather than as nothing at
 * all.
 *
 * <p>A standalone setup applies no security, so {@code @PreAuthorize} is not
 * exercised here; the {@code VIEWER} gets a {@code 403} case belongs in the
 * full-stack slice alongside the other role tests.
 */
class ScheduleAssistantControllerTest {

    private static final String PATH = "/api/v1/ai/schedule-proposals";

    private final ScheduleAssistantService service = mock(ScheduleAssistantService.class);

    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        mockMvc = MockMvcBuilders
                .standaloneSetup(new ScheduleAssistantController(service))
                // Registered in the order that would break if @Order were missing.
                .setControllerAdvice(new GlobalExceptionHandler(), new AiExceptionHandler())
                // standaloneSetup builds its own message converter around a bare
                // ObjectMapper, which serialises Instant as an epoch decimal. The
                // running application does not -- Boot registers JavaTimeModule and
                // disables timestamp dates -- so without this the slice asserts
                // against a wire format the real API never emits.
                // Two converters on purpose. standaloneSetup builds its own
                // converter around a bare ObjectMapper, which serialises Instant
                // as an epoch decimal -- a wire format the running application
                // never emits, since Boot registers JavaTimeModule and disables
                // timestamp dates. The first converter fixes that for
                // application/json; the second is left at its defaults so
                // problem+json error bodies still flatten their custom
                // properties the way Boot's auto-configuration does.
                .setMessageConverters(isoDatesJsonConverter(),
                        new MappingJackson2HttpMessageConverter())
                .build();
    }

    /** application/json only, with Instants rendered as ISO-8601 UTC. */
    private static MappingJackson2HttpMessageConverter isoDatesJsonConverter() {
        MappingJackson2HttpMessageConverter converter =
                new MappingJackson2HttpMessageConverter(JsonMapper.builder()
                        .addModule(new JavaTimeModule())
                        .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS)
                        .build());
        converter.setSupportedMediaTypes(java.util.List.of(MediaType.APPLICATION_JSON));
        return converter;
    }

    private static String body(String request) {
        return "{\"request\":\"" + request + "\"}";
    }

    @Nested
    @DisplayName("A proposal")
    class Proposals {

        @Test
        void isReturnedWithTheServerComputedFireTimes() throws Exception {
            when(service.propose(eq("every weekday at 6:30 PM"), any())).thenReturn(
                    new ScheduleProposal("0 30 18 * * MON-FRI", "Africa/Harare",
                            "At 18:30 on Monday to Friday.", 0.94,
                            List.of(Instant.parse("2026-01-15T16:30:00Z")),
                            true, "anthropic", false, null));

            mockMvc.perform(post(PATH)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(body("every weekday at 6:30 PM")))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.cronExpression").value("0 30 18 * * MON-FRI"))
                    .andExpect(jsonPath("$.timezone").value("Africa/Harare"))
                    .andExpect(jsonPath("$.interpretation").value("At 18:30 on Monday to Friday."))
                    .andExpect(jsonPath("$.nextRuns[0]").value("2026-01-15T16:30:00Z"))
                    .andExpect(jsonPath("$.aiGenerated").value(true))
                    .andExpect(jsonPath("$.providerUsed").value("anthropic"))
                    // Nothing resembling a saved resource comes back.
                    .andExpect(jsonPath("$.id").doesNotExist())
                    .andExpect(jsonPath("$.version").doesNotExist());
        }
    }

    @Nested
    @DisplayName("Failures")
    class Failures {

        @Test
        void anAssistantFailureIsA503InTheHouseProblemShape() throws Exception {
            when(service.propose(any(), any())).thenThrow(new AiUnavailableException(
                    Reason.REJECTED_BY_VALIDATOR, "The suggested schedule was not valid."));

            mockMvc.perform(post(PATH)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(body("every weekday at 6:30 PM")))
                    // Not 500: the ordering against GlobalExceptionHandler holds.
                    .andExpect(status().isServiceUnavailable())
                    .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                    .andExpect(jsonPath("$.type").value("https://example.com/errors/ai-unavailable"))
                    .andExpect(jsonPath("$.title").value("Schedule assistant unavailable"))
                    .andExpect(jsonPath("$.status").value(503))
                    // The operator is told what to do next, every time.
                    .andExpect(jsonPath("$.detail").value(
                            org.hamcrest.Matchers.containsString("Enter the cron expression manually")))
                    .andExpect(jsonPath("$.instance").value(PATH))
                    .andExpect(jsonPath("$.reason").value("REJECTED_BY_VALIDATOR"));
        }

        @Test
        void aBadRequestStillReachesTheGlobalHandler() throws Exception {
            // This advice must intercept exactly one exception type and no more.
            when(service.propose(any(), any()))
                    .thenThrow(new BadRequestException("timezone is not a valid IANA zone id: Mars"));

            mockMvc.perform(post(PATH)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(body("every weekday at 6:30 PM")))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.type").value("https://example.com/errors/bad-request"));
        }

        @Test
        void aBlankRequestIsRefusedBeforeTheServiceIsCalled() throws Exception {
            mockMvc.perform(post(PATH)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(body("   ")))
                    .andExpect(status().isBadRequest());

            verifyNoInteractions(service);
        }

        @Test
        void anOverlongRequestIsRefusedBeforeItCostsATokenOrCarriesAPayload() throws Exception {
            mockMvc.perform(post(PATH)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(body("x".repeat(501))))
                    .andExpect(status().isBadRequest());

            verifyNoInteractions(service);
        }
    }
}
