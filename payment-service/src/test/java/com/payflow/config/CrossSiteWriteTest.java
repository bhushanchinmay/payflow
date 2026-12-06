package com.payflow.config;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;

import static org.assertj.core.api.Assertions.assertThat;

class CrossSiteWriteTest {
    private static MockHttpServletRequest request(String method, String origin, String fetchSite) {
        MockHttpServletRequest request = new MockHttpServletRequest(method, "/api/v1/payments");
        request.setServerName("localhost");
        request.setServerPort(8080);
        request.addHeader("Host", "localhost:8080");
        if (origin != null) request.addHeader("Origin", origin);
        if (fetchSite != null) request.addHeader("Sec-Fetch-Site", fetchSite);
        return request;
    }

    @Test
    void allowsReadsCommandLineClientsAndSameOriginWrites() {
        assertThat(SecurityConfig.isCrossSiteWrite(request("GET", "https://evil.example", "cross-site"))).isFalse();
        assertThat(SecurityConfig.isCrossSiteWrite(request("POST", null, null))).isFalse();
        assertThat(SecurityConfig.isCrossSiteWrite(request("POST", "http://localhost:8080", "same-origin"))).isFalse();
    }

    @Test
    void rejectsWritesFromAnotherSite() {
        assertThat(SecurityConfig.isCrossSiteWrite(request("POST", "https://evil.example", null))).isTrue();
        assertThat(SecurityConfig.isCrossSiteWrite(request("POST", null, "cross-site"))).isTrue();
    }
}
