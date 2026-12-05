package com.salon.backend.Services.Salon.Booking.SlotEngine;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import java.time.Duration;

/**
 * HTTP only: sends a request to the Rust slot engine and reads the answer.
 * It throws on any error; {@link SlotEngineGateway} decides what to do then.
 */
@Component
public class SlotEngineClient {

    private final RestClient restClient;

    public SlotEngineClient(
            @Value("${slot-engine.base-url:http://127.0.0.1:8090}") String baseUrl,
            @Value("${slot-engine.connect-timeout:PT1S}") Duration connectTimeout,
            @Value("${slot-engine.read-timeout:PT2S}") Duration readTimeout) {
        // Short timeouts: the customer waits for this call. If Rust is slow, Java answers.
        SimpleClientHttpRequestFactory requestFactory = new SimpleClientHttpRequestFactory();
        requestFactory.setConnectTimeout(connectTimeout);
        requestFactory.setReadTimeout(readTimeout);
        this.restClient = RestClient.builder()
                .baseUrl(baseUrl)
                .requestFactory(requestFactory)
                .build();
    }

    public SlotEngineResult availability(SlotEngineRequest request) {
        SlotEngineResult result = restClient.post()
                .uri("/v1/availability")
                .contentType(MediaType.APPLICATION_JSON)
                .body(request)
                .retrieve()
                .body(SlotEngineResult.class);
        if (result == null || result.slots() == null) {
            throw new IllegalStateException("Slot engine returned an empty answer");
        }
        return result;
    }
}
