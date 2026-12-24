package cloud.cholewa.gateway.routes;

import cloud.cholewa.gateway.config.InternalServicesConfig;
import cloud.cholewa.gateway.config.ServiceUri;
import org.springframework.cloud.gateway.route.RouteLocator;
import org.springframework.cloud.gateway.route.builder.RouteLocatorBuilder;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;

import static org.springframework.cloud.gateway.support.RouteMetadataUtils.RESPONSE_TIMEOUT_ATTR;

@Configuration
public class RoutesConfig {

    //predicates are written without /home: PathRoutePredicateFactory prepends spring.webflux.base-path
    //to every pattern and matches it against the full request path, so nothing is stripped anywhere -
    //which is also why the target receives the path unchanged (RouteToRequestUrlFilter merges only
    //scheme, host and port). Every service is mounted under the same path externally as internally,
    //so no rewrite is needed; a target with a different path needs rewritePath, not a longer uri()
    @Bean
    RouteLocator homeRoutes(final RouteLocatorBuilder builder, final InternalServicesConfig services) {
        return builder.routes()
            //an OpenAI answer takes far longer than anything else behind this gateway, so this route
            //overrides the global response-timeout instead of dragging it up for everyone
            .route("ai", r -> r.path("/ai", "/ai/**")
                .metadata(RESPONSE_TIMEOUT_ATTR, 120000L)
                .uri(uri(services.ai())))
            //the air conditioners of the house (HAS-379, epic HAS-376): their state and their commands - by path,
            //every method, as energy; until aircon-service is deployed the route answers 502 with a body
            .route("aircon", r -> r.path("/aircon", "/aircon/**").uri(uri(services.aircon())))
            .route("amx", r -> r.path("/amx", "/amx/**").uri(uri(services.amx())))
            //the appliances, their cycles and samples, and the acknowledgement of a finished cycle (HAS-279) - by
            //path, every method; appliance-service has nothing to keep inside
            .route("appliance", r -> r.path("/appliance", "/appliance/**").uri(uri(services.appliance())))
            //reads, commands, schedules and the action URLs of the Gen1 rollers - a GET with a side effect
            //by design (a Gen1 device can only GET), an idempotent report of a state, so a repeated one is harmless
            .route("blinds", r -> r.path("/blinds", "/blinds/**").uri(uri(services.blinds())))
            .route("boiler", r -> r.path("/boiler", "/boiler/**").uri(uri(services.boiler())))
            //everything database-service holds: the Eaton device configuration, the household
            //registry, the device registry and the calendar of the house. By path alone, whatever
            //the method, and with open tails - unlike presence this service has nothing to keep
            //inside, so what it adds below one of these paths is published with it. Only /device
            //is listed by its two branches and not as /device/**
            .route("database", r -> r
                .path(
                    "/device/configuration/**",
                    "/device/registry",
                    "/device/registry/**",
                    "/household",
                    "/household/**",
                    "/calendar/**")
                .uri(uri(services.database())))
            //the energy of the house (HAS-325): the status of its sources, and what the energy tasks add - the
            //readings, the balance, the commands of the battery; by path, every method, as appliance
            .route("energy", r -> r.path("/energy", "/energy/**").uri(uri(services.energy())))
            //the driveway gate and the intercom (HAS-447, epic HAS-442): the state of the gate and its opening - by
            //path, every method, as aircon; no GET of gate-service has a side effect, the opening is a POST
            .route("gate", r -> r.path("/gate", "/gate/**").uri(uri(services.gate())))
            .route("heating", r -> r.path("/heating", "/heating/**").uri(uri(services.heating())))
            //reads, commands and the action URLs of the Gen1 lights and of a Shelly Motion - a GET with a side
            //effect by design, as for blinds (a Gen1 device can only GET), an idempotent report of a state
            .route("light", r -> r.path("/light", "/light/**").uri(uri(services.light())))
            //an allowlist (as weather, below), unlike the other routes: exactly the reads of the
            //reporting API, by path and method. /presence/clients lists the MAC address of every
            //device on the home network and has to stay inside the cluster - with a /** tail a path like
            //residents/../clients would match and be forwarded as it is, and whatever that service
            //adds under /residents or /house later would be published without anyone deciding it
            .route("presence", r -> r
                .path(
                    "/presence/residents/presence",
                    "/presence/residents/{name}/report",
                    "/presence/residents/{name}/report/daily",
                    "/presence/house/report")
                .and().method(HttpMethod.GET)
                .uri(uri(services.presence())))
            //the fire detectors (HAS-459, epic HAS-455): their state, the alarms and what the dashboard will send - by
            //path, every method, as gate; no GET of safety-service has a side effect
            .route("safety", r -> r.path("/safety", "/safety/**").uri(uri(services.safety())))
            //the amplifier (HAS-516, epic HAS-508): POST /media/amplifier/unlock, a write to the house - by path, every
            //method, as safety; no GET of media-service has a side effect
            .route("media", r -> r.path("/media", "/media/**").uri(uri(services.media())))
            //the wood-fired sauna (HAS-597, epic HAS-588): the cabin temperature, its history and what the epic adds - by
            //path, every method, as media; with HAS-605 GET /sauna/events/gen1 of the Gen1 door sensor is a GET with a side
            //effect by design, as for blinds and light (a Gen1 device can only GET), an idempotent report of a state
            .route("sauna", r -> r.path("/sauna", "/sauna/**").uri(uri(services.sauna())))
            .route("water", r -> r.path("/water", "/water/**").uri(uri(services.water())))
            //an allowlist of reads, like presence (HAS-239): weather-service serves reads only, and
            //whatever it adds later is published by a decision here, not by a /** tail - which would
            //also forward a dot segment (weather/../presence/clients) as it was sent
            .route("weather", r -> r
                .path("/weather/current", "/weather/status", "/weather/history", "/weather/rain")
                .and().method(HttpMethod.GET)
                .uri(uri(services.weather())))
            .build();
    }

    private static String uri(final ServiceUri service) {
        return service.uri();
    }
}
