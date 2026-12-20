{ writeShellScriptBin, python3 }:
let
  python = python3.withPackages (p: [ p.aiohttp ]);
in writeShellScriptBin "blading-share" ''
  exec ${python}/bin/python ${./server.py} ${./watch.html} ${./leaflet} "$@"
''
