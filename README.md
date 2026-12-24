# api-gateway-service

Gateway to other home-automation services.

[![CI](https://github.com/smart-home-automation-system/api-gateway-service/actions/workflows/CI.yml/badge.svg)](https://github.com/smart-home-automation-system/api-gateway-service/actions/workflows/CI.yml)
[![Quality Gate Status](https://sonarcloud.io/api/project_badges/measure?project=smart-home-automation-system_api-gateway-service&metric=alert_status)](https://sonarcloud.io/summary/new_code?id=smart-home-automation-system_api-gateway-service)
[![Vulnerabilities](https://sonarcloud.io/api/project_badges/measure?project=smart-home-automation-system_api-gateway-service&metric=vulnerabilities)](https://sonarcloud.io/summary/new_code?id=smart-home-automation-system_api-gateway-service)

![GitHub Release Date - Published_At](https://img.shields.io/github/release-date/smart-home-automation-system/api-gateway-service?style=plastic)
![GitHub Release](https://img.shields.io/github/v/release/smart-home-automation-system/api-gateway-service?style=plastic)

---

![GitHub top language](https://img.shields.io/github/languages/top/smart-home-automation-system/api-gateway-service?style=plastic)
![Java](https://img.shields.io/badge/java-21-yellow?style=plastic)
![SpringBoot](https://img.shields.io/badge/SpringBoot-4.2.1-blue?style=plastic)
[![Coverage](https://sonarcloud.io/api/project_badges/measure?project=smart-home-automation-system_api-gateway-service&metric=coverage)](https://sonarcloud.io/summary/new_code?id=smart-home-automation-system_api-gateway-service)
[![Lines of Code](https://sonarcloud.io/api/project_badges/measure?project=smart-home-automation-system_api-gateway-service&metric=ncloc)](https://sonarcloud.io/summary/new_code?id=smart-home-automation-system_api-gateway-service)

![GitHub issues](https://img.shields.io/github/issues/smart-home-automation-system/api-gateway-service?style=plastic)
![GitHub contributors](https://img.shields.io/github/contributors/smart-home-automation-system/api-gateway-service?style=plastic)
![GitHub pull requests](https://img.shields.io/github/issues-pr-raw/smart-home-automation-system/api-gateway-service?style=plastic)

![GitHub last commit](https://img.shields.io/github/last-commit/smart-home-automation-system/api-gateway-service?style=plastic)
![GitHub commit activity](https://img.shields.io/github/commit-activity/m/smart-home-automation-system/api-gateway-service?style=plastic)

---

# Description

Spring Cloud Gateway sitting at the edge of the cluster: the k8s ingress hands it the external
traffic under `/home` and it forwards to the internal services over k8s DNS. It is also where a
request's trace starts, so one `traceId` follows it through every service it touches.

Routing is **static** — service discovery was retired together with `service-discovery` (Eureka),
and k8s DNS resolves the targets. Each route's host and port come from the `internal.service.*`
configuration group.

## Spring Cloud — the release train

The gateway starter comes from the release train of Spring Cloud built for this Boot: **2026.0.1** (Boot 4.2.1,
`spring-cloud-starter-gateway-server-webflux` 5.1.1), imported as a BOM since HAS-459. Until then no train targeted
Boot 4.1 and the starter was pinned by hand (5.0.4, outside Spring's compatibility matrix - the accepted risk of
HAS-152). **Re-test the gateway after any bump** of Boot or the train anyway: the context starts, a route proxies, an
unmatched path 404s. Last re-tested on 2026-12-24 with Boot 4.2.1, the train 2026.0.1 and `cholewa-commons` 2.0.0
(HAS-633): the `weather` route takes its four reads to an echo stub with `traceparent`, a path below `/home/weather/rain`
and a write to it are 404, a read on a reset connection is repeated and answers 200, the target stopped a 502 with its
body. On 2026-12-10 with Boot 4.2.0 and the train 2026.0.0 (HAS-597): the `sauna` route takes both reads
with their query, the Gen1 event, a `POST` with a UTF-8 body (25 bytes, unchanged) and one of 300 KB, and a `DELETE` to an echo stub with `traceparent`, `/home/saunax` is 404, the target stopped a
read repeated once and then a 502 with its body. On 2026-11-27 (HAS-516): the `media` route takes the unlock of the amplifier, a `POST` with a UTF-8 body and a `DELETE` to an echo stub
unchanged with `traceparent`, `/home/mediax` is 404, a `POST` whose connection broke is sent once and answered 502. On
2026-11-20 (HAS-459): the `safety` route proxies the reads of a running safety-service (`/home/safety`, `/home/safety/151`,
`/home/safety/alarms` with its query), a `POST` it has no handler for gets its 405, `/home/safetyx` is 404; through the
`gate` route an echo stub received a `POST` with a UTF-8 body and one of 300 KB, and a `DELETE`, unchanged with
`traceparent`; the target stopped answered 502 with a body. The run of 2026-10-11 (HAS-212, with the limits of the
connection pool and the retry of a read) also showed a connection reset by the target answering 200 for a `GET` and
502 for a `POST`.

## Run locally

```bash
mvn verify                                  # build and tests
mvn spring-boot:run -Dspring-boot.run.profiles=home,local
```

| | Application | Actuator |
|---|---|---|
| local (`local` profile) | 6200 | 8200 |
| cluster (`home` profile) | 6200 | 8200 |

The `local` profile points the routes at `localhost` instead of the k8s service names; the
Actuator exposes `health`, `info` and `prometheus`.

## Routes

Route predicates are written **without** the `/home` prefix, but nothing is stripped at runtime:
`PathRoutePredicateFactory` prepends `spring.webflux.base-path` to every pattern and matches it
against the full request path. The target therefore receives the path unchanged — `RouteToRequestUrlFilter`
merges only scheme, host and port onto the incoming URI. Every service is mounted under the same
path externally as internally, so no rewrite is needed. A target whose path differs needs a
`rewritePath` filter; a longer `uri(...)` string does nothing, its path part is discarded.

| Path | Target | Endpoints behind it |
|---|---|---|
| `/home/ai` | `ai-service` | `POST /home/ai` (text/plain) |
| `/home/aircon`, `/home/aircon/**` | `aircon-service` | the air conditioners of the house (epic HAS-376): their state and their commands, by path, every method (writes to the house, unauthenticated like every route here); routed since 0.11.0 (HAS-379), before the service itself is deployed - until then a `502` with a body |
| `/home/amx/**` | `amx-service` | the Eaton commands: `POST /home/amx/eaton/blinds/{point}`, `POST /home/amx/eaton/lights/{point}` and `.../level` - writes to the house, unauthenticated like every route here (`POST /home/amx` is gone since amx-service 2.0.0) |
| `/home/blinds`, `/home/blinds/**` | `blinds-service` | the roller shutters: the state reads `GET /home/blinds`, `/home/blinds/rooms/{room}`, `/home/blinds/{id}`; the commands `POST /home/blinds/{id}`, `/home/blinds/{id}/position`, `/home/blinds/rooms/{room}` (writes to the house, unauthenticated like every route here); the schedules (CRUD under `/home/blinds/schedules`, `GET .../{id}/today`); and `GET /home/blinds/events/gen1?device=&event=`, the action URLs of the Gen1 rollers - a `GET` with a side effect by design, an idempotent report of a state |
| `/home/boiler/**` | `boiler-service` | `GET /home/boiler/status` |
| `/home/device/configuration/**` | `database-service` | `GET` and `POST /home/device/configuration/eaton` — the POST writes device configuration and is unauthenticated |
| `/home/device/registry`, `/home/device/registry/**` | `database-service` | the device registry: `GET /home/device/registry` (`?kind=&room=&enabled=`) and `GET /home/device/registry/{id}`, and its writes - `POST /home/device/registry`, `PUT` and `DELETE /home/device/registry/{id}`, `POST /home/device/registry/{id}/enable` and `.../disable`. Unauthenticated like every route here: it carries the names, rooms and LAN addresses of the devices, and a write to an Eaton device changes what `amx-service` reads for its point |
| `/home/calendar/**` | `database-service` | the calendar of the house: `GET /home/calendar/days?from=&to=`, and the days off of the household - `PUT` and `DELETE /home/calendar/days-off/{date}` |
| `/home/household`, `/home/household/**` | `database-service` | the household registry: `GET /home/household` and the member/device CRUD under `/home/household/member/...` — unauthenticated like every route here, and it carries members' names, phone numbers and device MACs |
| `/home/heating/**` | `heating-service` | `GET` and `POST` on `/home/heating` (the `POST` switches the heating of the house), `GET /home/heating/status/active`, `GET /home/heating/temperature/sensors`, `GET /home/heating/rooms`, `GET /home/heating/rooms/{name}`, `GET /home/heating/rooms/{name}/temperature/history`, `GET /home/heating/floor-pump` |
| `/home/light`, `/home/light/**` | `light-service` | the lights: the state reads `GET /home/light`, `/home/light/rooms/{room}`, `/home/light/{id}`, the occupancy `GET /home/light/rooms/{room}/occupancy`; the commands `POST /home/light/{id}`, `/{id}/brightness`, `/{id}/color`, `/home/light/rooms/{room}` (writes to the house, unauthenticated like every route here); and `GET /home/light/events/gen1?device=&event=`, the action URLs of the Gen1 lights and of a Shelly Motion - a `GET` with a side effect by design, an idempotent report of a state |
| `/home/energy`, `/home/energy/**` | `energy-service` | the energy of the house: `GET /home/energy/status` - the sources of energy and whether each answers; the readings and the commands of the battery come with the energy tasks (writes, unauthenticated like every route here) |
| `/home/media`, `/home/media/**` | `media-service` | the audio and video equipment (epic HAS-508): `POST /home/media/amplifier/unlock?source=dashboard&member=` sends the amplifier the file that unhangs it after a loss of the grid (a write to the house, unauthenticated like every route here); routed since 0.14.0 (HAS-516) |
| `/home/sauna`, `/home/sauna/**` | `sauna-service` | the wood-fired sauna (epic HAS-588): `GET /home/sauna` - the cabin temperature now, `GET /home/sauna/temperature/history?from=&to=` - its history; what the epic adds later (the preheat plug, the sessions) by any method, and with HAS-605 `GET /home/sauna/events/gen1?device=&event=`, the action URL of the Gen1 door sensor of the sauna building - a `GET` with a side effect by design (the third, after blinds and light), an idempotent report of a state; routed since 0.15.0 (HAS-597) |
| `/home/safety`, `/home/safety/**` | `safety-service` | the fire detectors (epic HAS-455): `GET /home/safety` - every detector and base station, `/rooms/{room}`, `/{id}`, `/alarms?from=&to=` - the fire alarm episodes; what the dashboard will send later (mute, self test) by any method; routed since 0.13.0 (HAS-459) |
| `/home/gate`, `/home/gate/**` | `gate-service` | the driveway gate and the intercom (epic HAS-442): `GET /home/gate` - the gate, the bridge of the door station, the last ring and the last opening; `POST /home/gate/open?source=dashboard&member=` **opens the gate** - one unauthenticated call from the LAN, like every write here (access is LAN / VPN only); routed since 0.12.0 (HAS-447) |
| `/home/appliance`, `/home/appliance/**` | `appliance-service` | the appliances: `GET /home/appliance`, `/home/appliance/{id}`, its cycles `/{id}/runs?from=&to=` and samples `/{id}/samples?from=&to=`; `POST /home/appliance/{id}/acknowledge` - the acknowledgement of a finished cycle (a write, unauthenticated like every route here) |
| `GET /home/presence/residents/presence`, `GET /home/presence/residents/{name}/report`, `GET /home/presence/residents/{name}/report/daily`, `GET /home/presence/house/report` | `presence-service` | who is at home now and, each for a range (`?from=&to=`, both required): when one resident was at home, their daily statistics, and when the house as a whole was occupied or empty — unauthenticated like every route here, and it tells when each household member is at home and when nobody is |
| `/home/water/**` | `water-service` | `GET /home/water/status/{active,temperature}`, `GET /home/water/temperature/history` |
| `GET /home/weather/current`, `GET /home/weather/status`, `GET /home/weather/history`, `GET /home/weather/rain` | `weather-service` | the weather station: the current value of each metric, how the station and its gateway are heard, the history of one metric (`?metric=&from=&to=`), and the rain told from the rain gauge - whether it rains, since when, its amounts and intensity (routed since 0.16.0, HAS-633) |

Hosts and ports come from the `internal.service.*` group: k8s DNS names on 6200 in the cluster,
`localhost` with each service's own port locally.

The `presence` route is an **allowlist** — exactly those four paths, `GET` only — and deliberately
narrower than its service: `GET /home/presence/clients`, a diagnostic endpoint listing the MAC
address of every device on the home network, is **not** routed and answers 404 here, and so does
anything that service adds later until it is listed. Do not widen the predicate to
`/presence/**`, `/presence/residents/**` or `/presence/house/**`.

The `weather` route is an allowlist the same way (HAS-239): the four reads, `GET` only.
`weather-service` has nothing secret to keep inside, but it serves reads only, and a new endpoint of
it is published by a change here, not by a tail - a `/**` would also forward a dot segment
(`/home/weather/../presence/clients`) as it was sent.

The `blinds` route is open by path, every method (HAS-251), like `database`: the Shelly Gen1 rollers
call their action URLs through the host-less ingress of the LAN, and the repetition of a broken read
(below) is harmless for them - the same report of a state twice is the same state.

The `light` route is open the same way (HAS-265): the Gen1 lights and the Shelly Motion of the house call
their action URLs through the host-less ingress, and a repeated broken read is just as harmless for them.

The `sauna` route is open the same way (HAS-597): with HAS-605 the Gen1 door sensor of the sauna building calls
`GET /home/sauna/events/gen1` - the third `GET` with a side effect behind this gateway, by design, an idempotent report
of a state that a repeated broken read does not harm.

`notification-service` is deliberately absent: its `/home/notification/skippy` endpoint has no
external consumer and was never routed. Add a route the day something outside the cluster needs it.

Anything not matched returns 404; a route whose target is unreachable — refused, unresolvable,
reset or dropped mid-response — returns 502 with a fixed message, deliberately without the internal
host and port (see `UpstreamUnavailableProcessor`). The HTTP client connects with a 2 s timeout and
waits 30 s for a response; the `ai` route overrides that to 120 s, because an OpenAI answer
legitimately takes longer than anything else here.

## Connections to the services

The gateway keeps its connections to the services in a pool, and since HAS-212 the pool has limits
(`spring.cloud.gateway.server.webflux.httpclient.pool` in `application.yaml`):

| Setting | Value | Why |
|---|---|---|
| `max-idle-time` | 2 min | a connection nothing has travelled on for 24 h is dead without the gateway knowing (below); 2 minutes is far under that and above the 30 s and 60 s the dashboards poll at |
| `max-life-time` | 30 min | bounds the life of a connection that is in constant use and never becomes idle |
| `eviction-interval` | 30 s | closes an expired or broken connection while nobody is calling, instead of at the next request |

What they are for: the node forgets the address translation of a connection that has been silent
for 24 hours. When the pod of the service is replaced after that, its close never reaches the
gateway, and the next request on that connection is answered with a reset. Without a limit the
gateway kept such connections for days - a call to a service used once and then left alone failed.

Two more things hold whatever still breaks inside the error contract:

- **A `GET` whose connection to the service broke at once is sent once more**, on another
  connection (`FailedReadRepeatFilter`, a global filter - every route has it, also one added
  later). The rule is narrow on purpose:
  - `GET` only. A write is never repeated: it may have been carried out before the connection
    broke. Nor are `HEAD` and `OPTIONS`.
  - Only a `GET` without a body (no `Content-Length` above zero, no `Transfer-Encoding`). The
    gateway passes a body on as it comes and cannot read it a second time; a `GET` that carries
    one is sent once, like a write.
  - Only a broken connection (`IOException`). An error status of a service is its own answer and
    is passed on as it is; a response timeout is the gateway's 504 and is not waited for twice.
  - Only a failure within **1 second** of the attempt starting. A connection that is dead in the
    pool, or refused, fails in milliseconds; a read that broke after seconds of waiting is not run
    again - the response timeout applies to each attempt, and the caller would wait up to twice
    as long. The second also stays below the connect timeout (2 s), so a service that does not
    answer the connect is not waited for twice.
  - Once. A second failure is the 502.
  - Every repetition leaves one WARN in the log, written before the second attempt: `Repeating
    GET on route [water] after a broken connection [...]`. When the second attempt succeeds it is
    the only trace of a failure the caller never saw; when it fails too, the ERROR of the 502
    follows it.

  It is not the `Retry` filter of Spring Cloud Gateway: that one makes the gateway keep the body
  of every request to its route in memory, without a limit, to be able to send it again. Here no
  request that announces a body is sent again, so nothing is kept - a request body is streamed
  to the service.
- **A broken connection is always a 502 with a body**, as long as nothing of an answer has been
  sent to the caller. "Connection reset by peer" is a text Spring takes for *the caller* having
  gone away, and it then answers a bare 500; `UpstreamFailureFilter` hands such a failure to the
  error handler as what it is in a gateway - the target's. A connection that breaks between the
  headers and the body of an answer is a 502 as well, without the headers of the answer that
  never came, and is not repeated. The ERROR line names the kind of failure and the route:
  `Upstream service unreachable [NativeIoException] on route [water]`.

What remains:

- Once the first byte of an answer has gone to the caller, a connection that breaks leaves a
  broken response.
- A caller that hangs up in the middle of uploading a request body is logged as an unreachable
  upstream (ERROR, and a 502 nobody reads): the request to the service is aborted, and before
  an answer the gateway cannot tell which side broke the exchange. Seen in a run by hand.
- A service that disappears without closing its connections - a node losing power - sends no
  reset either. A request on one of the connections left in the pool (for up to two minutes)
  is then not refused but unanswered: it waits for the response timeout and gets the 504, which
  is not repeated. This is reasoning from how TCP behaves; it was not tested.
- With several dead connections to one service in the pool, the repeated `GET` can be handed
  another dead one and answer the 502. Not tested either.
