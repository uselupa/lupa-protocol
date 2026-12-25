# Lupa protocol (v0, draft)

Every Lupa component speaks this protocol: agents, the server, the CLI and editor plugins.
It contains nothing specific to Java, so agents for other languages can implement it unchanged.

## Probe

A request to capture values in running code. A `line` probe reads values each time one source
line runs. An `exception` probe covers a whole code unit: when an exception leaves one of its
functions, the function's variables are captured.

| Field      | Type            | Meaning |
|------------|-----------------|---------|
| `id`       | string          | Assigned by the agent. |
| `kind`     | enum            | `line` (default) or `exception`. |
| `class`    | string          | Code unit the probe applies to. For Java: the fully qualified class name. For Python: the module name, such as `shop.orders`; a script run directly goes by its file name without `.py`. |
| `line`     | integer         | Source line, 1-based. `0` for an exception probe. |
| `expr`     | list of strings | Read-only paths such as `order.total`, `items[0].price` or `items.size()`. Empty means "all local variables". Not used by exception probes. |
| `when`     | string          | Optional condition for a line probe: comparisons joined with `&&`, such as `total > 100 && status == "PAID"`. A hit is reported only if it holds. |
| `rate`     | integer         | Hits reported per second at most (default 10, limit 100). The rest are skipped and do not count towards `maxHits`. |
| `skipped`  | integer         | Hits left out by `rate` so far. |
| `maxHits`  | integer         | Hits to report before the probe expires (default 50, or 20 for exception probes; limit 1000). One exception is one hit, however many functions it passes through. |
| `ttl`      | integer         | Lifetime in seconds (default 600, limit 3600). |
| `status`   | enum            | `PENDING`, `ACTIVE`, `LINE_NOT_FOUND`, `FAILED`, `EXPIRED`. |
| `hits`     | integer         | Hits reported so far. |
| `note`     | string          | Human-readable detail about the status. |

## Event

One captured hit of a line probe, or one function an exception passed through.

| Field      | Type   | Meaning |
|------------|--------|---------|
| `time`     | string | ISO-8601 timestamp, UTC. |
| `probe`    | string | Id of the probe that fired. |
| `location` | string | Short location: `OrderService:17` for a line probe, `CouponService.lookup:20` for an exception probe. |
| `text`     | string | Captured values as `name=value` pairs. For an exception probe they follow the exception: `java.lang.IllegalStateException: message \| name=value ...`. |
| `run`      | number | Which captures belong together, see below. Left out when the agent does not know, and by agents older than this field. |

Calls that run at the same time send their captures mixed together. Two captures of one agent process belong
together exactly when they have the same `run`; the number says nothing else.

- For a block watch, a run is one call of a method, on whatever thread it runs and also when it waits in between
  (`await`, `yield`). A method that calls itself, or another method in the block, begins a run for each call. When the
  block is only a part of the method, such as the body of a loop, each pass through its first line begins a run.
- The body of a lambda, or a Python generator expression, has the run of the call that is running it. A lambda that runs
  later or on another thread has a run of its own.
- For an exception probe, a run is one exception on its way through the methods.
- A watch on one line sends no `run`: each capture stands alone. Neither do Kotlin suspend functions.

## Agent control endpoint (HTTP, loopback only)

| Request | Purpose |
|---------|---------|
| `POST /probes?class=..&line=..&expr=a,b&maxHits=..&ttl=..` | Create a line probe. |
| `POST /probes?class=..&kind=exception&maxHits=..&ttl=..` | Create an exception probe. One per class. |
| `GET /probes` | List probes. |
| `DELETE /probes/{id}` | Remove a probe and restore the original code. |
| `GET /events` | The most recent events (up to 200). |

## Agent to server (HTTP)

An agent that is given a server address calls it every two seconds. The server never calls an agent.

`POST /agent/sync` with header `X-Lupa-Agent-Key`:

```json
{
  "agent": "f5a42672-...",            "unique per agent process",
  "app": "orders",                    "the application this instance belongs to",
  "host": "orders-7d9f", "pid": 4012,
  "probes": [{"id": "p1", "status": "ACTIVE", "hits": 3, "note": "", "code": "java:9f31c2aa"}],
  "events": [{"time": "...", "probe": "p1", "location": "OrderService:17", "text": "subtotal=160.0"}]
}
```

(The quoted remarks above are explanations, not part of the message.) The answer lists the probes
the server wants this application to have, and under `describe` the classes whose methods somebody
asked to see; the agent answers those in its next call under `described`. The agent creates the ones it lacks and removes the ones
no longer listed. `ttl` is the time the probe has left.

```json
{"probes": [{"id": "p1", "kind": "line", "class": "demo.OrderService", "line": 17,
             "expr": ["subtotal"], "maxHits": 50, "ttl": 540}]}
```

`code` is a short text that stands for the watched code and the lines it is on, made by the agent when
it places a probe: the runtime, a colon and a checksum. It is optional. The server keeps the first one
it hears for a probe. An instance that reports another one of the same runtime runs other code on
those lines: the server drops what it captured and no longer lists the probe for it.

The request carries `masking`, the version of the hiding rules the agent holds (0 for its built-in
ones). When the server's version differs, the answer carries the rules under `masking`: `version`,
`names`, `bodyNames`, `showOnly` and `shapes`; otherwise it is an empty string. The server hides by
name only: `shapes` always switches off all six kinds an agent hides by itself until then. An agent
takes a kind that is missing there as switched on.

About every thirty seconds, if more classes have loaded, the request also carries `classes`: the
names of the application's own loaded classes, without library and generated classes. The server
keeps them in memory only. When it has none, for example after a restart, its answer says
`"sendClasses": true` and the agent sends the list again with its next call.

Only events of server-managed probes are sent. Events of probes set on the agent's local endpoint
stay on that machine.

## Server interface for people and tools (HTTP)

All requests carry `Authorization: Bearer <token>`. A user may be limited to some applications or
to reading; a request outside those limits is answered with 403.

| Request | Purpose |
|---------|---------|
| `GET /apps` | Applications and their agents, with an `online` flag. |
| `POST /probes` | Create a probe for every agent of an application. JSON body: `app`, `kind`, `class`, `line`, `expr`, `maxHits`, `ttl`. |
| `GET /probes` | All probes, each with an overall status, total hits and one report per agent. |
| `DELETE /probes/{id}` | Remove a probe from every agent. |
| `GET /events?app=..&probe=..&limit=..` | Captured values, newest last. The read is audited. |
| `GET /audit?limit=..` | Who created, removed and read what, who signed in (`session.open`), and which sign-ins were refused (`session.refused`) or locked out (`session.locked`). Only for users who see every application. |
| `GET /me` | The user behind the token: name, applications, whether they may change things. |
| `GET /classes?app=..&q=..` | Up to 30 class names of the application that contain `q`, for picking one. |
| `GET /describe?app=..&class=..` | The methods of a class, with parameters and line range, asked from a running instance. Answers 202 while the question is on its way; repeat the call. |
| `POST /session` | Sign in with `name` and `password`; answers a session token that is used like any other. With no account yet, `setupCode` creates the first one. |
| `GET /people`, `POST /people`, `DELETE /people/{name}` | Accounts for the web screen. Only for someone who sees and may change every application. |
| `GET /discover`, `POST /discover` | The Java and Python programs that run on the server's machine and on machines with a host agent; connect or disconnect one. Only for someone who sees and may change every application: the list tells what else runs there. |
| `GET /settings/masking`, `POST /settings/masking` | What the agents hide: `names`, `bodyNames`, `showOnly`. Anyone signed in can read it; only someone who sees and may change every application can change it. A `POST` holds at least one of the three lists; a list that is left out stays as it is, and a name the server does not know is refused with 400. The change is audited. |
| `GET /health` | Open, no token. |

`POST /probes` also accepts `endLine` (a block watch: one watch that reports at every line with code
from `line` to `endLine`, at most 60 lines; its defaults, like any line probe's, are 1000 hits and 100 a second), `when`, `rate` and `instances` (a list of agent ids; empty means every
instance). A probe's `maxHits` is shared by all instances: when their hits together reach it, the
server ends the probe and marks it `"ended": "limit"`. When the connected instances run other code on
the probe's lines, and none runs the code it was set on, the server ends it and marks it
`"ended": "changed"`. An instance with other code has the status `CODE_CHANGED` in the probe's list.

Asking for a line probe that the same person already has running, with the same lines, condition,
expressions and instances, creates nothing: the answer is 200 with the running probe and
`"existing": true`.

A probe's `status` is `WAITING_FOR_AGENTS` when no connected instance has it, also when it captured
something before; `ACTIVE` when at least one connected instance has it in place; `NOT_ACTIVE` when the
connected ones could not place it; and `EXPIRED` when it has ended. `expiresAt` does not move while the
application is away.

## Rules every agent must follow

1. Expressions and conditions are read-only: variables, field reads, positions, and only those calls
   that are known to have no side effects. Code written by the application is never run, which
   includes its `toString()`, its getters and its own collection classes.
2. A probe always expires, by hit count or by time, whichever comes first.
3. Removing or expiring a probe restores the original code.
4. A failure inside the agent must never change the behaviour of the application.
5. An exception probe passes on the very same exception. It never swallows, wraps or replaces it.
6. A request from a server is checked exactly like a local one. A server cannot widen what an agent allows.
7. Masking happens inside the agent, before an event is stored or leaves the process. The rules come
   from the server (`masking`, see above). Until an agent has received them it masks values held under
   sensitive names, and text shaped like a card number, an access token, an e-mail address or a phone
   number. Rules it cannot read leave the ones in force unchanged.
