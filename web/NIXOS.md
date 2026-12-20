# Hosting the prototype on NixOS

The flake lives in `web/`. It exports a Linux package and a NixOS module.
The module builds with the host's pkgs. The standalone package and unit
check use the locked nixpkgs input.

Add this input to your host flake, adjusting the checkout path. For a
remote repository use a Git flake URL with `?dir=web`.

```nix
inputs.blading.url = "path:/absolute/path/to/blading-tag/web";
```

Include `blading` in the outputs argument set and add
`blading.nixosModules.default` to your host's modules list. In your host
configuration enable the service:

```nix
services.blading-share = {
  enable = true;
  keyFile = "/var/lib/blading-secrets/key";
  port = 8787;
};
```

Provision the file once as root before switching, or use your secrets
manager. Keep its contents out of Git and the Nix store.

```sh
install -d -m 0700 /var/lib/blading-secrets
(umask 077; set -C; openssl rand -hex 32 > /var/lib/blading-secrets/key)
```

Rebuild the host as usual. Check `systemctl status blading-share`.
Restart the unit after rotating the key. All restarts discard all shares.
The module opens no firewall ports. For private testing use
`ssh -L 8787:127.0.0.1:8787 your-host`.

## Internet deployment

Use a dedicated HTTPS hostname. Example for an existing NixOS nginx
installation with DNS, ACME terms, email and ports 80/443 configured:

```nix
services.nginx.appendHttpConfig = ''
  limit_req_zone $binary_remote_addr zone=blading:10m rate=5r/s;
'';
services.nginx.virtualHosts."live.example.org" = {
  forceSSL = true;
  enableACME = true;
  locations."/" = {
    proxyPass = "http://127.0.0.1:8787";
    extraConfig = ''
      access_log off;
      limit_req zone=blading burst=20 nodelay;
      client_max_body_size 512k;
      proxy_buffering off;
      proxy_cache off;
    '';
  };
};
```

Verify proxy logging and rate limits with synthetic data before sharing
real locations. The page shell is public. Only the viewer token grants
read access. Anyone with the creation key can allocate shares, so provision
it only on trusted devices. Never embed it in a distributed APK.

## Local smoke test

From the repository root run `nix flake check ./web`, then:

```sh
export CREDENTIALS_DIRECTORY=$(mktemp -d)
openssl rand -hex 32 > "$CREDENTIALS_DIRECTORY/key"
nix run ./web -- 8787
```

In another terminal, set CREDENTIALS_DIRECTORY to the same temporary
directory. Use this Python example to create a synthetic share:

```python
import json, os
from pathlib import Path
from urllib.request import Request, urlopen

base = "http://127.0.0.1:8787"
def request(method, token, point=None):
    headers = {"Authorization": "Bearer " + token, "Content-Type": "application/json"}
    body = json.dumps(point).encode() if point else None
    return urlopen(Request(base + "/share", body, headers, method=method))

key = (Path(os.environ["CREDENTIALS_DIRECTORY"]) / "key").read_text().strip()
tokens = json.load(request("POST", key))
for i in range(5):
    request("PUT", tokens["owner"], {"lat": 25+i/1000, "lon": 121+i/1000, "speed": 4})
print(base + "/watch#" + tokens["viewer"])
input("Press Enter to revoke")
request("DELETE", tokens["owner"])
```

GET /share uses the viewer bearer token. PUT accepts numeric lat and lon
in degrees and optional speed (m/s), altitude (m), bpm and pushRate
(pushes/min). Send fresh fixes only. Age measures time since receipt.
The service retains the latest 7,200 points per share (10 hours at five
second intervals), supports 16 simultaneous shares and expires idle
shares after 120 seconds. The viewer fetches the full route every five
seconds, so long sessions can consume substantial bandwidth.

For a saved route, POST a JSON array containing 1–7,200 objects with
only lat and lon, using the same creation key. This immutable share
expires one hour after creation. Both kinds support HEAD /share with the
owner token to check availability without transferring route data.
Live PUT also accepts cadence with a matching unit (rpm, pushes/min,
steps/min or cycles/min). GET returns points, age in seconds and saved.

Run `python3 -m unittest` from web/ with aiohttp installed. For Android
testing see [the app instructions](../android/README.md#temporary-route-links).
