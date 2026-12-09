{
  inputs.nixpkgs.url = "github:NixOS/nixpkgs/nixos-unstable";

  outputs = { nixpkgs, ... }:
    let
      systems = [ "x86_64-linux" "aarch64-linux" "aarch64-darwin" "x86_64-darwin" ];
      forAllSystems = f: nixpkgs.lib.genAttrs systems (system: f nixpkgs.legacyPackages.${system});
      # Ghostty and Claude Code stay the user's own: sessions open in the terminal they already run.
      deps = pkgs: [ pkgs.babashka pkgs.gh pkgs.graphviz ];
    in {
      packages = forAllSystems (pkgs: {
        # Reads secrets.edn and config.edn from the directory it is started in.
        default = pkgs.writeShellApplication {
          name = "project-graph";
          runtimeInputs = deps pkgs;
          text = ''exec bb --config ${./.}/bb.edn graph "$@"'';
        };
      });
      devShells = forAllSystems (pkgs: {
        # The Rust side builds the desktop app (bb app).
        default = pkgs.mkShell { packages = deps pkgs ++ [ pkgs.rustc pkgs.cargo pkgs.cargo-tauri ]; };
      });
    };
}
