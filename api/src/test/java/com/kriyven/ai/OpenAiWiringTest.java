package com.kriyven.ai;

import static org.assertj.core.api.Assertions.assertThat;

import com.kriyven.ApiTestSupport;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.TestPropertySource;

@TestPropertySource(properties = {"kriyven.ai.provider=openai", "kriyven.ai.openai.api-key=test-only-key"})
class OpenAiWiringTest extends ApiTestSupport {

    @Autowired
    AiProvider provider;

    @Test
    void openAiProviderIsSelectedByConfiguration() {
        assertThat(provider).isInstanceOf(OpenAiProvider.class);
        assertThat(provider.name()).isEqualTo("openai");
    }
}
