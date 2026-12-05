package com.netguardian.common.client;

import com.netguardian.common.security.InternalTokenFilter;
import com.netguardian.common.web.RequestIdFilter;
import java.time.Duration;
import org.slf4j.MDC;
import java.net.http.HttpClient;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

/**
 * Builds RestClients for service-to-service calls: base URL, X-Internal-Token, request-id propagation and
 * bounded timeouts (a slow dependency must never hang a request thread).
 */
public final class InternalClients {

    private InternalClients() {
    }

    public static RestClient create(RestClient.Builder builder, String baseUrl, String internalToken, Duration timeout) {
        // java.net.http client: supports PATCH (HttpURLConnection does not) and HTTP/1.1 keep-alive
        HttpClient http = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1)
                .connectTimeout(Duration.ofMillis(Math.min(timeout.toMillis(), 5_000))).build();
        JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(http);
        factory.setReadTimeout(timeout);
        return builder.clone()
                .baseUrl(baseUrl)
                .requestFactory(factory)
                .defaultHeader(InternalTokenFilter.HEADER, internalToken == null ? "" : internalToken)
                .requestInterceptor((request, body, execution) -> {
                    String id = MDC.get(RequestIdFilter.MDC_KEY);
                    if (id != null) request.getHeaders().set(RequestIdFilter.HEADER, id);
                    return execution.execute(request, body);
                })
                .build();
    }
}
