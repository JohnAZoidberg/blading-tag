{ config, lib, pkgs, ... }:
let
  cfg = config.services.blading-share;
  package = pkgs.callPackage ./package.nix {};
in {
  options.services.blading-share = {
    enable = lib.mkEnableOption "temporary Blading Tag sharing";
    port = lib.mkOption {
      type = lib.types.port;
      default = 8787;
      description = "HTTP port on IPv4 loopback.";
    };
    keyFile = lib.mkOption {
      type = lib.types.strMatching "/.*";
      description = "Absolute runtime path to the private share creation key.";
    };
  };
  config = lib.mkIf cfg.enable {
    systemd.services.blading-share = {
      wantedBy = [ "multi-user.target" ];
      serviceConfig = {
        ExecStart = "${package}/bin/blading-share ${toString cfg.port}";
        LoadCredential = "key:${cfg.keyFile}";
        DynamicUser = true;
        Restart = "on-failure";
        ProtectSystem = "strict";
        ProtectHome = true;
        PrivateTmp = true;
        PrivateDevices = true;
        NoNewPrivileges = true;
        RestrictAddressFamilies = [ "AF_INET" "AF_UNIX" ];
        MemoryMax = "256M";
        MemorySwapMax = 0;
        LimitCORE = 0;
      };
    };
  };
}
