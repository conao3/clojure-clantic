{
  description = "clantic: Pydantic-inspired data validation and coercion for Clojure built on Malli";

  inputs = {
    nixpkgs.url = "github:NixOS/nixpkgs/nixpkgs-unstable";
    flake-parts.url = "github:hercules-ci/flake-parts";
    treefmt-nix = {
      url = "github:numtide/treefmt-nix";
      inputs.nixpkgs.follows = "nixpkgs";
    };
  };

  outputs =
    inputs:
    inputs.flake-parts.lib.mkFlake { inherit inputs; } {
      systems = [
        "x86_64-linux"
        "aarch64-darwin"
      ];

      imports = [
        inputs.treefmt-nix.flakeModule
      ];

      perSystem =
        { pkgs, config, ... }:
        let
          mkDevShell =
            jdk:
            pkgs.mkShell {
              packages = [
                jdk
                (pkgs.clojure.override { inherit jdk; })
                pkgs.clj-kondo
                pkgs.cljstyle
                config.treefmt.build.wrapper
              ];
            };
        in
        {
          devShells = {
            default = mkDevShell pkgs.jdk25;
            jdk17 = mkDevShell pkgs.jdk17;
            jdk21 = mkDevShell pkgs.jdk21;
            jdk25 = mkDevShell pkgs.jdk25;
            jdk27 = mkDevShell pkgs.jdk27;
          };

          treefmt = {
            projectRootFile = "flake.nix";
            programs.nixfmt.enable = true;
          };
        };
    };
}
