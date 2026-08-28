package com.example.scheduler.ai;

import com.fasterxml.jackson.databind.ObjectMapper;
import dev.langchain4j.model.anthropic.AnthropicChatModel;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.openai.OpenAiChatModel;
import java.time.Clock;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;

/**
 * Which model, if any. Thirty lines, and the only place a vendor is named.
 *
 * <p>{@code app.ai.provider} selects exactly one {@link ChatModel} bean, or none:
 *
 * <table border="1">
 *   <caption>Provider mapping</caption>
 *   <tr><th>Value</th><th>Bean</th></tr>
 *   <tr><td>{@code mock} (default)</td><td>no {@code ChatModel} at all</td></tr>
 *   <tr><td>{@code anthropic}</td><td>{@code AnthropicChatModel}</td></tr>
 *   <tr><td>{@code openai}</td><td>{@code OpenAiChatModel}</td></tr>
 *   <tr><td>{@code groq}</td><td>{@code OpenAiChatModel} with Groq's base URL</td></tr>
 * </table>
 *
 * <p>Groq reuses the OpenAI client because Groq speaks the OpenAI wire protocol;
 * only {@code baseUrl} differs. That is one class fewer to keep in step, and it
 * is how LangChain4j itself documents OpenAI-compatible endpoints.
 *
 * <p>Two notes on why this is hand-wired. First, {@code langchain4j-spring-boot-starter}
 * is still {@code 1.19.0-betaNN} while the core artifacts are GA, and a beta
 * autoconfiguration is a poor trade for saving these thirty lines. Second, the
 * {@link ScheduleAssistant} bean below resolves the {@code ChatModel} through an
 * {@link ObjectProvider} rather than {@code @ConditionalOnBean}: bean-presence
 * conditions in a user {@code @Configuration} depend on definition-registration
 * order, and a silently-wrong assistant is exactly the failure this feature must
 * not have.
 */
@Configuration
public class AiProviderConfig {

    private static final Logger log = LoggerFactory.getLogger(AiProviderConfig.class);

    /** Enough for a JSON object of this shape, and a hard ceiling on cost per call. */
    private static final int MAX_OUTPUT_TOKENS = 400;

    /** Schedules are a parsing task, not a creative one. */
    private static final double TEMPERATURE = 0.0;

    /**
     * Retries live in {@link AiCallGuard}, which also owns the breaker, so the
     * client must not add a second, invisible retry policy underneath it.
     */
    private static final int CLIENT_RETRIES = 0;

    @Bean
    @Primary
    @ConditionalOnProperty(prefix = "app.ai", name = "provider", havingValue = "anthropic")
    public ChatModel anthropicChatModel(AiProperties properties) {
        log.info("AI provider: anthropic, model {}", properties.anthropic().model());
        return AnthropicChatModel.builder()
                .apiKey(properties.anthropic().apiKey())
                .modelName(properties.anthropic().model())
                // No temperature here, unlike the two OpenAI-compatible builders
                // below. Anthropic's current models reject sampling parameters --
                // `temperature` and `top_p` both return
                // 400 invalid_request_error "deprecated for this model" -- and
                // LangChain4j surfaces that as a NonRetriableException, so every
                // proposal would fail with PROVIDER_REJECTED. Determinism is
                // instead enforced downstream, where it actually matters: the
                // validator recomputes the fire times and refuses anything that
                // does not parse.
                .maxTokens(MAX_OUTPUT_TOKENS)
                .timeout(properties.timeout())
                .maxRetries(CLIENT_RETRIES)
                .build();
    }

    @Bean("opsChatModel")
    @ConditionalOnProperty(prefix = "app.ai", name = "provider", havingValue = "anthropic")
    public ChatModel ops_anthropicChatModel(AiProperties properties) {
        log.info("Ops chat provider: anthropic, model {}", properties.anthropic().model());
        return AnthropicChatModel.builder()
                .apiKey(properties.anthropic().apiKey())
                .modelName(properties.anthropic().model())
                // No temperature here, unlike the two OpenAI-compatible builders
                // below. Anthropic's current models reject sampling parameters --
                // `temperature` and `top_p` both return
                // 400 invalid_request_error "deprecated for this model" -- and
                // LangChain4j surfaces that as a NonRetriableException, so every
                // proposal would fail with PROVIDER_REJECTED. Determinism is
                // instead enforced downstream, where it actually matters: the
                // validator recomputes the fire times and refuses anything that
                // does not parse.
                .maxTokens(MAX_OUTPUT_TOKENS)
                .timeout(properties.chatTimeout())
                .maxRetries(CLIENT_RETRIES)
                .build();
    }

    @Bean
    @Primary
    @ConditionalOnProperty(prefix = "app.ai", name = "provider", havingValue = "openai")
    public ChatModel openAiChatModel(AiProperties properties) {
        log.info("AI provider: openai, model {}", properties.openai().model());
        return OpenAiChatModel.builder()
                .apiKey(properties.openai().apiKey())
                .modelName(properties.openai().model())
                .temperature(TEMPERATURE)
                .maxTokens(MAX_OUTPUT_TOKENS)
                // Anthropic has no equivalent switch, so the adapter parses
                // defensively either way; this just makes the OpenAI path stricter.
                .responseFormat("json_object")
                .timeout(properties.timeout())
                .maxRetries(CLIENT_RETRIES)
                .build();
    }

    @Bean("opsChatModel")
    @ConditionalOnProperty(prefix = "app.ai", name = "provider", havingValue = "openai")
    public ChatModel ops_openAiChatModel(AiProperties properties) {
        log.info("Ops chat provider: openai, model {}", properties.openai().model());
        return OpenAiChatModel.builder()
                .apiKey(properties.openai().apiKey())
                .modelName(properties.openai().model())
                .temperature(TEMPERATURE)
                .maxTokens(MAX_OUTPUT_TOKENS)
                // Anthropic has no equivalent switch, so the adapter parses
                // defensively either way; this just makes the OpenAI path stricter.
                .responseFormat("json_object")
                .timeout(properties.chatTimeout())
                .maxRetries(CLIENT_RETRIES)
                .build();
    }

    @Bean
    @Primary
    @ConditionalOnProperty(prefix = "app.ai", name = "provider", havingValue = "groq")
    public ChatModel groqChatModel(AiProperties properties) {
        log.info("AI provider: groq, model {} at {}",
                properties.groq().model(), properties.groq().baseUrl());
        return OpenAiChatModel.builder()
                .baseUrl(properties.groq().baseUrl())
                .apiKey(properties.groq().apiKey())
                .modelName(properties.groq().model())
                .temperature(TEMPERATURE)
                .maxTokens(MAX_OUTPUT_TOKENS)
                .responseFormat("json_object")
                .timeout(properties.timeout())
                .maxRetries(CLIENT_RETRIES)
                .build();
    }

    @Bean("opsChatModel")
    @ConditionalOnProperty(prefix = "app.ai", name = "provider", havingValue = "groq")
    public ChatModel ops_groqChatModel(AiProperties properties) {
        log.info("Ops chat provider: groq, model {} at {}",
                properties.groq().model(), properties.groq().baseUrl());
        return OpenAiChatModel.builder()
                .baseUrl(properties.groq().baseUrl())
                .apiKey(properties.groq().apiKey())
                .modelName(properties.groq().model())
                .temperature(TEMPERATURE)
                .maxTokens(MAX_OUTPUT_TOKENS)
                .responseFormat("json_object")
                .timeout(properties.chatTimeout())
                .maxRetries(CLIENT_RETRIES)
                .build();
    }

    @Bean
    @Primary
    public AiCallGuard aiCallGuard(Clock clock, AiProperties properties) {
        return new AiCallGuard(clock, properties.timeout());
    }

    /**
     * A separate guard for the operations chat.
     *
     * <p>Two reasons it is not the same instance. The deadline differs: the chat
     * makes several round trips per turn and 5 seconds is a single-shot budget.
     * And the circuit breakers should be independent -- a chat turn that times
     * out must not open the breaker for the schedule assistant, which is a
     * cheaper call on a different path that may well still be healthy.
     */
    @Bean("opsCallGuard")
    public AiCallGuard opsCallGuard(Clock clock, AiProperties properties) {
        return new AiCallGuard(clock, properties.chatTimeout());
    }

    /**
     * The one assistant the rest of the application sees.
     *
     * <p>No {@code ChatModel} bean means no provider was configured, which means
     * {@code mock}. That is the default, and it is the reason a reviewer with no
     * API keys still gets the whole feature.
     */
    @Bean
    public ScheduleAssistant scheduleAssistant(ObjectProvider<ChatModel> chatModels,
                                               AiProperties properties,
                                               ObjectMapper objectMapper,
                                               AiCallGuard guard) {
        ChatModel chatModel = chatModels.getIfAvailable();
        if (chatModel == null) {
            log.info("AI provider: mock (offline, deterministic, no credentials required)");
            return new MockScheduleAssistant();
        }
        return new LangChain4jScheduleAssistant(
                chatModel, properties.provider(), objectMapper, guard);
    }
}
