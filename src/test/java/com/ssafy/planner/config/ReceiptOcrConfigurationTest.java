package com.ssafy.planner.config;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.ssafy.planner.external.AzureReceiptOcrClient;
import com.ssafy.planner.external.ClovaReceiptOcrClient;
import com.ssafy.planner.external.LocalReceiptOcrClient;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

class ReceiptOcrConfigurationTest {
    private final ObjectMapper objectMapper = JsonMapper.builder().build();

    @Test
    void defaultsToLocalProvider() {
        ReceiptOcrProperties properties = new ReceiptOcrProperties();
        assertEquals("local", properties.getProvider());
        assertInstanceOf(LocalReceiptOcrClient.class,
                ReceiptOcrConfiguration.createClient(properties.getProvider(), properties, objectMapper));
        assertInstanceOf(LocalReceiptOcrClient.class,
                ReceiptOcrConfiguration.createClient(" ", properties, objectMapper));
    }

    @Test
    void selectsConfiguredExternalProviders() {
        ReceiptOcrProperties properties = new ReceiptOcrProperties();
        properties.getClova().setInvokeUrl("https://example.invalid/custom/v1/1/x/document/receipt");
        properties.getClova().setSecret("s");
        properties.getAzure().setEndpoint("https://example.invalid");
        properties.getAzure().setKey("k");

        assertInstanceOf(ClovaReceiptOcrClient.class, ReceiptOcrConfiguration.createClient("CLOVA", properties, objectMapper));
        assertInstanceOf(AzureReceiptOcrClient.class, ReceiptOcrConfiguration.createClient("azure", properties, objectMapper));
    }

    @Test
    void failsFastWhenSelectedProviderHasNoKeysOrIsUnknown() {
        ReceiptOcrProperties properties = new ReceiptOcrProperties();
        assertThrows(IllegalStateException.class, () -> ReceiptOcrConfiguration.createClient("clova", properties, objectMapper));
        assertThrows(IllegalStateException.class, () -> ReceiptOcrConfiguration.createClient("azure", properties, objectMapper));
        assertThrows(IllegalStateException.class, () -> ReceiptOcrConfiguration.createClient("gemini", properties, objectMapper));
    }
}
