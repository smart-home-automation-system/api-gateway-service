package cloud.cholewa.gateway.upstream;

import cloud.cholewa.gateway.upstream.StubUpstream.Exchange;
import cloud.cholewa.gateway.upstream.StubUpstream.Failure;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.Metrics;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.cloud.gateway.filter.GlobalFilter;
import org.springframework.cloud.gateway.support.ServerWebExchangeUtils;
import org.springframework.context.annotation.Bean;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.reactive.server.WebTestClient;

import java.io.IOException;
import java.net.InetAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;
import static org.awaitility.Awaitility.await;

//HAS-212: the gateway once answered a GET with 500 and no body, because the connection it took
//from its pool had been reset on the way to the service. Here the gateway runs on a real port and
//every route points at a stub that breaks a connection the gateway keeps alive
//The metrics of the pool are on only to let a test see when a connection is back in it (HAS-614)
@SpringBootTest(
    webEnvironment = WebEnvironment.RANDOM_PORT,
    properties = {
        "management.server.port=0",
        "spring.cloud.gateway.server.webflux.httpclient.pool.metrics=true"
    }
)
@ActiveProfiles("test")
class UpstreamConnectionFailureTest {

    private static final StubUpstream UPSTREAM = new StubUpstream();
    private static final String PATH = "/home/water/status/temperature";
    private static final String WRITE = "{\"turn\":\"on\",\"note\":\"a body the gateway has to pass on\"}";

    //whether the gateway held the body of a request in memory when it routed it, per request
    private static final List<Boolean> BODY_CACHED = new CopyOnWriteArrayList<>();

    @Value("${local.server.port}")
    private int port;

    private WebTestClient client;

    @DynamicPropertySource
    static void upstream(final DynamicPropertyRegistry registry) {
        for (String service : List.of("ai", "aircon", "amx", "appliance", "blinds", "boiler", "database", "energy", "gate", "heating", "light", "media", "presence", "safety", "sauna", "water", "weather")) {
            registry.add("internal.service." + service + ".host", () -> "localhost");
            registry.add("internal.service." + service + ".port", UPSTREAM::port);
        }
    }

    @TestConfiguration
    static class RoutingProbe {

        //runs right before the request is sent to the target
        @Bean
        @Order(Ordered.LOWEST_PRECEDENCE - 10)
        GlobalFilter bodyCachingProbe() {
            return (exchange, chain) -> {
                BODY_CACHED.add(
                    exchange.getAttributes().containsKey(ServerWebExchangeUtils.CACHED_REQUEST_BODY_ATTR)
                        || exchange.getAttributes()
                        .containsKey(ServerWebExchangeUtils.CACHED_SERVER_HTTP_REQUEST_DECORATOR_ATTR)
                );
                return chain.filter(exchange);
            };
        }
    }

    @AfterAll
    static void stopUpstream() throws IOException {
        UPSTREAM.close();
    }

    //every test starts with one answered call, so the gateway holds a connection to the stub in its
    //pool and the request that follows travels on a connection that has been used before
    @BeforeEach
    void setUp() {
        client = WebTestClient.bindToServer()
            .baseUrl("http://localhost:" + port)
            .responseTimeout(Duration.ofSeconds(20))
            .build();

        UPSTREAM.reset();
        client.get().uri(PATH).exchange().expectStatus().isOk();
        //HAS-614: the caller has the whole answer before the gateway gives its connection back to the
        //pool - the release runs on the event loop of the connection after the body was passed on. A
        //request sent in between found no idle connection and went out on a fresh one, which broke
        //the premise of the tests. So wait until the pool reports the connection idle and none in use
        await("the warm connection back in the pool (gauges reactor.netty.connection.provider.*.connections"
            + " of remote address :" + UPSTREAM.port() + ")")
            .atMost(Duration.ofSeconds(10))
            .until(() -> pooledConnections("idle") >= 1 && pooledConnections("active") == 0);
        UPSTREAM.reset();
        BODY_CACHED.clear();
    }

    //a path of every route in RoutesConfig: the repetition belongs to the gateway, not to a route,
    //so a route added later has it without anyone deciding it - add its path here all the same
    @ParameterizedTest
    @ValueSource(strings = {
        "/home/ai",
        "/home/aircon",
        "/home/amx",
        "/home/appliance/133",
        "/home/energy/status",
        "/home/gate",
        "/home/safety",
        "/home/media",
        "/home/sauna",
        "/home/blinds/rooms/office",
        "/home/boiler/status",
        "/home/household/profiles",
        "/home/heating/rooms",
        "/home/light/rooms/office",
        "/home/presence/house/report",
        "/home/weather/current",
        PATH
    })
    void should_repeat_a_read_whose_pooled_connection_was_reset(final String path) {
        UPSTREAM.failNext(1, Failure.RESET_BEFORE_RESPONSE);

        client.get().uri(path)
            .exchange()
            .expectStatus().isOk()
            .expectHeader().valueEquals(HttpHeaders.ETAG, StubUpstream.ETAG)
            .expectBody(String.class).isEqualTo(StubUpstream.BODY);

        List<Exchange> exchanges = UPSTREAM.exchanges();

        assertThat(exchanges).extracting(Exchange::method).containsExactly("GET", "GET");
        assertThat(exchanges).extracting(Exchange::path).containsOnly(path);
        //the reset request was not the first one on its connection: it came out of the pool
        assertThat(exchanges.getFirst().requestOnConnection()).isGreaterThan(1);
        //and the repeated one went out on another connection
        assertThat(exchanges.getLast().connection()).isNotEqualTo(exchanges.getFirst().connection());
    }

    //one repetition, not a loop: a service that resets every connection is told to the caller
    @Test
    void should_answer_bad_gateway_when_the_repeated_read_fails_as_well() {
        UPSTREAM.failNext(5, Failure.RESET_BEFORE_RESPONSE);

        expectUpstreamUnavailable(client.get().uri(PATH).exchange());

        List<Exchange> exchanges = UPSTREAM.exchanges();

        assertThat(exchanges).extracting(Exchange::method).containsExactly("GET", "GET");
        //the first reset came out of the pool, the repeated one went out on another connection
        assertThat(exchanges.getFirst().requestOnConnection()).isGreaterThan(1);
        assertThat(exchanges.getLast().connection()).isNotEqualTo(exchanges.getFirst().connection());
    }

    //a write may have been carried out by the service before the connection broke - the switch of
    //the heating is a POST - so it is sent once and the failure is the caller's to judge
    @Test
    void should_not_repeat_a_write_whose_pooled_connection_was_reset() {
        UPSTREAM.failNext(1, Failure.RESET_BEFORE_RESPONSE);

        expectUpstreamUnavailable(
            client.post().uri(PATH).contentType(MediaType.APPLICATION_JSON).bodyValue(WRITE).exchange()
        );

        assertThat(UPSTREAM.exchanges()).extracting(Exchange::method).containsExactly("POST");
        assertThat(UPSTREAM.exchanges().getFirst().requestOnConnection()).isGreaterThan(1);
    }

    @ParameterizedTest
    @ValueSource(strings = {"PUT", "PATCH", "DELETE"})
    void should_not_repeat_any_other_write_either(final String method) {
        UPSTREAM.failNext(1, Failure.RESET_BEFORE_RESPONSE);

        expectUpstreamUnavailable(
            client.method(HttpMethod.valueOf(method)).uri(PATH)
                .contentType(MediaType.APPLICATION_JSON).bodyValue(WRITE).exchange()
        );

        assertThat(UPSTREAM.exchanges()).extracting(Exchange::method).containsExactly(method);
        assertThat(UPSTREAM.exchanges().getFirst().requestOnConnection()).isGreaterThan(1);
    }

    //a GET may carry a body, and the gateway passes it on as it comes - once: the body of the caller
    //cannot be read a second time. Repeated, the request went out with its Content-Length and
    //without its body, on a connection that returned to the pool, and the target took the request of
    //the next caller for the missing bytes. So such a GET is not repeated, and the call after it is
    //answered as it should be. Written to a socket, because not every client sends a body with a GET
    @Test
    void should_not_repeat_a_read_that_carries_a_body() throws IOException {
        UPSTREAM.failNext(1, Failure.RESET_BEFORE_RESPONSE);

        String answer = rawCall(
            "GET " + PATH + " HTTP/1.1\r\n"
                + "Host: localhost\r\n"
                + "Content-Type: text/plain\r\n"
                + "Content-Length: 5\r\n"
                + "Connection: close\r\n"
                + "\r\n"
                + "hello"
        );

        assertThat(answer).startsWith("HTTP/1.1 502").contains("Upstream service unavailable");

        client.get().uri("/home/water/status/active")
            .exchange()
            .expectStatus().isOk()
            .expectBody(String.class).isEqualTo(StubUpstream.BODY);

        assertThat(UPSTREAM.exchanges())
            .extracting(Exchange::method, Exchange::path, Exchange::bodyLength)
            .containsExactly(tuple("GET", PATH, 5), tuple("GET", "/home/water/status/active", 0));
    }

    //the Retry filter of Spring Cloud Gateway made the gateway keep the body of every request in
    //memory, to be able to send it again. Nothing is sent again that has a body, so nothing is kept
    @Test
    void should_pass_the_body_of_a_write_on_without_keeping_it() {
        client.post().uri(PATH).contentType(MediaType.APPLICATION_JSON).bodyValue(WRITE)
            .exchange()
            .expectStatus().isOk();
        client.get().uri(PATH).exchange().expectStatus().isOk();

        assertThat(UPSTREAM.exchanges())
            .extracting(Exchange::method, Exchange::bodyLength)
            .containsExactly(tuple("POST", WRITE.length()), tuple("GET", 0));
        assertThat(BODY_CACHED).containsExactly(false, false);
    }

    //the service answered its status and headers and was gone before the body: nothing has been
    //sent to the caller yet, so this one is still told as a 502 with a body - and with nothing of
    //the answer that never came. It is not repeated: an answer had begun
    @Test
    void should_answer_bad_gateway_without_the_headers_of_an_answer_that_broke_off() {
        UPSTREAM.failNext(1, Failure.CLOSE_AFTER_HEADERS);

        expectUpstreamUnavailable(client.get().uri(PATH).exchange())
            .expectHeader().doesNotExist(HttpHeaders.ETAG)
            .expectHeader().doesNotExist(HttpHeaders.CACHE_CONTROL)
            .expectHeader().contentTypeCompatibleWith(MediaType.APPLICATION_JSON);

        assertThat(UPSTREAM.exchanges()).extracting(Exchange::method).containsExactly("GET");
    }

    //the connections of the gateway's pool to the stub in one state (idle or active), from the gauges
    //Reactor Netty registers in the global registry once the pool metrics are on. The registry outlives
    //a context: a gauge of a pool gone with its context reads NaN, and would hide the count of this one
    private static double pooledConnections(final String state) {
        return Metrics.globalRegistry.find("reactor.netty.connection.provider." + state + ".connections")
            .gauges().stream()
            .filter(gauge -> String.valueOf(gauge.getId().getTag("remote.address")).endsWith(":" + UPSTREAM.port()))
            .mapToDouble(Gauge::value)
            .filter(value -> !Double.isNaN(value))
            .sum();
    }

    //one request written as it is, and everything the gateway answers until it closes the connection
    private String rawCall(final String request) throws IOException {
        try (Socket socket = new Socket(InetAddress.getLoopbackAddress(), port)) {
            socket.setSoTimeout(20_000);
            socket.getOutputStream().write(request.getBytes(StandardCharsets.US_ASCII));
            socket.getOutputStream().flush();

            return new String(socket.getInputStream().readAllBytes(), StandardCharsets.US_ASCII);
        }
    }

    private static WebTestClient.ResponseSpec expectUpstreamUnavailable(final WebTestClient.ResponseSpec response) {
        response
            .expectStatus().isEqualTo(502)
            .expectBody()
            .jsonPath("$.errors.length()").isEqualTo(1)
            .jsonPath("$.errors[0].message").isEqualTo("Upstream service unavailable")
            .jsonPath("$.errors[0].details").doesNotExist();

        return response;
    }
}
