{
  description = "Temporary Blading Tag session viewer";
  inputs.nixpkgs.url = "github:NixOS/nixpkgs/nixos-unstable";
  outputs = { nixpkgs, ... }:
    let
      each = nixpkgs.lib.genAttrs [ "x86_64-linux" "aarch64-linux" ];
    in {
      nixosModules.default = import ./module.nix;
      checks = each (system: let
        host = nixpkgs.lib.nixosSystem {
          inherit system;
          modules = [ ./module.nix {
            services.blading-share = { enable = true; keyFile = "/run/secrets/share"; };
            system.stateVersion = "25.11";
          } ];
        };
      in { service = host.config.systemd.units."blading-share.service".unit; });
      packages = each (system: {
        default = nixpkgs.legacyPackages.${system}.callPackage ./package.nix {};
      });
    };
}
