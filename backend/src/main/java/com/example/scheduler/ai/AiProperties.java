package com.example.scheduler.ai;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Everything the assistant is allowed to know about the outside world.
 *
 * <p>{@code provider} defaults to {@code mock} so a reviewer with no keys and no
 * network gets a working assistant. The three credential blocks are bound
 * unconditionally but only one is ever read -- see {@link AiProviderConfig}.
 *
 * @param provider       {@code mock}, {@code anthropic}, {@code openai} or {@code groq}
 * @param timeoutSeconds wall-clock budget for one provider call, retry excluded
 * @param chatTimeoutSeconds budget for one call in the operations chat. Larger
 *     than {@code timeoutSeconds} on purpose: the schedule assistant is a single
 *     round trip whose right failure is to give up quickly and let the operator
 *     type a cron, whereas the chat makes several round trips and reasons over
 *     tool results between them. One number cannot serve both.
 * @param graphEnabled   reserved for the propose/validate/repair graph; off by default
 */
@ConfigurationProperties(prefix = "app.ai")
public record AiProperties(
        String provider,
        Integer timeoutSeconds,

        Integer chatTimeoutSeconds,
        boolean graphEnabled,
        Provider anthropic,
        Provider openai,
        Groq groq) {

    /** The mock adapter, and the value assumed when the property is absent. */
    public static final String MOCK = "mock";

    /** An API-key-and-model pair. */
    public record Provider(String apiKey, String model) {
    }

    /** Groq additionally needs its OpenAI-compatible endpoint. */
    public record Groq(String apiKey, String model, String baseUrl) {
    }

    public AiProperties {
        if (provider == null || provider.isBlank()) {
            provider = MOCK;
        }
        provider = provider.trim().toLowerCase();
        if (chatTimeoutSeconds == null || chatTimeoutSeconds < 1) {
            chatTimeoutSeconds = 60;
        }
        if (timeoutSeconds == null || timeoutSeconds < 1) {
            timeoutSeconds = 5;
        }
    }

    /** The per-call budget, as a Duration. */
    public Duration chatTimeout() {
        return Duration.ofSeconds(chatTimeoutSeconds);
    }

    public Duration timeout() {
        return Duration.ofSeconds(timeoutSeconds);
    }
}
