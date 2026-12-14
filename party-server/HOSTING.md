# Host a watch party server

The server keeps the players in sync. Each viewer streams their own copy from Plex. You don't need a Plex token, media mount, database or Android build to run the server or check that two clients can share a room.

**Checked locally:** Docker Compose 2.26.1 and two WebSocket clients, both directly and through Nginx 1.26.3 and Caddy 2.6.2 with a local TLS certificate. Both proxies returned 404 for `/healthz` and `/party/`. Public DNS and certificate issuance weren't tested. The Pangolin blueprint is an example checked against the upstream docs and parsed as YAML, not applied to a site.

**Upgrading from 12-character codes?** Update the relay and all clients together. The encrypted protocol uses 24-character invites and doesn't work with earlier versions. Finish active parties before rebuilding.

## Start on loopback

Use a running Docker Engine with the [Compose plugin](https://docs.docker.com/reference/cli/docker/compose/up/) (`--wait` support), a POSIX shell and curl. Shelfskip 0.1.202 and 0.1.208 use the same relay. If you already run the 0.1.202 relay, leave it running. For a new installation, extract the [source archive](https://github.com/thesammykins/shelfskip/releases/download/build-202/source.tar.gz) or use Git:

```sh
git clone --depth 1 --branch build-202 https://github.com/thesammykins/shelfskip.git shelfskip-0.1.202
```

From the directory containing `shelfskip-0.1.202`, run:

```sh
cd shelfskip-0.1.202/party-server
docker compose config --quiet
docker compose up --build --wait
docker compose ps
curl -i http://127.0.0.1:8787/healthz
```

Stay in `party-server` for the remaining commands. Expect one `healthy` service named `party` and `HTTP/1.1 204 No Content`. The first health check can take 30 seconds. [Compose](compose.yaml) publishes the [read-only, unprivileged container](Dockerfile) on the host's loopback interface only.

No `.env` file is required. To change the defaults, put either or both lines in `party-server/.env` and repeat `docker compose up --build --wait`:

```dotenv
MAX_VIEWERS=8
PARTY_PORT=8788
```

`MAX_VIEWERS` counts the host, defaults to 4 and accepts integers from 4 to 32. This is a seat limit, not a playback benchmark. `PARTY_PORT` changes the **host** port. Update curl and host proxy targets to match. Inside Docker the service still listens on 8787.

Without Docker, run `npm ci --omit=dev` then `npm start` with Node 22+ instead. `HOST` defaults to `127.0.0.1` and `PORT` to `8787`. Run the checks from another terminal. These commands don't load Compose's `.env`.

## Check two clients

Run this on the Docker host. It uses Node inside the running container. To run from a viewer's network with Node 24, replace `docker compose exec -T party node` with `node` and use the secure URL below.

```sh
url=ws://127.0.0.1:8787/party
docker compose exec -T party node - "$url" <<'JS'
const {randomBytes} = require('node:crypto')
const room = randomBytes(16).toString('hex')
const probe = randomBytes(32).toString('base64')
const reply = randomBytes(32).toString('base64')
function fail(reason) { console.error(reason); process.exit(1) }
setTimeout(() => fail('Room timed out'), 12000)
let done = false
function connect(op) {
  const socket = new WebSocket(process.argv[2])
  socket.onerror = e => fail(e.message || 'WebSocket failed')
  socket.onopen = () => socket.send(JSON.stringify({op, room}))
  socket.onmessage = ({data}) => {
    const {seat, from, box} = JSON.parse(data)
    if (op === 'create' && seat === 0) connect('join')
    if (op === 'join' && seat === 1) socket.send(JSON.stringify({box: probe}))
    if (op === 'create' && from === 1 && box === probe) socket.send(JSON.stringify({to: 1, box: reply}))
    if (op === 'join' && box === reply) {
      done = true
      host.send(JSON.stringify({op: 'leave'}))
    }
  }
  socket.onclose = ({code, reason}) => {
    if (!done || code !== 4000 || reason !== 'ended') fail(`${op} closed: ${code}`)
    if (op === 'join') { console.log('Round trip OK. Room ended.'); process.exit(0) }
  }
  return socket
}
const host = connect('create')
JS
```

Expect `Round trip OK. Room ended.` Two clients exchange random bytes through a temporary room, then the host ends it. This checks routing in both directions without a real invite. It doesn't exercise app encryption, Plex or playback.

## Give viewers a secure address

Replace `party.example.org` throughout with a dedicated DNS name pointing to your proxy. Viewers use that hostname. The app connects to `wss://party.example.org/party` on TCP 443. Choose **one** proxy below or use the same settings on your own:

- Serve a complete certificate chain trusted by the devices. Keep cleartext on loopback or a private Docker network. Never forward the container port from your router.
- Route exactly `/party` to `http://127.0.0.1:8787/party` unchanged. Keep `/healthz` internal. A proxy or site connector in another container must share the Compose network and use `party:8787` instead. Its own loopback won't reach the server.
- Support HTTP/1.1 WebSocket upgrade (`101 Switching Protocols`) and bidirectional frames. Avoid redirects, browser login screens, caching and short connection limits. Allow at least 30 seconds of proxy idle time.
- Send everyone to **one process**. Rooms live in memory. A restart ends every room. Separate instances need separate hostnames.

**Anyone who can reach the endpoint can create rooms.** Restrict access to trusted networks or a VPN before enabling the route. The examples don't restrict source IPs.

**Keep WebSocket frame logging off.** Clients encrypt playback messages before sending them. The proxy and relay can still see room identifiers, seat numbers, reconnect secrets and traffic patterns. The proxy also sees viewer IP addresses. Never put invites in a URL, log or support screenshot. [Review what participants share](README.md#who-can-see-what).

### Nginx

Save as `/etc/nginx/conf.d/party.conf` on a host where `http` includes that directory. Replace the two certificate paths with your existing full chain and private key. The rate limit applies to handshakes per IP, including viewers sharing an address.

```nginx
limit_req_zone $binary_remote_addr zone=party:10m rate=10r/m;

server {
    listen 443 ssl;
    server_name party.example.org;
    access_log off;
    ssl_certificate /etc/letsencrypt/live/party.example.org/fullchain.pem;
    ssl_certificate_key /etc/letsencrypt/live/party.example.org/privkey.pem;

    location = /party {
        limit_req zone=party burst=40 nodelay;
        proxy_pass http://127.0.0.1:8787;
        proxy_http_version 1.1;
        proxy_set_header Upgrade $http_upgrade;
        proxy_set_header Connection "upgrade";
        proxy_read_timeout 30s;
    }
    location / { return 404; }
}
```

Run `sudo nginx -t && sudo nginx -s reload` on the running proxy. [Nginx requires explicit upgrade headers](https://nginx.org/en/docs/http/websocket.html).

### Caddy

Add this site to `/etc/caddy/Caddyfile`. Caddy handles [WebSocket upgrades](https://caddyserver.com/docs/caddyfile/directives/reverse_proxy) and [automatic HTTPS](https://caddyserver.com/docs/automatic-https). For a private site, arrange DNS validation or supply a trusted certificate if the issuer can't reach the proxy.

```caddyfile
party.example.org {
    handle /party {
        reverse_proxy 127.0.0.1:8787
    }
    handle {
        respond 404
    }
}
```

Run `sudo caddy validate --config /etc/caddy/Caddyfile && sudo systemctl reload caddy` for a systemd installation.

Leave the site's [`log` directive](https://caddyserver.com/docs/caddyfile/directives/log) out. As with Nginx, disabling access logs doesn't prevent errors from recording client addresses. Check retention and access to error logs and any upstream load balancer logs.

### Pangolin

Use an existing Pangolin organisation with the domain configured for HTTPS and a connected site running directly on the Docker host. Replace `home-site` with its site **identifier**. Choose an unused resource identifier in place of `shelfskip-party` if it already exists. Applying a [blueprint](https://docs.pangolin.net/manage/blueprints) updates matching resources.

This example creates a **public resource without sign-in**. Set network restrictions first. The app can't complete an interactive sign-in during the handshake. Pangolin's [HTTPS request logs](https://docs.pangolin.net/manage/analytics/request) can retain IP addresses, timestamps and user agents for seven days by default. Check the organisation-wide retention setting before inviting anyone.

Save as `party.yaml` outside the checkout:

```yaml
public-resources:
  shelfskip-party:
    name: Shelfskip Party
    mode: http
    full-domain: party.example.org
    ssl: true
    auth:
      sso-enabled: false
    targets:
      - site: home-site
        hostname: 127.0.0.1
        method: http
        port: 8787
        path: /party
        path-match: exact
```

From the directory containing `party.yaml`, replace `ORG_ID` with your organisation ID and run:

```sh
pangolin login
pangolin select org --org ORG_ID
pangolin apply blueprint --file party.yaml
```

Check that the resource has one [exact path target](https://docs.pangolin.net/manage/resources/public/targets), no fallback target and no rewrite. `http` describes the local hop. Viewers still use `wss`.

## Check the proxy from a viewer's network

Repeat [the two-client check](#check-two-clients) with `url=wss://party.example.org/party`. Expect the same output. Run `curl -i https://party.example.org/healthz` too. Expect a rejection (404 on Nginx and Caddy), never the backend's 204.

For a playback check, [join from two devices](README.md#start-or-join) with compatible copies of two consecutive episodes:

1. Play the first episode on the host. Pause, seek backwards and forwards, then resume. Check that both players follow the host.
2. Choose **Request pause** on the guest. The host should see the guest's nickname. Choose **Keep playing** and check that both continue.
3. Request again and choose **Pause for everyone**. Both players should stop. Only the host should be able to resume.
4. Choose **Next** on the host. Check that both players switch episodes, then end the party and confirm the guest disconnects.

## Troubleshooting

| Symptom | Check |
| --- | --- |
| Container won't start | Run `docker compose ps -a` and `docker compose logs --tail=50 party`. Check the viewer limit and whether another process owns the host port. |
| Local check passes, secure connection fails | Check DNS, certificate chain and hostname from the viewer's network. A 502 usually means the proxy can't reach its target. Check which machine or container owns `127.0.0.1`. |
| Redirect, HTML or 404 instead of 101 | Check for a login page, missing upgrade headers or a trailing slash. An ordinary GET to `/party` returns 404 even when WebSockets work. |
| Socket closes after a few seconds | The server drops silent clients after about 6.5 seconds. Use the two-client check rather than leaving an empty socket open. |
| Guest gets 4001 or 4002 | 4001 means an invalid invite or reconnect secret. Check for a restart or multiple replicas. 4002 means the room is full. Disconnected seats stay reserved for 60 seconds. |

## Shut down

Remove the proxy site and reload it, or delete the Pangolin resource. From `party-server`, run `docker compose down` then `docker compose ps`. Expect no service rows. For `npm start`, press Ctrl+C. Stopping the process invalidates all invites.
