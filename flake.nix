{
  inputs.nixpkgs.url = "github:NixOS/nixpkgs/nixos-unstable";

  outputs = { nixpkgs, ... }:
    let
      systems = [ "x86_64-linux" "aarch64-linux" "aarch64-darwin" "x86_64-darwin" ];
      forAllSystems = f: nixpkgs.lib.genAttrs systems (system: f nixpkgs.legacyPackages.${system});
      # Ghostty and Claude Code stay the user's own: sessions open in the terminal they already run.
      deps = pkgs: [ pkgs.nodejs pkgs.gh ];
      # Squint compiles the platform and components to JavaScript. Not in nixpkgs, and needs
      # nothing beyond node.
      squint = pkgs: pkgs.fetchzip {
        url = "https://registry.npmjs.org/squint-cljs/-/squint-cljs-0.16.217.tgz";
        hash = "sha256-9TDEtg3zTnOJDSadWOcD0z5lA9FXKdKVSbp4qR9WIKo=";
      };
    in {
      packages = forAllSystems (pkgs: {
        # Reads secrets.edn and mine/ (your config and components) from the directory it is started in.
        default = pkgs.writeShellApplication {
          name = "project-graph";
          runtimeInputs = deps pkgs;
          text = ''
            export SQUINT_DIR=${squint pkgs}
            export PROJECT_GRAPH_ROOT=${./.}
            exec bash ${./.}/bin/serve "$@"
          '';
        };
      });
      devShells = forAllSystems (pkgs: {
        # The Rust side builds the desktop app (bb app).
        default = pkgs.mkShell {
          packages = deps pkgs ++ [ pkgs.babashka pkgs.rustc pkgs.cargo pkgs.cargo-tauri ];
          SQUINT_DIR = squint pkgs;
        };
      });
    };
}
