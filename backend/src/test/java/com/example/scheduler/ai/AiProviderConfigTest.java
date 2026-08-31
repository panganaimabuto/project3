package com.example.scheduler.ai;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import dev.langchain4j.model.anthropic.AnthropicChatModel;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.openai.OpenAiChatModel;
import java.time.Clock;
import java.time.Duration;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;

/**
 * Which bean the {@code AI_PROVIDER} switch actually produces.
 *
 * <p>Worth its own test because the failure mode is silent. A
 * {@link ConditionalOnProperty} that never matches does not blow up; it leaves
 * the mock in place, and a deployment that believes it is calling a paid model
 * quietly answers from a regex instead. Nothing else in the suite would notice.
 *
 * <p>Runs on an {@link ApplicationContextRunner}, so it needs no database and no
 * running application -- and constructing a client is not a network call, so
 * nothing here talks to a provider.
 */
class AiProviderConfigTest {

    private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
            .withUserConfiguration(TestScaffolding.class, AiProviderConfig.class)
            .withPropertyValues(
                    "app.ai.anthropic.api-key=test-anthropic-key",
                    "app.ai.anthropic.model=claude-opus-5",
                    "app.ai.openai.api-key=test-openai-key",
                    "app.ai.openai.model=gpt-4o-mini",
                    "app.ai.groq.api-key=test-groq-key",
                    "app.ai.groq.model=llama-3.3-70b-versatile",
                    "app.ai.groq.base-url=https://api.groq.com/openai/v1");

    @Test
    @DisplayName("No provider configured means the offline assistant, not a broken one")
    void theDefaultIsTheMockAndNoChatModelIsCreatedAtAll() {
        contextRunner.run(context -> {
            assertThat(context).hasSingleBean(ScheduleAssistant.class);
            assertThat(context.getBean(ScheduleAssistant.class))
                    .isInstanceOf(MockScheduleAssistant.class);
            // No client, so no key is required and no call can be made by accident.
            assertThat(context).doesNotHaveBean(ChatModel.class);
        });
    }

    @Test
    void anExplicitMockIsTheSameAsNoneAtAll() {
        contextRunner.withPropertyValues("app.ai.provider=mock").run(context -> {
            assertThat(context.getBean(ScheduleAssistant.class))
                    .isInstanceOf(MockScheduleAssistant.class);
            assertThat(context).doesNotHaveBean(ChatModel.class);
        });
    }

    @Test
    void anthropicSelectsTheAnthropicClient() {
        contextRunner.withPropertyValues("app.ai.provider=anthropic").run(context -> {
            // Two ChatModels by design: the @Primary one the schedule assistant
            // injects, and "opsChatModel" with the chat's longer timeout.
            assertThat(context.getBeansOfType(ChatModel.class)).hasSize(2);
            assertThat(context.getBean(ChatModel.class)).isInstanceOf(AnthropicChatModel.class);
            assertThat(context.getBean("opsChatModel", ChatModel.class))
                    .isInstanceOf(AnthropicChatModel.class);
            assertThat(context.getBean(ScheduleAssistant.class))
                    .isInstanceOf(LangChain4jScheduleAssistant.class);
        });
    }

    @Test
    void openaiSelectsTheOpenAiClient() {
        contextRunner.withPropertyValues("app.ai.provider=openai").run(context -> {
            assertThat(context.getBean(ChatModel.class)).isInstanceOf(OpenAiChatModel.class);
            assertThat(context.getBean(ScheduleAssistant.class))
                    .isInstanceOf(LangChain4jScheduleAssistant.class);
        });
    }

    @Test
    @DisplayName("Groq reuses the OpenAI client because Groq speaks the OpenAI wire protocol")
    void groqSelectsTheOpenAiClientPointedAtGroq() {
        contextRunner.withPropertyValues("app.ai.provider=groq").run(context -> {
            assertThat(context.getBeansOfType(ChatModel.class)).hasSize(2);
            assertThat(context.getBean(ChatModel.class)).isInstanceOf(OpenAiChatModel.class);
            assertThat(context.getBean("opsChatModel", ChatModel.class))
                    .isInstanceOf(OpenAiChatModel.class);
            assertThat(context.getBean(ScheduleAssistant.class))
                    .isInstanceOf(LangChain4jScheduleAssistant.class);
        });
    }

    @Test
    void exactlyOneProvidersPairOfChatModelsIsEverCreated() {
        // Three @ConditionalOnProperty beans on the same property value: if two ever
        // matched, injection would fail rather than pick one at random.
        for (String provider : new String[] {"anthropic", "openai", "groq"}) {
            contextRunner.withPropertyValues("app.ai.provider=" + provider)
                    .run(context -> {
                        // Exactly one pair, never a third from another provider.
                        assertThat(context.getBeansOfType(ChatModel.class)).hasSize(2);
                        // And the assistant's injection point stays unambiguous.
                        assertThat(context.getBean(ChatModel.class)).isNotNull();
                    });
        }
    }

    @Test
    void propertiesBindIncludingTheDefaultsThatMakeTheAppRunnableWithNoConfiguration() {
        contextRunner.run(context -> {
            AiProperties properties = context.getBean(AiProperties.class);

            assertThat(properties.provider()).isEqualTo(AiProperties.MOCK);
            assertThat(properties.timeout()).isEqualTo(Duration.ofSeconds(60));
            assertThat(properties.graphEnabled()).isFalse();
            assertThat(properties.anthropic().model()).isEqualTo("claude-opus-5");
            assertThat(properties.groq().baseUrl()).isEqualTo("https://api.groq.com/openai/v1");
        });
    }

    @Test
    void aProviderNameIsMatchedRegardlessOfCasingAndPadding() {
        contextRunner.withPropertyValues("app.ai.provider=  Mock  ").run(context ->
                assertThat(context.getBean(AiProperties.class).provider())
                        .isEqualTo(AiProperties.MOCK));
    }

    @Test
    void theTimeoutFallsBackRatherThanLettingZeroThroughToAClient() {
        contextRunner.withPropertyValues("app.ai.timeout-seconds=0").run(context ->
                assertThat(context.getBean(AiProperties.class).timeout())
                        .isEqualTo(Duration.ofSeconds(60)));
    }

    /** The two beans the AI configuration expects the rest of the application to provide. */
    @Configuration(proxyBeanMethods = false)
    @EnableConfigurationProperties(AiProperties.class)
    static class TestScaffolding {

        @org.springframework.context.annotation.Bean
        Clock clock() {
            return Clock.systemUTC();
        }

        @org.springframework.context.annotation.Bean
        ObjectMapper objectMapper() {
            return new ObjectMapper();
        }
    }
}
