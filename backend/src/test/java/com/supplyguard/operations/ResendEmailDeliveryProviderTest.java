package com.supplyguard.operations;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.web.client.RestClient;

class ResendEmailDeliveryProviderTest {
    private HttpServer server;
    private final AtomicReference<String> auth=new AtomicReference<>();
    private final AtomicReference<String> idempotency=new AtomicReference<>();
    private final AtomicReference<String> body=new AtomicReference<>();
    private int responseStatus=200;

    @BeforeEach
    void startServer() throws Exception {
        server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        server.createContext("/emails",this::respond);
        server.start();
    }

    @AfterEach
    void stopServer() { if(server!=null)server.stop(0); }

    @Test
    void sendsMinimalNotificationWithStableIdempotencyHeader() {
        var provider=provider();
        var message=new EmailMessage("SUPPLYGUARD <qa@example.test>",List.of("person@example.test"),
            "A review is assigned","<p>Sign in</p>","Sign in");
        assertThat(provider.send(message,"supplyguard-email/test-outbox-id")).isEqualTo("provider-message-id");
        assertThat(auth.get()).isEqualTo("Bearer test-provider-key");
        assertThat(idempotency.get()).isEqualTo("supplyguard-email/test-outbox-id");
        assertThat(body.get()).contains("qa@example.test","person@example.test","A review is assigned");
    }

    @Test
    void classifiesProviderFailuresWithoutIncludingResponseBody() {
        responseStatus=503;
        assertThatThrownBy(()->provider().send(message(),"stable-key"))
            .isInstanceOf(EmailProviderException.class).satisfies(error->{
                var providerError=(EmailProviderException)error;
                assertThat(providerError.retryable()).isTrue();
                assertThat(providerError.failureCode()).isEqualTo("HTTP_503");
            });
        responseStatus=422;
        assertThatThrownBy(()->provider().send(message(),"stable-key"))
            .isInstanceOf(EmailProviderException.class).satisfies(error->
                assertThat(((EmailProviderException)error).retryable()).isFalse());
    }

    private ResendEmailDeliveryProvider provider() {
        String url="http://127.0.0.1:"+server.getAddress().getPort();
        return new ResendEmailDeliveryProvider(RestClient.builder().baseUrl(url).build(),"test-provider-key");
    }
    private EmailMessage message(){return new EmailMessage("qa@example.test",List.of("user@example.test"),"Notice","<p>Notice</p>","Notice");}
    private void respond(HttpExchange exchange) throws java.io.IOException {
        auth.set(exchange.getRequestHeaders().getFirst("Authorization"));
        idempotency.set(exchange.getRequestHeaders().getFirst("Idempotency-Key"));
        body.set(new String(exchange.getRequestBody().readAllBytes(),StandardCharsets.UTF_8));
        byte[] response=(responseStatus<300?"{\"id\":\"provider-message-id\"}":"sensitive-provider-body").getBytes(StandardCharsets.UTF_8);
        if(responseStatus<300) exchange.getResponseHeaders().set("Content-Type","application/json");
        exchange.sendResponseHeaders(responseStatus,response.length);
        try(var out=exchange.getResponseBody()){out.write(response);}
    }
}
